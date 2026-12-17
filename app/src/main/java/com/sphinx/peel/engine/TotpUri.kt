package com.sphinx.peel.engine

/// Hash algorithm for RFC 6238 TOTP generation.
enum class TotpAlgorithm(val wireName: String, val jcaName: String) {
    SHA1("SHA1", "HmacSHA1"),
    SHA256("SHA256", "HmacSHA256"),
    SHA512("SHA512", "HmacSHA512");

    companion object {
        fun fromWire(raw: String): TotpAlgorithm? = when (raw.trim().uppercase()) {
            "SHA1", "SHA-1" -> SHA1
            "SHA256", "SHA-256" -> SHA256
            "SHA512", "SHA-512" -> SHA512
            else -> null
        }
    }
}

/// RFC 4648 Base32 decoder and canonicalizer for TOTP shared secrets.
/// Ported from PeelCore's `TOTPUri.swift` (`Base32`).
object Base32 {
    enum class Failure(val message: String) {
        EMPTY("the setup key is empty"),
        INVALID_CHARACTER("the setup key contains invalid Base32 characters"),
        INVALID_LENGTH("the setup key has an invalid length"),
        INVALID_PADDING("the setup key has invalid padding"),
    }

    class Base32Exception(val failure: Failure) : IllegalArgumentException(failure.message)

    private val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toByteArray(Charsets.US_ASCII)

    /// Decodes an RFC 4648 Base32 string (case-insensitive, whitespace and
    /// hyphens ignored, optional trailing `=` padding).
    /// Callers holding secret keys should zero the returned `ByteArray` after use.
    fun decode(input: String): ByteArray {
        val stripped = stripFormatting(input)
        if (stripped.isEmpty()) throw Base32Exception(Failure.EMPTY)

        val firstPad = stripped.indexOf('='.code.toByte())
        val unpaddedLength: Int
        if (firstPad >= 0) {
            if (stripped.size % 8 != 0) throw Base32Exception(Failure.INVALID_PADDING)
            for (index in firstPad until stripped.size) {
                if (stripped[index] != '='.code.toByte()) throw Base32Exception(Failure.INVALID_PADDING)
            }
            unpaddedLength = firstPad
        } else {
            unpaddedLength = stripped.size
        }

        if (unpaddedLength == 0) throw Base32Exception(Failure.EMPTY)
        val rem = unpaddedLength % 8
        if (rem == 1 || rem == 3 || rem == 6) throw Base32Exception(Failure.INVALID_LENGTH)

        val out = ByteArray((unpaddedLength * 5) / 8)
        var outIndex = 0
        var buffer = 0
        var bits = 0
        try {
            for (i in 0 until unpaddedLength) {
                val byte = stripped[i].toInt() and 0xFF
                val value = when (byte) {
                    in 0x41..0x5A -> byte - 0x41          // 'A'..'Z' -> 0..25
                    in 0x32..0x37 -> byte - 0x32 + 26     // '2'..'7' -> 26..31
                    else -> throw Base32Exception(Failure.INVALID_CHARACTER)
                }
                buffer = (buffer shl 5) or value
                bits += 5
                if (bits >= 8) {
                    bits -= 8
                    out[outIndex++] = ((buffer ushr bits) and 0xFF).toByte()
                }
            }
            if (outIndex == 0) throw Base32Exception(Failure.EMPTY)
            return if (outIndex == out.size) out else out.copyOf(outIndex).also { out.fill(0) }
        } catch (t: Throwable) {
            out.fill(0)
            throw t
        } finally {
            stripped.fill(0)
        }
    }

