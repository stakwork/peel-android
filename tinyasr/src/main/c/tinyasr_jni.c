#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"

static double monotonic_clock(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0.0;
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) {
            break;
        }
        if (fscanf(f, "%d", &cap[n]) != 1) {
            cap[n] = 0;
        }
        fclose(f);
        if (cap[n] > max) {
            max = cap[n];
        }
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max > 0 && cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof set, &set);
    }
    return big;
}

static void write_error(JNIEnv *env, jobjectArray error_out, const char *err) {
    if (error_out == NULL || err == NULL || err[0] == '\0') {
        return;
    }
    if ((*env)->GetArrayLength(env, error_out) > 0) {
        jstring msg = (*env)->NewStringUTF(env, err);
        if (msg != NULL) {
            (*env)->SetObjectArrayElement(env, error_out, 0, msg);
            (*env)->DeleteLocalRef(env, msg);
        }
    }
}

JNIEXPORT jint JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jint JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativePinToBigCores(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)pin_to_big_cores();
}

JNIEXPORT jlong JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeLoadFile(
    JNIEnv *env,
    jclass clazz,
    jstring asr_path,
    jstring vad_path,
    jint threads,
    jobjectArray error_out
) {
    (void)clazz;
    if (asr_path == NULL || vad_path == NULL) {
        write_error(env, error_out, "model path is null");
        return 0;
    }
    const char *asr = (*env)->GetStringUTFChars(env, asr_path, NULL);
    const char *vad = (*env)->GetStringUTFChars(env, vad_path, NULL);
    if (asr == NULL || vad == NULL) {
        if (asr != NULL) (*env)->ReleaseStringUTFChars(env, asr_path, asr);
        if (vad != NULL) (*env)->ReleaseStringUTFChars(env, vad_path, vad);
        write_error(env, error_out, "failed to read model path strings");
        return 0;
    }
    char err[512];
    err[0] = '\0';
    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, asr_path, asr);
    (*env)->ReleaseStringUTFChars(env, vad_path, vad);
    if (m == NULL) {
        write_error(env, error_out, err[0] ? err : "tinyasr_load_file failed");
        return 0;
    }
    if (threads > 1) {
        tinyasr_set_threads(m, (uint32_t)threads);
    }
    return (jlong)(uintptr_t)m;
}

JNIEXPORT void JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeFreeModels(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)handle;
    if (m != NULL) {
        tinyasr_free(m);
    }
}

JNIEXPORT jobjectArray JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeLangs(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)clazz;
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)handle;
    jclass string_cls = (*env)->FindClass(env, "java/lang/String");
    if (string_cls == NULL) {
        return NULL;
    }
    uint32_t count = m != NULL ? tinyasr_lang_count(m) : 0;
    jobjectArray result = (*env)->NewObjectArray(env, (jsize)count, string_cls, NULL);
    if (result == NULL) {
        return NULL;
    }
    for (uint32_t i = 0; i < count; i++) {
        const char *code = tinyasr_lang(m, i);
        if (code != NULL) {
            jstring s = (*env)->NewStringUTF(env, code);
            if (s != NULL) {
                (*env)->SetObjectArrayElement(env, result, (jsize)i, s);
                (*env)->DeleteLocalRef(env, s);
            }
        }
    }
    return result;
}

JNIEXPORT jlong JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeSessionNew(
    JNIEnv *env,
    jclass clazz,
    jlong models_handle,
    jstring lang,
    jint beam,
    jboolean low_cpu,
    jobjectArray error_out
) {
    (void)clazz;
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)models_handle;
    if (m == NULL || lang == NULL) {
        write_error(env, error_out, "models handle or language is null");
        return 0;
    }
    const char *lang_c = (*env)->GetStringUTFChars(env, lang, NULL);
    if (lang_c == NULL) {
        write_error(env, error_out, "failed to read language string");
        return 0;
    }
    char err[512];
    err[0] = '\0';
    tinyasr_session *s = tinyasr_session_new(
        m,
        lang_c,
        monotonic_clock,
        beam > 0 ? (uint32_t)beam : 0,
        low_cpu ? 1 : 0,
        err,
        sizeof err
    );
    (*env)->ReleaseStringUTFChars(env, lang, lang_c);
    if (s == NULL) {
        write_error(env, error_out, err[0] ? err : "tinyasr_session_new failed");
        return 0;
    }
    return (jlong)(uintptr_t)s;
}

JNIEXPORT jstring JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeSessionPush(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle,
    jfloatArray pcm,
    jint offset,
    jint length
) {
    (void)clazz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session_handle;
    if (s == NULL || pcm == NULL || length <= 0 || offset < 0) {
        return NULL;
    }
    jsize total = (*env)->GetArrayLength(env, pcm);
    if (offset + length > total) {
        return NULL;
    }
    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (buf == NULL) {
        return NULL;
    }
    const char *json = tinyasr_session_push(s, (const float *)(buf + offset), (size_t)length);
    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);
    return json != NULL ? (*env)->NewStringUTF(env, json) : NULL;
}

JNIEXPORT jstring JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeSessionFinish(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle
) {
    (void)clazz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session_handle;
    if (s == NULL) {
        return NULL;
    }
    const char *json = tinyasr_session_finish(s);
    return json != NULL ? (*env)->NewStringUTF(env, json) : NULL;
}

JNIEXPORT void JNICALL
Java_com_sphinx_peel_tinyasr_TinyAsrNative_nativeSessionFree(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle
) {
    (void)env;
    (void)clazz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session_handle;
    if (s != NULL) {
        tinyasr_session_free(s);
    }
}
