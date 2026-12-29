package com.sphinx.peel.engine

import android.content.Context
import android.content.SharedPreferences

/// Manual light/dark appearance preference, matching iOS's `AppearanceMode`:
/// `DEFAULT` follows the OS setting, while `LIGHT` and `DARK` override it.
/// Kept on this device in its own preferences file (an app-level UI choice,
/// like `VoiceModePrefs`: not synced, not per account).
enum class AppearanceMode(val wire: String) {
    DEFAULT("default"),
    LIGHT("light"),
    DARK("dark");

    /// Resolves whether dark mode is active given the OS's current dark-mode state.
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        DEFAULT -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun of(raw: String?): AppearanceMode =
            entries.firstOrNull { it.wire == raw } ?: DEFAULT
    }
}

class AppearancePrefs(private val prefs: SharedPreferences) {
    /// Follows the OS setting until the person picks Light or Dark.
    var mode: AppearanceMode
        get() = AppearanceMode.of(prefs.getString(KEY, null))
        set(value) { prefs.edit().putString(KEY, value.wire).apply() }

    /// Calls [onChange] with the new value whenever [mode] changes, from any
    /// `AppearancePrefs` instance sharing the preferences file, so the app root
    /// recomposes immediately when changed in You.
    fun onModeChanged(onChange: (AppearanceMode) -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            if (key == KEY) onChange(AppearanceMode.of(changed.getString(KEY, null)))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun removeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        const val KEY = "appearanceMode"
        private const val FILE = "peel.appearance"

        fun of(context: Context) =
            AppearancePrefs(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}
