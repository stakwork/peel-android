package com.sphinx.peel.engine

import org.json.JSONArray
import org.json.JSONObject

/// The account's preferences file, as the official Sphinx apps and
/// PeelCore read and write it on the memes server: `{"items": [{"key",
/// "identifier", "date", "value"}, ...], ...other top-level fields}`,
/// RNCryptor-v3 encrypted under the account's own node secret key
/// (`Engine.preferencesKey`) — PeelCore's `PreferencesFile`/
/// `Engine+Preferences.swift`, trimmed hard: PeelCore's own version
/// syncs ten-plus keys (colours, Face ID, the agent's credential,
/// feed subscriptions, …) through a general per-key merge policy
/// registry. This port only ever reads or writes ONE item in the whole
/// file — `"tip_amount"` (the boost amount) for the account-wide
/// identifier `"0"` — and leaves every other item and every other
/// top-level field exactly as it came, byte for byte, so this can
/// never clobber a preference another Sphinx client (official or
/// PeelCore) set. A general registry for more keys is real future
/// work, not something this shape should grow into by accretion.
class PreferencesFile private constructor(private val root: JSONObject, private val items: MutableList<JSONObject>) {
    companion object {
        /// PeelCore's own `Preferences.accountWide` — the identifier for
        /// a preference that isn't per-chat.
        const val ACCOUNT_WIDE = "0"

        /// The official apps' own key for the one-tap boost amount
        /// (`DataSyncModels.swift`), kept in whole sats, never msat —
        /// PeelCore's own `Preference<UInt64>.boostAmountMsat`.
        const val TIP_AMOUNT_KEY = "tip_amount"

        /// Peel-only key (iOS `Preference<UInt64>.paymentConfirmationMsat`):
        /// payments/boosts over this many msat are confirmed first, in
        /// whole msat as a JSON string. The official apps keep and ignore it.
        const val PAYMENT_CONFIRMATION_KEY = "peel.payment_confirmation_msat"

        /// The official apps' own keys (PeelCore `Preferences.pinTimeoutKey` / `biometricKey`).
        const val PIN_TIMEOUT_KEY = "pin_timeout"
        const val BIOMETRIC_KEY = "biometric_enabled"

        /// Peel-only key (iOS `Preference<Bool>.autoDownloadMedia`): "true"/"false"
        /// as a JSON string; absent means on.
        const val AUTO_DOWNLOAD_MEDIA_KEY = "peel.auto_download_media"

        /// Peel-only key (iOS `Preference<Bool>.chatsRecentView`): the chat list's
        /// Recent (true) vs Separated (false) view, "true"/"false" as a JSON string;
        /// absent means this device's own choice stands.
        const val CHATS_RECENT_VIEW_KEY = "peel.chats_recent_view"

        /// Peel-only key for inner-encrypted 2FA authenticator items
        /// (`"v1:" + base64url_nopad(nonce || ct || tag)`). Legacy Sphinx apps keep
        /// and ignore these string items without ever seeing plaintext secrets.
        const val TOTP_KEY = AuthenticatorCrypto.PREFERENCE_KEY

        /// Peel-only key for synced Stadeum server alert preferences (`"0"` for
        /// global defaults, `"<server-host>"` for per-server overrides). Stored as
        /// a compact JSON string so legacy Sphinx apps pass it through untouched.
        const val ALERT_PREFS_KEY = "peel.alert_prefs"

        fun parse(text: String): PreferencesFile {
            val root = JSONObject(text)
            // PeelCore's `PreferencesFile.init(text:)`: a file the official
            // apps could not read is refused whole (this throws), so a sync
            // neither reads nor rewrites it.
            val array = root.optJSONArray("items") ?: throw IllegalArgumentException("unreadable preferences file")
            val items = (0 until array.length()).map { index ->
                val item = array.optJSONObject(index) ?: throw IllegalArgumentException("unreadable preferences file")
                val readable = item.opt("key") is String && item.opt("identifier") is String && item.opt("date") is String &&
                    item.opt("value").let { it is String || it is Int || it is Long || it is Boolean || it is JSONObject }
                if (!readable) throw IllegalArgumentException("unreadable preferences file")
                item
            }.toMutableList()
            return PreferencesFile(root, items)
        }

        /// A brand-new file, written only when this device may start one
        /// at all (`Engine.mayStartPreferencesFile`) — never on an
        /// ordinary "not found", which could just as easily mean a
        /// server hiccup on a restored account that has a real file
        /// elsewhere.
        fun empty(): PreferencesFile = PreferencesFile(JSONObject(), mutableListOf())

        /// A whole number as the official apps write one: a JSON string
        /// of digits, or a JSON number they also read — PeelCore's own
        /// `JSONValue.wholeNumber`.
        internal fun wholeNumber(value: Any?): Long? = when (value) {
            is String -> value.toLongOrNull()
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }

        /// An item's date in seconds as PeelCore reads it (`readDate`):
        /// a string `Double` reads, finite; null if it does not read.
        internal fun readDate(item: JSONObject): Long? =
            (item.opt("date") as? String)?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { Math.floor(it).toLong() }
    }

