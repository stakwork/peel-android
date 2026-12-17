package com.sphinx.peel.engine

import com.sphinx.peel.storage.ContactRow
import com.sphinx.peel.storage.MessageRow
import com.sphinx.peel.storage.TribeMembershipUpdate
import com.sphinx.peel.storage.TribeStatus
import org.json.JSONObject

/// Tribe membership state tracked per tribe (PeelCore's `Tribe` membership fields).
data class TribeState(
    val pubkey: String,
    val host: String? = null,
    val isOwner: Boolean = false,
    val left: Boolean = false,
    val status: TribeStatus = TribeStatus.ACTIVE,
)

/// Parsed sender fields from a message's `sender` JSON.
data class SenderMetadata(
    val pubkey: String? = null,
    val alias: String? = null,
    val photoUrl: String? = null,
    val host: String? = null,
    val role: Int? = null,
) {
    companion object {
        fun parse(json: String?): SenderMetadata? {
            if (json.isNullOrEmpty()) return null
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
            return SenderMetadata(
                pubkey = obj.optString("pubkey").takeIf { it.isNotEmpty() },
                alias = obj.optString("alias").takeIf { it.isNotEmpty() },
                photoUrl = obj.optString("photo_url").takeIf { it.isNotEmpty() },
                host = obj.optString("host").takeIf { it.isNotEmpty() },
                role = if (obj.has("role") && !obj.isNull("role")) obj.optInt("role") else null,
            )
        }
    }
}

/// Parsed body fields used for tribe membership, replay detection, and timestamp overrides.
data class BodyMetadata(
    val content: String? = null,
    val originalUuid: String? = null,
    val date: Long? = null,
) {
    companion object {
        fun parse(json: String?): BodyMetadata? {
            if (json.isNullOrEmpty()) return null
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val date = if (obj.has("date") && !obj.isNull("date")) obj.optLong("date").takeIf { it > 0 } else null
            return BodyMetadata(
                content = if (obj.has("content") && !obj.isNull("content")) obj.optString("content") else null,
                originalUuid = obj.optString("original_uuid").takeIf { it.isNotEmpty() },
                date = date,
            )
        }
    }
}

/// Result of filing a raw message (PeelCore's `Engine.message(from:expectedSender:state:accountKey:)`).
data class ClassifiedMessage(
    val chat: String,
    val trustSender: Boolean,
    val signedByChat: Boolean,
    val unfiled: Boolean,
)

/// Pure input representation of one inbound/history message for [TribeMessageProcessor].
data class InboundTribeInput(
    val uuid: String?,
    val serverIndex: Long?,
    val type: Int?,
    val fromMe: Boolean,
    val sentTo: String?,
    val senderJson: String?,
    val body: String?,
    val msat: Long?,
    val timestamp: Long?,
    val tag: String?,
    val paymentHash: String?,
)

/// Pure tribe membership, discovery, replay-detection, and unfiled-tribe confirmation rules
/// ported faithfully from PeelCore (`Engine+Tribes.swift`, `Engine.swift`, `Tribe.swift`).
object TribeMembership {
    val OWNER_DECISION_TYPES = setOf(
        TRIBE_DELETE_MESSAGE_TYPE,
        GROUP_KICK_MESSAGE_TYPE,
        MEMBER_REJECT_MESSAGE_TYPE,
        MEMBER_APPROVE_MESSAGE_TYPE,
    )

    val MEMBERSHIP_TYPES = setOf(
        GROUP_JOIN_MESSAGE_TYPE,
        GROUP_LEAVE_MESSAGE_TYPE,
        GROUP_KICK_MESSAGE_TYPE,
        MEMBER_REQUEST_MESSAGE_TYPE,
        MEMBER_APPROVE_MESSAGE_TYPE,
        MEMBER_REJECT_MESSAGE_TYPE,
        TRIBE_DELETE_MESSAGE_TYPE,
    )

    /// Live MQTT topic kinds where child index names the expected sender (PeelCore's `Engine.liveKinds`).
    val LIVE_KINDS = setOf("msg", "msgs", "stream")

