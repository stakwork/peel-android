package com.sphinx.peel.engine

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/// What a tribe's own registry says about it — `GET /tribes/<pubkey>` on
/// the account's tribes host. Ported from PeelCore's `Tribe.swift`
/// `TribeInfo`, trimmed to the fields this port reads so far (a tribe's
/// real name and photo are not in any message, only here, and neither is
/// its price): membership, privacy and the rest come with the features
/// that read them.
data class TribeInfo(
    val pubkey: String,
    val name: String,
    val img: String?,
    /// The owner's own price per message, in msat — `"price_per_message"`.
    /// What a member actually pays is higher when the 3-sat floor or the
    /// escrow pushes it there (`tribeMessageAmountMsat`), never this
    /// alone — ported from PeelCore's own `Tribe.pricePerMessageMsat`/
    /// `messageAmountMsat` split for the same reason: the owner's setting
    /// and what gets paid are two different numbers.
    val pricePerMessageMsat: Long,
    /// Staked with each message, paid back later — `"escrow_amount"`.
    val escrowMsat: Long,
    /// What the tribe says about itself, for its details view only —
    /// `"description"`, `"owner_alias"`, `"member_count"`. Not
    /// stored: read again each time the details open.
    val description: String? = null,
    val ownerAlias: String? = null,
    val memberCount: Long? = null,
    /// `"private"`: null when the registry did not say. Only a private tribe is
    /// sent the sender's time zone (`TimeZoneSharing`).
    val isPrivate: Boolean? = null,
    /// `"created"` as the registry wrote it (RFC 3339), for "Created <date>".
    val created: String? = null,
    /// `"price_to_join"`, in msat as iOS reads it; 0 when free or unsaid.
    val priceToJoinMsat: Long = 0,
    /// `"escrow_millis"`: how long escrow is held before it is paid back.
    val escrowMillis: Long? = null,
    /// The registry's `"uuid"`: what an older tribe link names the tribe by.
    val uuid: String? = null,
    /// `"unlisted"`, `"app_url"`, `"feed_url"`: the edit form's own fields.
    val unlisted: Boolean = false,
    val appUrl: String? = null,
    val feedUrl: String? = null,
    /// `"pin"`: the uuid of the message pinned in the tribe, if any.
    val pin: String? = null,
    /// `"allow_anyone_pin"`: whether any confirmed active member may pin/unpin messages (default false, owner-only).
    val allowAnyonePin: Boolean = false,
    /// `"owner_pubkey"` and `"owner_route_hint"`: who runs the tribe, and how to reach
    /// them (what a join needs as its route hint).
    val ownerPubkey: String? = null,
    val ownerRouteHint: String? = null,
    val deleted: Boolean = false,
) {
    /// The registry answered without the tribe (PeelCore's `TribeInfo.NotServed`).
    /// A deleted or unknown tribe is answered with 404, or 500 by the current tribes server.
    class NotServedException(val status: Int) : Exception("the tribes server does not know this tribe (HTTP $status)") {
        val isGone: Boolean get() = status == 404 || status == 500
    }

    /// The registry's answer for a tribe's old key once it moved to a new one (stakwork/sphinx
    /// `docs/lsp-key-migration.md` item 5): the notice of the move, which only the core checks
    /// (`move_tribe` for a tribe this account is in, [Engine.takeMove]; `tribe_move_to` for one it
    /// is not, [Engine.tribeMoveTo]).
    class Moved(val notice: String) : Exception("This tribe moved to a new address.")

    companion object {
        /// `pubkey` doesn't match what the registry actually answered —
        /// PeelCore's own `Engine.Failure.tribeServerMismatch`. Caught
        /// here rather than left for a caller to notice downstream: the
        /// result otherwise gets stored keyed by the *requested* pubkey
        /// (`Engine.refreshTribeNames`/`Storage.updateTribeInfo`), so a
        /// mismatched answer would silently write one tribe's name,
        /// photo and — since this phase — *price* onto a different
        /// tribe's own row, charging every later send to it accordingly.
        class MismatchException(pubkey: String) : Exception("the tribes registry answered for a different tribe than $pubkey")

        /// `{"old_pubkey", "record", "old_sig", "move_sig"}` for [pubkey] (or for any key, when it is
        /// null); null for anything else.
        fun moved(body: String, pubkey: String?): Moved? {
            val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
            val old = root.optString("old_pubkey").lowercase()
            if (old.isEmpty() || (pubkey != null && old != pubkey.lowercase())) return null
            if (root.optString("old_sig").isEmpty() || root.optString("move_sig").isEmpty() || !root.has("record")) return null
            return Moved(body)
        }

        /// A registry answer read: `GET /tribes/<pubkey or uuid>`'s body.
        fun parse(body: String): TribeInfo {
            val root = JSONObject(body)
            fun text(key: String): String? =
                if (root.isNull(key)) null else root.optString(key).trim().takeIf { it.isNotEmpty() }
            return TribeInfo(
                pubkey = root.getString("pubkey"),
                name = root.getString("name"),
                img = if (root.isNull("img")) null else root.optString("img").takeIf { it.isNotEmpty() },
                pricePerMessageMsat = root.optLong("price_per_message", 0L).coerceAtLeast(0L),
                escrowMsat = root.optLong("escrow_amount", 0L).coerceAtLeast(0L),
                description = text("description"),
                ownerAlias = text("owner_alias"),
                memberCount = if (root.has("member_count")) root.optLong("member_count").takeIf { it > 0 } else null,
                isPrivate = if (root.has("private") && !root.isNull("private")) root.optBoolean("private") else null,
                priceToJoinMsat = root.optLong("price_to_join", 0L).coerceAtLeast(0L),
                escrowMillis = if (root.has("escrow_millis") && !root.isNull("escrow_millis")) root.optLong("escrow_millis") else null,
                created = text("created"),
                uuid = text("uuid"),
                unlisted = root.optBoolean("unlisted", false),
                appUrl = text("app_url"),
                feedUrl = text("feed_url"),
                pin = text("pin"),
                allowAnyonePin = !root.isNull("allow_anyone_pin") && root.optBoolean("allow_anyone_pin", false),
                ownerPubkey = text("owner_pubkey"),
                ownerRouteHint = text("owner_route_hint"),
                deleted = root.optBoolean("deleted", false),
            )
        }

        /// The registry's answer for a tribe named by pubkey *or uuid*, not checked
        /// against the name asked for: for a join, which learns the pubkey from it.
        suspend fun lookup(id: String, host: String): TribeInfo = withContext(Dispatchers.IO) {
            val url = URL("https://$host/tribes/$id")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            val body = try {
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
            moved(body, null)?.let { throw it }
            parse(body)
        }

        suspend fun fetch(pubkey: String, host: String): TribeInfo = withContext(Dispatchers.IO) {
            val url = URL("https://$host/tribes/$pubkey")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            val body = try {
                val code = connection.responseCode
                if (code !in 200..299) throw NotServedException(code)
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
            moved(body, pubkey)?.let { throw it }
            val info = parse(body)
            if (info.pubkey != pubkey) throw MismatchException(pubkey)
            info
        }
    }
}