    fun text(): String {
        // A shallow copy of `root` so `items` can be swapped in without
        // disturbing whatever else the official apps keep at the top
        // level — never read or interpreted here, only carried through.
        val out = JSONObject(root, root.keys().asSequence().toList().toTypedArray())
        out.put("items", JSONArray(items))
        return out.toString()
    }

    /// The account-wide item for `key`: the last copy, as the official
    /// apps apply every item in order and let the last win.
    private fun lastItem(key: String): JSONObject? =
        items.lastOrNull { it.optString("key") == key && it.optString("identifier") == ACCOUNT_WIDE }

    /// `key`'s raw string value (or number, as a string) and its date, if
    /// the file has an item for it. The date is null when it does not read.
    fun entry(key: String): Pair<String, Long?>? {
        val item = lastItem(key) ?: return null
        val value = when (val raw = item.opt("value")) {
            is String -> raw
            is Int, is Long -> raw.toString()
            else -> return null
        }
        return value to readDate(item)
    }

    /// Replaces every copy of `key` with one item (value as a JSON string,
    /// date as a string of whole seconds, as PeelCore writes them).
    fun setEntry(key: String, value: String, dateSeconds: Long) {
        items.removeAll { it.optString("key") == key && it.optString("identifier") == ACCOUNT_WIDE }
        items.add(
            JSONObject().apply {
                put("key", key)
                put("identifier", ACCOUNT_WIDE)
                put("date", dateSeconds.toString())
                put("value", value)
            },
        )
    }

    /// The chats that have a per-chat item for `key` (any identifier but the account-wide one).
    fun chatIdentifiers(key: String): List<String> =
        items.filter { it.optString("key") == key && it.optString("identifier") != ACCOUNT_WIDE }
            .map { it.optString("identifier") }.distinct()

    /// The chat's `timezone` item: its choice if the value reads (an object, or JSON text of
    /// one; current or legacy field names) and its date. Null if the file has no item.
    fun timeZone(chat: String): TimeZoneSharing.FileItem? {
        val item = items.lastOrNull { it.optString("key") == TimeZoneSharing.KEY && it.optString("identifier") == chat } ?: return null
        val value = when (val raw = item.opt("value")) {
            is JSONObject -> raw
            is String -> try { JSONObject(raw) } catch (e: org.json.JSONException) { null }
            else -> null
        }
        val date = readDate(item)
        val choice = value?.let {
            TimeZoneSharing.decode(
                it.opt(TimeZoneSharing.ENABLED_FIELD), it.opt(TimeZoneSharing.IDENTIFIER_FIELD),
                it.opt(TimeZoneSharing.LEGACY_ENABLED_FIELD), it.opt(TimeZoneSharing.LEGACY_IDENTIFIER_FIELD),
                date ?: 0L,
            )
        }
        return TimeZoneSharing.FileItem(choice, date)
    }

    /// Replaces every copy of the chat's `timezone` item with one: the value as the iPhone
    /// writes it, `{"timezone_enabled":"true|false","timezone_identifier":"<id>" or ""}`.
    fun setTimeZone(chat: String, choice: TimeZoneSharing.Choice, dateSeconds: Long) {
        items.removeAll { it.optString("key") == TimeZoneSharing.KEY && it.optString("identifier") == chat }
        items.add(
            JSONObject().apply {
                put("key", TimeZoneSharing.KEY)
                put("identifier", chat)
                put("date", dateSeconds.toString())
                put(
                    "value",
                    JSONObject()
                        .put(TimeZoneSharing.ENABLED_FIELD, if (choice.enabled) "true" else "false")
                        .put(TimeZoneSharing.IDENTIFIER_FIELD, choice.identifier),
                )
            },
        )
    }