    fun isOwnTribeHost(host: String?, ownTribeHost: String?): Boolean {
        if (host.isNullOrBlank() || ownTribeHost.isNullOrBlank()) return false
        return host.equals(ownTribeHost, ignoreCase = true)
    }

    /// The aliases this account owns in a tribe (PeelCore's `ownTribeAliases`).
    fun ownTribeAliases(sent: String, echoed: Set<String>): Set<String> =
        if ("${sent}_2" in echoed) echoed else echoed + sent

    /// Whether the owner's approval of [alias] names this account (PeelCore's `approvalNamesUs`).
    fun approvalNamesUs(alias: String, sent: String, echoed: Set<String>): Boolean =
        alias == "${sent}_2" || alias in ownTribeAliases(sent, echoed)

    /// Whether this account is currently a member of the tribe (PeelCore's `TribeRoute.isMember`).
    fun isMember(contact: ContactRow?): Boolean =
        contact != null && contact.isTribe && contact.ready && !contact.left &&
            (contact.tribeStatus == TribeStatus.ACTIVE || contact.tribeStatus == TribeStatus.PENDING)

    /// Classifies a raw message into its chat and trust/unfiled flags
    /// (PeelCore's `Engine.message(from:expectedSender:state:accountKey:)`).
    /// Returns null if the message cannot be filed at all.
    fun classifyMessage(
        type: Int?,
        fromMe: Boolean,
        sentTo: String?,
        claimedPubkey: String?,
        senderHost: String?,
        expectedSender: String?,
        accountKey: String,
        inCoreState: (String) -> Boolean,
    ): ClassifiedMessage? {
        if (type == null) return null
        val chat: String
        var trustSender = false
        var unfiled = false
        if (fromMe) {
            val to = sentTo ?: claimedPubkey?.takeIf { it != accountKey } ?: return null
            if (claimedPubkey != accountKey && claimedPubkey != to) return null
            chat = to
            unfiled = sentTo == null
        } else if (expectedSender != null) {
            chat = expectedSender
            trustSender = claimedPubkey == expectedSender
        } else if (claimedPubkey != null && inCoreState(claimedPubkey)) {
            chat = claimedPubkey
            trustSender = true
        } else if (claimedPubkey != null && type == MEMBER_APPROVE_MESSAGE_TYPE && !senderHost.isNullOrEmpty()) {
            chat = claimedPubkey
            unfiled = true
        } else {
            return null
        }
        return ClassifiedMessage(
            chat = chat,
            trustSender = trustSender,
            signedByChat = fromMe && claimedPubkey != accountKey,
            unfiled = unfiled,
        )
    }

    /// Whether a message reveals a tribe that the core already knows (`c/<pubkey>` with no
    /// `contact_key`) and has not yet been recorded (PeelCore's `Engine.discoveredTribe`).
    /// [isPerson]: `true` = person (has `contact_key`), `false` = core contact without `contact_key`,
    /// `null` = unknown to core state.
    fun discoveredTribe(
        chat: String,
        fromMe: Boolean,
        trustSender: Boolean,
        senderHost: String?,
        ownTribeHost: String?,
        isPerson: Boolean?,
    ): TribeState? {
        if (isPerson == true) return null
        if (!trustSender && !fromMe) return null
        if (senderHost.isNullOrEmpty()) return null
        if (isPerson == null) return null
        return TribeState(
            pubkey = chat,
            host = if (isOwnTribeHost(senderHost, ownTribeHost)) senderHost else null,
        )
    }

    /// The host of an unfiled tribe worth asking our own tribes registry about
    /// (PeelCore's `Engine.tribeToConfirm`).
    fun tribeToConfirm(
        chat: String,
        type: Int,
        fromMe: Boolean,
        senderHost: String?,
        senderRole: Int?,
        senderAlias: String?,
        ownTribeHost: String?,
        notListed: Set<String>,
        isPerson: Boolean?,
        accountAlias: String,
    ): String? {
        if (senderHost.isNullOrEmpty() || !isOwnTribeHost(senderHost, ownTribeHost)) return null
        if (chat in notListed || isPerson == true) return null
        if (fromMe) return if (type == GROUP_JOIN_MESSAGE_TYPE) senderHost else null
        if (type != MEMBER_APPROVE_MESSAGE_TYPE || senderRole != 0 || senderAlias.isNullOrEmpty()) return null
        val sent = TribeIdentity.tribeAlias(accountAlias)
        return if (approvalNamesUs(senderAlias, sent, emptySet())) senderHost else null
    }

