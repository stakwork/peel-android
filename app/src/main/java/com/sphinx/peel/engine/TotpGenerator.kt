package com.sphinx.peel.engine

import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/// RFC 6238 / RFC 4226 TOTP generator over `javax.crypto.Mac`.
/// Zeroes decoded secret `ByteArray`s after HMAC computation.
/// Ported byte-for-byte from PeelCore's `TOTPGenerator.swift`.
object TotpGenerator {
    /// Clock drift threshold (in seconds) above which verification codes may
    /// fail and the UI warns the person to check automatic date & time.
    const val CLOCK_SKEW_THRESHOLD_SECONDS: Long = 15L

    /// Generates a zero-padded TOTP code for raw secret bytes at `epochSeconds`.
    fun code(
        secret: ByteArray,
        algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
        digits: Int = 6,
        period: Int = 30,
        epochSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String {
        if (secret.isEmpty()) throw TotpUriException(TotpUriError.MISSING_SECRET)
        if (digits !in TotpUri.VALID_DIGITS) throw TotpUriException(TotpUriError.INVALID_DIGITS)
        if (period !in TotpUri.VALID_PERIOD_RANGE) throw TotpUriException(TotpUriError.INVALID_PERIOD)

        val keyBytes = secret.copyOf()
        val counterBytes = ByteBuffer.allocate(8).putLong(counter(epochSeconds, period)).array()
        var digest: ByteArray? = null
        try {
            val mac = Mac.getInstance(algorithm.jcaName)
            mac.init(SecretKeySpec(keyBytes, algorithm.jcaName))
            digest = mac.doFinal(counterBytes)

            val offset = digest[digest.size - 1].toInt() and 0x0F
            val binary = ((digest[offset].toInt() and 0x7F) shl 24) or
                ((digest[offset + 1].toInt() and 0xFF) shl 16) or
                ((digest[offset + 2].toInt() and 0xFF) shl 8) or
                (digest[offset + 3].toInt() and 0xFF)

            val modulus = if (digits == 8) 100_000_000 else 1_000_000
            val otp = binary % modulus
            return otp.toString().padStart(digits, '0')
        } finally {
            keyBytes.fill(0)
            digest?.fill(0)
        }
    }

    /// Generates a TOTP code from a Base32 secret string at `epochSeconds`,
    /// zeroing the decoded secret bytes immediately after HMAC computation.
    fun code(
        secretBase32: String,
        algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
        digits: Int = 6,
        period: Int = 30,
        epochSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String {
        val decoded = Base32.decode(secretBase32)
        return try {
            code(decoded, algorithm, digits, period, epochSeconds)
        } finally {
            decoded.fill(0)
        }
    }

    /// Generates a TOTP code for an [AuthenticatorEntry] at `epochSeconds`.
    fun code(entry: AuthenticatorEntry, epochSeconds: Long = System.currentTimeMillis() / 1000L): String =
        code(entry.secret, entry.algorithm, entry.digits, entry.period, epochSeconds)

    /// Generates a TOTP code for a [TotpUri] preview (confirmation dialog) at `epochSeconds`.
    fun code(uri: TotpUri, epochSeconds: Long = System.currentTimeMillis() / 1000L): String =
        code(uri.secret, uri.algorithm, uri.digits, uri.period, epochSeconds)

    /// RFC 6238 moving factor `T = floor(unixSeconds / period)` (T0 = 0).
    fun counter(epochSeconds: Long, period: Int = 30): Long {
        val safePeriod = maxOf(1, period).toLong()
        return maxOf(0L, epochSeconds) / safePeriod
    }

    /// Whole seconds remaining (`1..period`) before the current code rotates.
    fun remainingSeconds(epochMillis: Long, period: Int = 30): Int {
        val safePeriod = maxOf(1, period)
        val seconds = Math.floorDiv(epochMillis, 1000L)
        val mod = Math.floorMod(seconds, safePeriod.toLong()).toInt()
        return safePeriod - mod
    }

    /// Fractional time remaining in `(0f..1f]` for a countdown ring.
    fun progress(epochMillis: Long, period: Int = 30): Float {
        val safePeriodMs = maxOf(1, period).toDouble() * 1000.0
        val elapsed = epochMillis.toDouble() % safePeriodMs
        val positive = if (elapsed < 0.0) elapsed + safePeriodMs else elapsed
        val ratio = (safePeriodMs - positive) / safePeriodMs
        return ratio.coerceIn(0.0, 1.0).toFloat()
    }

    /// Formats a 6-digit code as `"123 456"` or an 8-digit code as `"1234 5678"`
    /// for display. Clipboard copies always use the raw unspaced digits.
    fun formatCode(code: String): String {
        val mid = code.length / 2
        if (mid <= 0 || code.length % 2 != 0) return code
        return "${code.substring(0, mid)} ${code.substring(mid)}"
    }

    /// Signed offset (`deviceEpochSeconds - serverEpochSeconds`) in seconds.
    fun clockSkewSeconds(deviceEpochSeconds: Long, serverEpochSeconds: Long): Long =
        deviceEpochSeconds - serverEpochSeconds

    /// True when the device clock differs from server time by more than `thresholdSeconds`.
    fun hasSignificantClockSkew(
        deviceEpochSeconds: Long,
        serverEpochSeconds: Long,
        thresholdSeconds: Long = CLOCK_SKEW_THRESHOLD_SECONDS,
    ): Boolean = abs(clockSkewSeconds(deviceEpochSeconds, serverEpochSeconds)) > thresholdSeconds

    private val HTTP_DATE_FORMATS = listOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEEE, dd-MMM-yy HH:mm:ss zzz",
        "EEE MMM d HH:mm:ss yyyy",
    )

    /// Parses an HTTP `Date` header (RFC 7231 IMF-fixdate, RFC 850, or asctime)
    /// into whole Unix epoch seconds, or null if blank/unparseable.
    fun parseHttpDateEpochSeconds(header: String?): Long? {
        val trimmed = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val gmt = TimeZone.getTimeZone("GMT")
        for (pattern in HTTP_DATE_FORMATS) {
            val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = gmt
                isLenient = true
            }
            val parsed = runCatching { fmt.parse(trimmed) }.getOrNull()
            if (parsed != null) return Math.floorDiv(parsed.time, 1000L)
        }
        return null
    }
}