    /// `tip_amount`'s whole-sats value and date, if the file holds one
    /// that reads (more than zero, no overflow in msat).
    fun tipAmount(): Pair<Long, Long>? {
        val (value, date) = entry(TIP_AMOUNT_KEY) ?: return null
        val sats = PreferencesMerge.TIP.parse(value) ?: return null
        return sats to (date ?: 0L)
    }

    /// PeelCore's `Preference<UInt64>.boostAmountMsat.write`: whole sats, as a JSON string.
    fun setTipAmount(sats: Long, dateSeconds: Long) = setEntry(TIP_AMOUNT_KEY, sats.toString(), dateSeconds)

    /// One encrypted `peel.totp` item in the preferences file.
    data class TotpFileItem(val id: String, val sealedValue: String, val dateSeconds: Long)

    /// All per-entry `peel.totp` items in first-seen file order (when an entry id
    /// appears more than once, the last copy wins, matching official Sphinx apps).
    fun totpItems(): List<TotpFileItem> {
        val byId = LinkedHashMap<String, JSONObject>()
        for (item in items) {
            if (item.optString("key") != TOTP_KEY) continue
            val id = item.optString("identifier")
            if (id.isEmpty()) continue
            byId[id] = item
        }
        val result = ArrayList<TotpFileItem>(byId.size)
        for ((id, item) in byId) {
            val value = item.opt("value") as? String ?: continue
            result += TotpFileItem(id, value, readDate(item) ?: 0L)
        }
        return result
    }

    /// Replaces every copy of the `peel.totp` item for [id] with one item
    /// (`value` as `"v1:..."` JSON string, `date` as whole seconds string).
    fun setTotpItem(id: String, sealedValue: String, dateSeconds: Long) {
        items.removeAll { it.optString("key") == TOTP_KEY && it.optString("identifier") == id }
        items.add(
            JSONObject().apply {
                put("key", TOTP_KEY)
                put("identifier", id)
                put("date", dateSeconds.toString())
                put("value", sealedValue)
            },
        )
    }

    /// One `peel.alert_prefs` item in the preferences file (`"0"` global or `"<server-host>"`).
    data class AlertPrefsFileItem(val identifier: String, val jsonValue: String, val dateSeconds: Long?)

    /// All `peel.alert_prefs` items in first-seen file order (when an identifier
    /// appears more than once, the last copy wins, matching official Sphinx apps).
    fun alertPrefsItems(): List<AlertPrefsFileItem> {
        val byId = LinkedHashMap<String, JSONObject>()
        for (item in items) {
            if (item.optString("key") != ALERT_PREFS_KEY) continue
            val id = item.optString("identifier")
            if (id.isEmpty()) continue
            byId[id] = item
        }
        val result = ArrayList<AlertPrefsFileItem>(byId.size)
        for ((id, item) in byId) {
            val value = item.opt("value") as? String ?: continue
            result += AlertPrefsFileItem(id, value, readDate(item))
        }
        return result
    }

    /// One `peel.alert_prefs` item by [identifier] (last copy wins), or null if absent.
    fun alertPrefsItem(identifier: String): AlertPrefsFileItem? {
        val item = items.lastOrNull { it.optString("key") == ALERT_PREFS_KEY && it.optString("identifier") == identifier }
            ?: return null
        val value = item.opt("value") as? String ?: return null
        return AlertPrefsFileItem(identifier, value, readDate(item))
    }

    /// Replaces every copy of `peel.alert_prefs` for [identifier] with one item
    /// (`value` as a compact JSON string so legacy Sphinx apps pass it through untouched).
    fun setAlertPrefsItem(identifier: String, jsonValue: String, dateSeconds: Long) {
        items.removeAll { it.optString("key") == ALERT_PREFS_KEY && it.optString("identifier") == identifier }
        items.add(
            JSONObject().apply {
                put("key", ALERT_PREFS_KEY)
                put("identifier", identifier)
                put("date", dateSeconds.toString())
                put("value", jsonValue)
            },
        )
    }
}