    /// Whether a copy the core calls ours by its tag is a member's replay of it
    /// (PeelCore's `Engine.isReplay`).
    fun isReplay(
        fromMe: Boolean,
        tag: String?,
        uuid: String?,
        serverIndex: Long?,
        originalUuid: String?,
        chat: String,
        type: Int,
        content: String?,
        isPerson: Boolean?,
        taken: MutableMap<String, String>,
        holdsTag: (tag: String, uuid: String?, serverIndex: Long?, originalUuid: String?, chat: String, type: Int, content: String?) -> Boolean,
    ): Boolean {
        if (!fromMe || tag.isNullOrEmpty() || isPerson == true) return false
        val delivery = "${uuid.orEmpty()}@${serverIndex?.toString().orEmpty()}"
        val first = taken[tag]
        if (first != null) return first != delivery
        if (holdsTag(tag, uuid, serverIndex, originalUuid, chat, type, content)) return true
        taken[tag] = delivery
        return false
    }

    /// What a tribe message says about this account's place in [tribe], or null if unchanged
    /// (PeelCore's `Engine.membership(after:in:sent:echoed:replaying:)`).
    fun membership(
        type: Int,
        fromMe: Boolean,
        senderRole: Int?,
        senderAlias: String?,
        tribe: TribeState,
        sent: String,
        echoed: Set<String>,
        replaying: Boolean,
    ): TribeState? {
        var changed = tribe
        if (fromMe) {
            if (senderRole == 0) changed = changed.copy(isOwner = true)
            when (type) {
                GROUP_JOIN_MESSAGE_TYPE -> changed = changed.copy(left = false, status = TribeStatus.ACTIVE)
                GROUP_LEAVE_MESSAGE_TYPE -> changed = changed.copy(left = true)
            }
        } else if (type in OWNER_DECISION_TYPES && senderRole != 0) {
            return null
        } else if (type == TRIBE_DELETE_MESSAGE_TYPE) {
            changed = changed.copy(
                status = TribeStatus.DELETED,
                left = if (replaying) true else changed.left,
            )
        } else if (!tribe.isOwner) {
            when (type) {
                MEMBER_APPROVE_MESSAGE_TYPE -> {
                    if (senderAlias != null && approvalNamesUs(senderAlias, sent, echoed) &&
                        tribe.status in setOf(TribeStatus.PENDING, TribeStatus.REJECTED, TribeStatus.REMOVED)
                    ) {
                        changed = changed.copy(status = TribeStatus.ACTIVE)
                    }
                    if (tribe.left && tribe.status != TribeStatus.DELETED) {
                        changed = changed.copy(left = false, status = TribeStatus.ACTIVE)
                    }
                }
                MEMBER_REJECT_MESSAGE_TYPE -> changed = changed.copy(status = TribeStatus.REJECTED)
                GROUP_KICK_MESSAGE_TYPE -> changed = changed.copy(status = TribeStatus.REMOVED)
            }
        }
        return if (changed == tribe) null else changed
    }

    /// Whether a message on a left tribe is still kept in storage so its tag stays held for [isReplay]
    /// (PeelCore's `Engine.swift` left-tribe branch).
    fun shouldKeepLeftMessage(fromMe: Boolean, tag: String?, type: Int): Boolean =
        fromMe && !tag.isNullOrEmpty() && (type == GROUP_LEAVE_MESSAGE_TYPE || type == GROUP_JOIN_MESSAGE_TYPE)