    /// Encodes bytes as uppercase unpadded RFC 4648 Base32.
    fun encode(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val out = ByteArray((data.size * 8 + 4) / 5)
        var outIndex = 0
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out[outIndex++] = ALPHABET[(buffer ushr bits) and 0x1F]
            }
        }
        if (bits > 0) {
            out[outIndex++] = ALPHABET[(buffer shl (5 - bits)) and 0x1F]
        }
        return String(out, 0, outIndex, Charsets.US_ASCII)
    }

    /// Validates `input` as RFC 4648 Base32 and returns canonical uppercase
    /// unpadded Base32 (spaces, hyphens and trailing `=` removed).
    fun normalize(input: String): String {
        val decoded = decode(input)
        decoded.fill(0)
        val stripped = stripFormatting(input)
        try {
            var end = 0
            while (end < stripped.size && stripped[end] != '='.code.toByte()) end++
            return String(stripped, 0, end, Charsets.US_ASCII)
        } finally {
            stripped.fill(0)
        }
    }

    private fun stripFormatting(input: String): ByteArray {
        val raw = input.toByteArray(Charsets.UTF_8)
        val out = ByteArray(raw.size)
        var n = 0
        try {
            for (b in raw) {
                val u = b.toInt() and 0xFF
                when (u) {
                    0x20, 0x09, 0x0A, 0x0D, 0x2D -> continue // space, tab, LF, CR, '-'
                    in 0x61..0x7A -> out[n++] = (u - 32).toByte() // 'a'..'z' -> 'A'..'Z'
                    else -> out[n++] = b
                }
            }
            return out.copyOf(n)
        } finally {
            raw.fill(0)
            out.fill(0)
        }
    }
}

/// Failures reading an `otpauth://totp/...` URI or manual TOTP setup fields.
/// Never carries the raw URI or secret in its message.
enum class TotpUriError(val reasonCode: String, val message: String) {
    INVALID_URI("invalid_uri", "That authenticator link couldn't be read."),
    HOTP_UNSUPPORTED("hotp_unsupported", "Counter-based (HOTP) codes aren't supported yet."),
    UNSUPPORTED_SCHEME("unsupported_scheme", "That link isn't a supported authenticator setup code."),
    MISSING_SECRET("missing_secret", "The authenticator setup code is missing its secret key."),
    INVALID_SECRET("invalid_secret", "The setup key isn't valid Base32."),
    UNSUPPORTED_ALGORITHM("unsupported_algorithm", "Only SHA1, SHA256, and SHA512 codes are supported."),
    INVALID_DIGITS("invalid_digits", "Only 6-digit and 8-digit codes are supported."),
    INVALID_PERIOD("invalid_period", "The refresh interval must be between 15 and 300 seconds."),
    MISSING_LABEL("missing_label", "Enter a service name or account name."),
}

class TotpUriException(val error: TotpUriError) : IllegalArgumentException(error.message)