    /// Extracts direct-contact (person) pubkeys from `coreListContacts` JSON: entries with a
    /// non-empty `contact_key` only (PeelCore's `Engine.swift`: `contacts.map { ($0.pubkey, $0.contactKey != nil) }`).
    /// Tribes also live in `c/<pubkey>` without a `contact_key` and must never be marked as
    /// ready direct contacts (`isTribe = 0`).
    fun parsePeoplePubkeys(json: String): List<String> {
        val array = org.json.JSONArray(json)
        return (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            val pubkey = obj.optString("pubkey").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (obj.isNull("contact_key") || obj.optString("contact_key").isEmpty()) return@mapNotNull null
            pubkey
        }
    }
}

/// Bounded buffer of unfiled tribe messages awaiting registry confirmation
/// (PeelCore's `TribeWork.held`, `heldOrder`, `notListed`, `hold`, `dropHeld`, `confirmTribes`).
class HeldTribeBuffer<M> {
    data class Entry<M>(
        val msgs: MutableList<M> = mutableListOf(),
        var host: String? = null,
    )

    private val lock = Any()
    private val held = LinkedHashMap<String, Entry<M>>()
    private val notListed = LinkedHashSet<String>()

    fun notListedSnapshot(): Set<String> = synchronized(lock) { notListed.toSet() }

    fun hasPendingHosts(): Boolean = synchronized(lock) { held.values.any { it.host != null } }

    fun hold(chat: String, msg: M, host: String?, isKnownTribe: Boolean) = synchronized(lock) {
        if (isKnownTribe) return@synchronized
        if (host == null && chat !in held) return@synchronized
        if (chat !in held) {
            if (held.size >= MAX_HELD_TRIBES) {
                val oldest = held.keys.firstOrNull()
                if (oldest != null) held.remove(oldest)
            }
            held[chat] = Entry()
        }
        val entry = held[chat] ?: return@synchronized
        if (entry.msgs.size < MAX_HELD_PER_TRIBE) {
            entry.msgs.add(msg)
        }
        if (host != null) entry.host = host
    }

    fun drop(pubkey: String, markNotListed: Boolean = false) = synchronized(lock) {
        held.remove(pubkey)
        if (!markNotListed) return@synchronized
        if (notListed.size >= MAX_HELD_TRIBES * 50) notListed.clear()
        notListed.add(pubkey)
    }

    /// Asks the registry about every held tribe that has a host (PeelCore's `Engine.confirmTribes`).
    /// Drops tribes that answer 404 or `deleted == true` (marking them `notListed`).
    /// Other errors keep the tribe held for the next attempt.
    suspend fun confirm(
        isClosed: () -> Boolean,
        isKnownTribe: (String) -> Boolean,
        fetch: suspend (pubkey: String, host: String) -> TribeInfo,
        onConfirmed: suspend (pubkey: String, host: String, info: TribeInfo, msgs: List<M>) -> Unit,
        onReplayKnown: suspend (pubkey: String, msgs: List<M>) -> Unit,
    ) {
        val candidates = synchronized(lock) {
            held.entries.mapNotNull { (k, v) -> v.host?.let { k to it } }
        }
        for ((pubkey, host) in candidates) {
            if (isClosed()) break
            if (isKnownTribe(pubkey)) {
                val msgs = takeMsgs(pubkey)
                if (msgs != null) onReplayKnown(pubkey, msgs)
                continue
            }
            val info = try {
                fetch(pubkey, host)
            } catch (e: TribeInfo.NotServedException) {
                if (e.status == 404) drop(pubkey, markNotListed = true)
                continue
            } catch (_: Exception) {
                continue
            }
            if (isClosed()) break
            if (isKnownTribe(pubkey)) {
                val msgs = takeMsgs(pubkey)
                if (msgs != null) onReplayKnown(pubkey, msgs)
                continue
            }
            val msgs = takeMsgs(pubkey) ?: continue
            if (info.deleted) {
                drop(pubkey, markNotListed = true)
                continue
            }
            onConfirmed(pubkey, host, info, msgs)
        }
    }

    private fun takeMsgs(pubkey: String): List<M>? = synchronized(lock) {
        val entry = held.remove(pubkey) ?: return@synchronized null
        entry.msgs.toList()
    }

    companion object {
        const val MAX_HELD_TRIBES = 32
        const val MAX_HELD_PER_TRIBE = 64
    }
}