/// A validated, sanitized `otpauth://totp/...` setup payload.
/// Holds a live shared secret, so `toString()` never includes it.
/// Ported byte-for-byte from PeelCore's `TOTPUri.swift`.
data class TotpUri(
    val issuer: String,
    val account: String,
    /// Canonical uppercase unpadded RFC 4648 Base32 secret.
    val secret: String,
    val algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
    val digits: Int = 6,
    val period: Int = 30,
    /// True when the decoded secret is shorter than 128 bits (16 bytes).
    /// Non-blocking warning so legacy 80-bit secrets still work.
    val isWeakSecret: Boolean,
) {
    val displayTitle: String get() = issuer.ifEmpty { account }
    val displaySubtitle: String? get() = if (issuer.isNotEmpty() && account.isNotEmpty()) account else null

    override fun toString(): String =
        "TotpUri(issuer=$issuer, account=$account, algorithm=${algorithm.wireName}, digits=$digits, period=$period, secret=[redacted])"

    companion object {
        const val MAX_DISPLAY_LENGTH = 128
        val VALID_DIGITS: Set<Int> = setOf(6, 8)
        val VALID_PERIOD_RANGE: IntRange = 15..300
        const val MINIMUM_STRONG_SECRET_BYTES = 16

        /// Builds a validated `TotpUri` from manual fields (or decoded sync payloads).
        fun create(
            issuer: String,
            account: String,
            secret: String,
            algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
            digits: Int = 6,
            period: Int = 30,
        ): TotpUri {
            val cleanIssuer = sanitizeDisplay(issuer)
            val cleanAccount = sanitizeDisplay(account)
            if (cleanIssuer.isEmpty() && cleanAccount.isEmpty()) throw TotpUriException(TotpUriError.MISSING_LABEL)
            if (digits !in VALID_DIGITS) throw TotpUriException(TotpUriError.INVALID_DIGITS)
            if (period !in VALID_PERIOD_RANGE) throw TotpUriException(TotpUriError.INVALID_PERIOD)

            val trimmedSecret = secret.trim()
            if (trimmedSecret.isEmpty()) throw TotpUriException(TotpUriError.MISSING_SECRET)
            val decodedBytes: ByteArray
            val canonicalSecret: String
            try {
                decodedBytes = Base32.decode(trimmedSecret)
                canonicalSecret = Base32.normalize(trimmedSecret)
            } catch (_: Exception) {
                throw TotpUriException(TotpUriError.INVALID_SECRET)
            }
            val decodedSize = decodedBytes.size
            decodedBytes.fill(0)

            return TotpUri(
                issuer = cleanIssuer,
                account = cleanAccount,
                secret = canonicalSecret,
                algorithm = algorithm,
                digits = digits,
                period = period,
                isWeakSecret = decodedSize < MINIMUM_STRONG_SECRET_BYTES,
            )
        }

        /// True for Google Authenticator bulk export URIs (`otpauth-migration://...`),
        /// which Phase 1 refuses gracefully with a non-leaking notice.
        fun isMigrationUri(raw: String): Boolean =
            raw.trim().lowercase().startsWith("otpauth-migration://")

        /// True for `otpauth://...` or `otpauth-migration://...` URIs.
        fun isAuthenticatorUri(raw: String): Boolean {
            val lower = raw.trim().lowercase()
            return lower.startsWith("otpauth://") || lower.startsWith("otpauth-migration://")
        }

        /// Strict parser for `otpauth://totp/...` URIs.
        /// Rejects `otpauth://hotp/...`, `otpauth-migration://...`, unknown
        /// algorithms, invalid digits/periods, empty labels, and invalid Base32.
        fun parse(raw: String): TotpUri {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) throw TotpUriException(TotpUriError.INVALID_URI)
            val parts = UrlParts.parse(trimmed) ?: throw TotpUriException(TotpUriError.INVALID_URI)
            val scheme = parts.scheme.lowercase()
            if (scheme != "otpauth") throw TotpUriException(TotpUriError.UNSUPPORTED_SCHEME)

            val authority = parts.authority?.takeIf { it.isNotEmpty() } ?: throw TotpUriException(TotpUriError.INVALID_URI)
            val host = parts.host?.takeIf { it.isNotEmpty() } ?: throw TotpUriException(TotpUriError.INVALID_URI)
            if (authority.lowercase() != host) throw TotpUriException(TotpUriError.INVALID_URI)
            if (host == "hotp") throw TotpUriException(TotpUriError.HOTP_UNSUPPORTED)
            if (host != "totp") throw TotpUriException(TotpUriError.INVALID_URI)

            val decodedPath = percentDecode(parts.path) ?: throw TotpUriException(TotpUriError.INVALID_URI)
            val rawPath = decodedPath.removePrefix("/")
            val colon = rawPath.indexOf(':')
            val pathIssuer: String
            val pathAccount: String
            if (colon >= 0) {
                pathIssuer = sanitizeDisplay(rawPath.substring(0, colon))
                pathAccount = sanitizeDisplay(rawPath.substring(colon + 1))
            } else {
                pathIssuer = ""
                pathAccount = sanitizeDisplay(rawPath)
            }

            val params = LinkedHashMap<String, String>()
            val query = parts.query
            if (!query.isNullOrEmpty()) {
                for (item in query.split('&')) {
                    if (item.isEmpty()) continue
                    val eq = item.indexOf('=')
                    val rawKey = if (eq < 0) item else item.substring(0, eq)
                    val rawValue = if (eq < 0) "" else item.substring(eq + 1)
                    val key = (percentDecode(rawKey) ?: throw TotpUriException(TotpUriError.INVALID_URI)).lowercase()
                    val value = percentDecode(rawValue) ?: throw TotpUriException(TotpUriError.INVALID_URI)
                    if (!params.containsKey(key)) params[key] = value
                }
            }

            val queryIssuer = params["issuer"]?.let(::sanitizeDisplay).orEmpty()
            val issuer = queryIssuer.ifEmpty { pathIssuer }
            val account = pathAccount

            val rawSecret = params["secret"]?.takeIf { it.trim().isNotEmpty() }
                ?: throw TotpUriException(TotpUriError.MISSING_SECRET)

            val algorithm = params["algorithm"]?.let { rawAlg ->
                TotpAlgorithm.fromWire(rawAlg) ?: throw TotpUriException(TotpUriError.UNSUPPORTED_ALGORITHM)
            } ?: TotpAlgorithm.SHA1

            val digits = params["digits"]?.let { rawDigits ->
                val parsed = rawDigits.trim().toIntOrNull()
                if (parsed == null || parsed !in VALID_DIGITS) throw TotpUriException(TotpUriError.INVALID_DIGITS)
                parsed
            } ?: 6

            val period = params["period"]?.let { rawPeriod ->
                val parsed = rawPeriod.trim().toIntOrNull()
                if (parsed == null || parsed !in VALID_PERIOD_RANGE) throw TotpUriException(TotpUriError.INVALID_PERIOD)
                parsed
            } ?: 30

            return create(
                issuer = issuer,
                account = account,
                secret = rawSecret,
                algorithm = algorithm,
                digits = digits,
                period = period,
            )
        }

        /// Strips control characters and Unicode BiDi-override / invisible control
        /// scalars, collapses whitespace to single spaces, and caps at 128 chars.
        fun sanitizeDisplay(text: String): String {
            val cleaned = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                when {
                    Character.getType(cp).let {
                        it == Character.CONTROL.toInt() ||
                            it == Character.LINE_SEPARATOR.toInt() ||
                            it == Character.PARAGRAPH_SEPARATOR.toInt()
                    } -> cleaned.append(' ')
                    isHiddenControl(cp) -> continue
                    else -> cleaned.appendCodePoint(cp)
                }
            }
            val collapsed = StringBuilder(cleaned.length)
            var inSpace = true
            var j = 0
            while (j < cleaned.length) {
                val cp = cleaned.codePointAt(j)
                j += Character.charCount(cp)
                if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                    if (!inSpace) {
                        collapsed.append(' ')
                        inSpace = true
                    }
                } else {
                    collapsed.appendCodePoint(cp)
                    inSpace = false
                }
            }
            if (collapsed.isNotEmpty() && collapsed[collapsed.length - 1] == ' ') {
                collapsed.setLength(collapsed.length - 1)
            }
            if (collapsed.codePointCount(0, collapsed.length) <= MAX_DISPLAY_LENGTH) {
                return collapsed.toString()
            }
            val endIndex = collapsed.offsetByCodePoints(0, MAX_DISPLAY_LENGTH)
            return collapsed.substring(0, endIndex)
        }

        private fun isHiddenControl(cp: Int): Boolean = when (cp) {
            0x200E, 0x200F, 0x061C, 0x200B, 0x2060, 0xFEFF, 0x00AD -> true
            in 0x202A..0x202E -> true
            in 0x2066..0x2069 -> true
            in 0xE0000..0xE007F -> true
            else -> false
        }
    }
}