/// Pure batch processor mirroring PeelCore's `Engine.swift` message loop (lines 1610–1711).
object TribeMessageProcessor {
    data class HeldItem(
        val index: Int,
        val chat: String,
        val host: String?,
    )

    data class BatchResult(
        val messagesToStore: List<MessageRow>,
        val incomingRows: List<MessageRow>,
        val contactsToUpsert: List<ContactRow>,
        val tribeUpdates: List<TribeMembershipUpdate>,
        val newOwnedTribes: Set<String>,
        val held: List<HeldItem>,
        val discoveredTribes: Boolean,
        val confirmTribes: Boolean,
        val updatedTribes: Map<String, TribeState>,
        val newEchoedAliases: Map<String, Set<String>>,
    )

    fun processBatch(
        inputs: List<InboundTribeInput>,
        accountKey: String,
        accountAlias: String,
        ownTribeHost: String?,
        expectedSender: String?,
        restoring: Boolean,
        keepMembership: Boolean = false,
        initialTribes: Map<String, TribeState>,
        initialEchoedAliases: Map<String, Set<String>>,
        notListed: Set<String>,
        inCoreState: (String) -> Boolean,
        isPersonLookup: (String) -> Boolean?,
        sentAliasForTribe: (String) -> String = { TribeIdentity.tribeAlias(accountAlias) },
        holdsTag: (tag: String, uuid: String?, serverIndex: Long?, originalUuid: String?, chat: String, type: Int, content: String?) -> Boolean,
    ): BatchResult {
        val knownTribes = LinkedHashMap(initialTribes)
        val echoedAliases = HashMap<String, MutableSet<String>>()
        for ((k, v) in initialEchoedAliases) echoedAliases[k] = v.toMutableSet()
        val newEchoed = HashMap<String, MutableSet<String>>()
        val notTribes = HashSet<String>()
        val taken = HashMap<String, String>()

        val messagesToStore = ArrayList<MessageRow>()
        val incomingRows = ArrayList<MessageRow>()
        val contactsToUpsert = ArrayList<ContactRow>()
        val tribeUpdates = ArrayList<TribeMembershipUpdate>()
        val newOwnedTribes = LinkedHashSet<String>()
        val held = ArrayList<HeldItem>()
        var discoveredTribes = false
        var confirmTribes = false

        for ((index, input) in inputs.withIndex()) {
            val sender = SenderMetadata.parse(input.senderJson)
            val bodyMeta = BodyMetadata.parse(input.body)
            val classified = TribeMembership.classifyMessage(
                type = input.type,
                fromMe = input.fromMe,
                sentTo = input.sentTo,
                claimedPubkey = sender?.pubkey,
                senderHost = sender?.host,
                expectedSender = expectedSender,
                accountKey = accountKey,
                inCoreState = inCoreState,
            ) ?: continue

            val chat = classified.chat
            val type = input.type ?: continue
            var trustSender = classified.trustSender

            val personStatus = if (chat in notTribes) true else isPersonLookup(chat)
            if (personStatus == true) notTribes.add(chat)

            // 1. Replay detection before tribe discovery, membership changes, or storage.
            if (TribeMembership.isReplay(
                    fromMe = input.fromMe,
                    tag = input.tag,
                    uuid = input.uuid,
                    serverIndex = input.serverIndex,
                    originalUuid = bodyMeta?.originalUuid,
                    chat = chat,
                    type = type,
                    content = bodyMeta?.content,
                    isPerson = personStatus,
                    taken = taken,
                    holdsTag = holdsTag,
                )
            ) {
                continue
            }

            // 2. Unfiled message for an unknown tribe: hold for registry confirmation.
            if (classified.unfiled && chat !in knownTribes) {
                val host = TribeMembership.tribeToConfirm(
                    chat = chat,
                    type = type,
                    fromMe = input.fromMe,
                    senderHost = sender?.host,
                    senderRole = sender?.role,
                    senderAlias = sender?.alias,
                    ownTribeHost = ownTribeHost,
                    notListed = notListed,
                    isPerson = personStatus,
                    accountAlias = accountAlias,
                )
                if (host != null) confirmTribes = true
                held.add(HeldItem(index, chat, host))
                continue
            }

            // 3. Discover tribe known to core state (c/<pubkey> with no contact_key) carrying a host.
            if (chat !in knownTribes && chat !in notTribes) {
                val found = TribeMembership.discoveredTribe(
                    chat = chat,
                    fromMe = input.fromMe,
                    trustSender = trustSender,
                    senderHost = sender?.host,
                    ownTribeHost = ownTribeHost,
                    isPerson = personStatus,
                )
                if (found != null) {
                    knownTribes[found.pubkey] = found
                    contactsToUpsert.add(ContactRow(pubkey = found.pubkey, alias = null, photoUrl = null, isTribe = true, ready = true))
                    tribeUpdates.add(TribeMembershipUpdate(found.pubkey, found.left, found.status))
                    discoveredTribes = true
                }
            }

            // 4. Own message signed by the chat itself when still not a known tribe: drop.
            if (classified.signedByChat && chat !in knownTribes) {
                continue
            }

            // 5. Apply membership state machine for known tribes.
            if (!keepMembership) {
                val tribe = knownTribes[chat]
                if (tribe != null) {
                    val changed = TribeMembership.membership(
                        type = type,
                        fromMe = input.fromMe,
                        senderRole = sender?.role,
                        senderAlias = sender?.alias,
                        tribe = tribe,
                        sent = sentAliasForTribe(chat),
                        echoed = echoedAliases[chat] ?: emptySet(),
                        replaying = restoring,
                    )
                    if (changed != null) {
                        knownTribes[tribe.pubkey] = changed
                        tribeUpdates.add(TribeMembershipUpdate(changed.pubkey, changed.left, changed.status))
                        if (changed.isOwner && !tribe.isOwner) newOwnedTribes.add(changed.pubkey)
                    }
                }
            }

            val inTribe = chat in knownTribes
            val msat = input.msat
                ?: if (type == BOOST_MESSAGE_TYPE && (input.fromMe || !sender?.host.isNullOrEmpty())) declaredAmountMsat(input.body) else null
            val timestamp = if (inTribe && bodyMeta?.date != null) bodyMeta.date else input.timestamp

            val row = MessageRow(
                uuid = input.uuid,
                serverIndex = input.serverIndex,
                type = type,
                chat = chat,
                fromMe = input.fromMe,
                sender = input.senderJson,
                body = input.body,
                msat = msat,
                timestamp = timestamp,
                tag = input.tag,
                paymentHash = input.paymentHash,
            )

            // 6. Left-tribe message drop (keep own tagged join/leave for replay detection).
            val tribe = knownTribes[chat]
            if (tribe != null) {
                if (tribe.left) {
                    if (TribeMembership.shouldKeepLeftMessage(input.fromMe, input.tag, type)) {
                        messagesToStore.add(row)
                    }
                    continue
                }
                trustSender = false
                if (input.fromMe && !sender?.alias.isNullOrEmpty()) {
                    val alias = sender!!.alias!!
                    echoedAliases.getOrPut(chat) { LinkedHashSet() }.add(alias)
                    newEchoed.getOrPut(chat) { LinkedHashSet() }.add(alias)
                }
            } else if (trustSender && sender?.pubkey == chat && personStatus != false) {
                // Direct contact name/photo hint (never overwrites a tribe).
                contactsToUpsert.add(
                    ContactRow(
                        pubkey = chat,
                        alias = sender.alias,
                        photoUrl = sender.photoUrl,
                        isTribe = false,
                        ready = false,
                    ),
                )
            }

            messagesToStore.add(row)
            if (!input.fromMe) incomingRows.add(row)
        }

        return BatchResult(
            messagesToStore = messagesToStore,
            incomingRows = incomingRows,
            contactsToUpsert = contactsToUpsert,
            tribeUpdates = tribeUpdates,
            newOwnedTribes = newOwnedTribes,
            held = held,
            discoveredTribes = discoveredTribes,
            confirmTribes = confirmTribes,
            updatedTribes = knownTribes,
            newEchoedAliases = newEchoed,
        )
    }
}
