package com.sphinx.peel.engine

import com.sphinx.peel.storage.ContactRow
import com.sphinx.peel.storage.MessageRow
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.storage.TribeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import uniffi.sphinxrs.createTribe as coreCreateTribe
import uniffi.sphinxrs.deleteTribe as coreDeleteTribe
import uniffi.sphinxrs.getDefaultTribeServer as coreGetDefaultTribeServer
import uniffi.sphinxrs.joinTribe as coreJoinTribe
import uniffi.sphinxrs.listTribeMembers as coreListTribeMembers
import uniffi.sphinxrs.pinMessageOnion as corePinMessageOnion
import uniffi.sphinxrs.send as coreSend
import uniffi.sphinxrs.updateTribe as coreUpdateTribe

/// Tribes on the engine: join, create, edit, leave, delete, members and their requests, kick,
/// pin. Joining reads the tribe's registry entry; the rest are the core's own tribe calls
/// (`create_tribe`, `join_tribe`, `update_tribe`, `delete_tribe`, `list_tribe_members`) or a
/// tribe message sent with `send` (leave, approve, reject, kick), as PeelCore's
/// `Engine+Tribes.swift` does. See docs/phases/23-tribe-management.md for what is assumed.

/// A tribe action that cannot go ahead, with words for the person.
class TribeRefused(message: String) : Exception(message)

/// How long the tribes server is waited for when the core asks it something.
private const val TRIBE_ANSWER_WAIT_MS = 20_000L

/// The tribes this account created, kept as comma-separated pubkeys (`Setting.OWNED_TRIBES`).
object OwnedTribes {
    fun decode(stored: String?): Set<String> =
        stored?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    fun encode(owned: Set<String>): String = owned.sorted().joinToString(",")

    /// Whether this account runs the tribe: the registry names its key as the owner, or it created it here.
    fun owns(accountKey: String, tribe: String, ownerPubkey: String?, owned: Set<String>): Boolean =
        (ownerPubkey != null && ownerPubkey == accountKey) || tribe in owned
}

/// Whether this account is the tribe's owner, for offering the owner's actions (edit, delete,
/// requests, kick, pin). The tribes server enforces it anyway.
fun Engine.ownsTribe(chat: String, info: TribeInfo?): Boolean =
    OwnedTribes.owns(accountKey, chat, info?.ownerPubkey, OwnedTribes.decode(storage.value(Setting.OWNED_TRIBES)))

internal fun Engine.setOwned(chat: String, owned: Boolean) {
    val now = OwnedTribes.decode(storage.value(Setting.OWNED_TRIBES))
    val next = if (owned) now + chat else now - chat
    storage.apply(Storage.Commit(settings = mapOf(Setting.OWNED_TRIBES to OwnedTribes.encode(next))))
}

private fun Engine.tribesHost(): String? = storage.value(Setting.TRIBE_HOST)?.takeIf { it.isNotEmpty() }

/// What the registry says about a tribe now, from the account's own tribes host. For a tribe that
/// moved to a new key, the answer is the tribe on its new key once the core took the move, to the
/// key it checked.
suspend fun Engine.tribeInfo(chat: String): TribeInfo {
    val host = tribesHost() ?: throw TribeRefused("This account has no tribes server yet.")
    return try {
        TribeInfo.fetch(chat, host)
    } catch (moved: TribeInfo.Moved) {
        TribeInfo.fetch(takeMoveWhenCaughtUp(moved, chat) ?: throw moved, host)
    }
}

/// Remembers a tribe's registry entry locally: it is a conversation now, named and priced.
private fun Engine.rememberTribe(info: TribeInfo) {
    storage.upsertContact(info.pubkey, null, null, isTribe = true, ready = true)
    storage.updateTribeInfo(
        info.pubkey,
        info.name,
        info.img,
        info.pricePerMessageMsat,
        info.escrowMsat,
        pin = info.pin,
        allowAnyonePin = info.allowAnyonePin,
    )
    storage.updateTribeMembership(
        info.pubkey,
        left = false,
        status = if (info.isPrivate == true) TribeStatus.PENDING else TribeStatus.ACTIVE,
    )
    info.isPrivate?.let { recordTribePrivacy(info.pubkey, it) }
}

// MARK: - Join

/// What joining would do, shown before it is confirmed: the registry's entry and what the join pays.
data class JoinOffer(val info: TribeInfo, val amountMsat: Long, val alreadyJoined: Boolean)

/// Reads what [input] names (`TribeLink.parse`) and looks it up in the registry. Nothing is sent.
suspend fun Engine.lookupTribe(input: String): JoinOffer {
    val target = try {
        TribeLink.parse(input)
    } catch (e: TribeLink.Problem) {
        throw TribeRefused(e.message ?: "That is not a tribe.")
    }
    val host = try {
        TribeLink.hostFor(target, tribesHost())
    } catch (e: TribeLink.Problem) {
        throw TribeRefused(e.message ?: "That tribe is not on this account's tribes server.")
    }
    // An old link to a tribe that moved to a new key: the tribe there, once the core found the move
    // signed by the old tribe key and the tribe-move key. For a tribe this account is in, the core
    // takes the move.
    var asked = target.pubkey
    val info = try {
        try {
            TribeInfo.lookup(target.id, host)
        } catch (moved: TribeInfo.Moved) {
            asked = (if (storage.contact(target.id)?.isTribe == true) takeMoveWhenCaughtUp(moved, target.id) else tribeMoveTo(moved)) ?: throw moved
            TribeInfo.lookup(asked, host)
        }
    } catch (e: Exception) {
        throw TribeRefused("Could not find that tribe on $host.")
    }
    if (info.deleted) throw TribeRefused("That tribe has been deleted.")
    if (asked != null && info.pubkey != asked) throw TribeRefused("The tribes server answered for a different tribe.")
    val known = storage.contact(info.pubkey)
    return JoinOffer(info, ChatDetails.joinPrice(info.priceToJoinMsat).msat, TribeMembership.isMember(known))
}

/// Joins the tribe [offer] describes, paying its price to join (1 sat when it asks nothing, `ChatDetails.joinPrice`) through the
/// usual balance and confirmation checks: over the threshold it throws `PaymentRefused` with
/// `confirmMsat`, and the second call, with that amount as [confirmedMsat], joins. A private tribe
/// shows once the request is sent; its owner decides. Returns the tribe's pubkey, the chat's id.
suspend fun Engine.joinTribe(offer: JoinOffer, confirmedMsat: Long? = null): String {
    val info = offer.info
    if (offer.alreadyJoined) return info.pubkey
    val routeHint = info.ownerRouteHint ?: throw TribeRefused("The tribes server gave no route to this tribe's owner.")
    if (!isConnected) throw PaymentRefused("Not connected.")
    checkPayment(offer.amountMsat, confirmedMsat, unasked = info.priceToJoinMsat == 0L)
    val alias = sentIdentity(info.pubkey, true).first.ifBlank { "Peel user" }
    val seed = seed
    run(ordered = true) { time, state ->
        coreJoinTribe(seed, time, state, info.pubkey, routeHint, alias, offer.amountMsat.toULong(), info.isPrivate == true)
    }
    rememberTribe(info)
    return info.pubkey
}

// MARK: - Create, edit, delete

/// Creates a tribe from [form] on the account's default tribes server; this account owns it.
/// Returns the new tribe's pubkey, the chat's id.
suspend fun Engine.createTribe(form: TribeForm): String {
    form.problem()?.let { throw TribeRefused(it) }
    if (!isConnected) throw NotConnectedException()
    val json = form.copy(pubkey = null, uuid = null, pin = null).toJson()
    val seed = seed
    val answer = askAndAwaitOrNow(TRIBE_ANSWER_WAIT_MS, expect = { it.newTribe != null }) {
        run { time, state -> coreCreateTribe(seed, time, state, coreGetDefaultTribeServer(state), json) }
    } ?: throw TribeRefused("The tribes server did not answer. The tribe may still appear; check your chats.")
    val created = runCatching { JSONObject(answer.newTribe ?: "") }.getOrNull()
    val pubkey = created?.optString("pubkey")?.takeIf { it.isNotEmpty() }
        ?: throw TribeRefused("The tribes server answered without the new tribe's key.")
    setOwned(pubkey, true)
    storage.upsertContact(pubkey, null, null, isTribe = true, ready = true)
    storage.updateTribeInfo(
        pubkey,
        form.name.trim(),
        form.img,
        form.pricePerMessageSat * 1_000L,
        form.escrowSat * 1_000L,
        allowAnyonePin = form.allowAnyonePin,
    )
    storage.updateTribeMembership(pubkey, left = false, status = TribeStatus.ACTIVE)
    recordTribePrivacy(pubkey, form.approvalRequired)
    return pubkey
}

/// Saves [form] over the tribe [chat] (owner only). The registry shows it once the tribes server has it.
suspend fun Engine.updateTribe(chat: String, form: TribeForm) {
    form.problem()?.let { throw TribeRefused(it) }
    if (!isConnected) throw NotConnectedException()
    val json = form.copy(pubkey = chat).toJson()
    val seed = seed
    run { time, state -> coreUpdateTribe(seed, time, state, coreGetDefaultTribeServer(state), json) }
    storage.updateTribeInfo(
        chat,
        form.name.trim(),
        form.img,
        form.pricePerMessageSat * 1_000L,
        form.escrowSat * 1_000L,
        pin = form.pin?.trim()?.takeIf { it.isNotEmpty() },
        allowAnyonePin = form.allowAnyonePin,
    )
    recordTribePrivacy(chat, form.approvalRequired)
}

/// Deletes a tribe this account owns, for everyone, and marks it left/deleted on this device.
suspend fun Engine.deleteTribe(chat: String) {
    if (!isConnected) throw NotConnectedException()
    val seed = seed
    run { time, state -> coreDeleteTribe(seed, time, state, coreGetDefaultTribeServer(state), chat) }
    setOwned(chat, false)
    storage.updateTribeMembership(chat, left = true, status = TribeStatus.DELETED)
}

/// Leaves a tribe: tells it (a type-15 message, paying the tribe's usual message price) and marks
/// it left on this device so later forwarded messages are dropped. An owner deletes instead ([deleteTribe]).
suspend fun Engine.leaveTribe(chat: String) {
    sendTribeCommand(chat, GROUP_LEAVE_MESSAGE_TYPE, TribeMembers.leaveBody(), store = false)
    val currentStatus = storage.contact(chat)?.tribeStatus ?: TribeStatus.ACTIVE
    storage.updateTribeMembership(chat, left = true, status = currentStatus)
}

// MARK: - Members

/// The tribe's members as its server lists them, with anyone whose join request here is still
/// unanswered. Throws `TribeRefused` when the server does not answer and nothing is pending.
suspend fun Engine.tribeMembers(chat: String): List<TribeMember> {
    val listed = listedMembers(chat)
    val requests = TribeMembers.pendingRequests(storage.messages(chat))
    if (listed == null && requests.isEmpty()) throw TribeRefused("The tribes server did not answer. Try again in a moment.")
    return TribeMembers.merge(listed ?: emptyList(), requests)
}

/// The tribe's members as its server lists them to the owner, and nothing else: no request stored here is added. Null when the
/// server does not answer. Only a list of [chat] is taken: another tribe's, read meanwhile, arrives the same way.
suspend fun Engine.listedMembers(chat: String): List<TribeMember>? {
    if (!isConnected) throw NotConnectedException()
    val seed = seed
    val answer = askAndAwaitOrNow(TRIBE_ANSWER_WAIT_MS, expect = { r -> r.tribeMembers?.let { TribeMembers.isListOf(it, chat) } == true }) {
        run { time, state -> coreListTribeMembers(seed, time, state, coreGetDefaultTribeServer(state), chat) }
    }
    return answer?.tribeMembers?.let(TribeMembers::parse)
}

/// Lets a member who asked to join in (a type-20 message answering their request).
suspend fun Engine.approveMember(chat: String, member: TribeMember) {
    sendTribeCommand(chat, MEMBER_APPROVE_MESSAGE_TYPE, TribeMembers.answerBody(member), store = true)
}

/// The owner approves [member] (a key) if the tribes server lists them waiting to join private tribe [chat]: a box's Jamie, in a
/// tribe the owner linked for it (`BoxJamies`; iOS `Engine.approveWaitingMember`). The server's list is the one place a request
/// names its key. False when they are not waiting.
suspend fun Engine.approveWaitingMember(chat: String, member: String): Boolean {
    val waiting = TribeMembers.waiting(tribeMembers(chat), member) ?: return false
    approveMember(chat, waiting)
    return true
}

/// [approveWaitingMember] as a box's Jamie is approved with ([BoxJamies]).
val Engine.jamieApprover: JamieApprover get() = JamieApprover { tribe, key -> approveWaitingMember(tribe, key) }

/// The owner's member list and Remove, as a tribe's Jamie row lists and removes another Jamie ([BoxJamies.removeOther]).
val Engine.tribeOwner: TribeOwner get() = object : TribeOwner {
    override val key: String get() = accountKey
    override suspend fun members(tribe: String): List<TribeMember>? = listedMembers(tribe)
    override suspend fun remove(tribe: String, member: String) = kickMember(tribe, member)
}

/// Whether a request to join [chat] waits here unanswered (stored, with no approve or reject naming it).
fun Engine.hasJoinRequest(chat: String): Boolean = TribeMembers.pendingRequests(storage.messages(chat)).isNotEmpty()

/// Turns a join request down (a type-21 message answering it).
suspend fun Engine.rejectMember(chat: String, member: TribeMember) {
    sendTribeCommand(chat, MEMBER_REJECT_MESSAGE_TYPE, TribeMembers.answerBody(member), store = true)
}

/// Removes a member from a tribe this account owns (a type-16 message naming them).
suspend fun Engine.kickMember(chat: String, memberPubkey: String) {
    sendTribeCommand(chat, GROUP_KICK_MESSAGE_TYPE, TribeMembers.kickBody(memberPubkey), store = false)
}

// MARK: - Pin

/// Whether this message can be pinned to the top of a tribe (PeelCore's
/// `Message.isPinnable`): any delivered user message — text (including GIFs),
/// attachment (image, video, audio, PDF or file), or call — excluding deleted
/// messages, membership/system notes, payments, boosts, requests, and own
/// messages the tribe has not yet delivered.
fun MessageRow.isPinnable(): Boolean {
    if (uuid.isNullOrBlank() || deleted) return false
    if (type != 0 && type != ATTACHMENT_MESSAGE_TYPE && type != CALL_MESSAGE_TYPE) return false
    return !fromMe || serverIndex != null || status == SendStatus.DELIVERED.raw
}

/// Picks out known tribe chats that received a live incoming `TribeRecord` (type 35)
/// signal. Never reads or trusts any field from the record body: inside a tribe every
/// message arrives under the tribe's key, so a member cannot tell a server-emitted
/// record from one another member relayed. Replayed history and own rows are ignored.
internal fun liveTribeRecordChats(rows: List<MessageRow>, isLive: Boolean, storage: Storage): List<String> {
    if (!isLive) return emptyList()
    val chats = LinkedHashSet<String>()
    for (row in rows) {
        if (row.fromMe || row.type != TRIBE_RECORD_MESSAGE_TYPE || row.chat == Engine.UNFILED_CHAT) continue
        if (storage.contact(row.chat)?.isTribe != true) continue
        chats.add(row.chat)
    }
    return chats.toList()
}

/// The tribes `Engine.refreshTribes` asks the registry about: every joined one, named or not, so a
/// tribe that moved to a new key is found by its old key's answer (the move's notice).
internal fun tribesToRefresh(tribes: Collection<ContactRow>): List<String> =
    tribes.filter { it.isTribe && it.ready && !it.left }.map { it.pubkey }

/// Coalesces per-tribe registry refreshes triggered by live `TribeRecord` signals so at
/// most one refresh per tribe is in flight at a time.
internal class TribeRefresher(
    private val scope: CoroutineScope,
    private val refresh: suspend (String) -> Unit,
) {
    private val inFlight = mutableSetOf<String>()

    /// Schedules a refresh of [chat] if one is not already in flight. Returns the launched
    /// [Job], or null when a refresh for [chat] is already in flight (coalesced).
    fun schedule(chat: String): Job? {
        synchronized(inFlight) {
            if (!inFlight.add(chat)) return null
        }
        return scope.launch {
            try {
                refresh(chat)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort refresh; failures leave the existing local metadata intact.
            } finally {
                synchronized(inFlight) { inFlight.remove(chat) }
            }
        }
    }
}

/// Minimum onion amount (1 sat) for `TribeCmd::Pin`.
internal const val PIN_FLOOR_MSAT = 1_000L

/// What pinning or unpinning a message costs to send (`TribeCmd::Pin`):
/// the owner is exempt from `price_per_message` and pays only the 1-sat
/// onion floor; any other member pays at least `pricePerMessageMsat` (and
/// at least the 1-sat floor), without escrow since the command is settled
/// directly and never forwarded.
internal fun pinAmountMsat(isOwner: Boolean, pricePerMessageMsat: Long): Long =
    if (isOwner) PIN_FLOOR_MSAT else pricePerMessageMsat.coerceAtLeast(PIN_FLOOR_MSAT)

/// Whether this account can post in the tribe (confirmed active member, not left).
internal fun ContactRow?.canPostInTribe(): Boolean =
    this != null && isTribe && !left && tribeStatus == TribeStatus.ACTIVE

/// Whether this account can pin or unpin a message in the tribe: the owner
/// (while still active in the tribe), or any confirmed active member when
/// `allowAnyonePin` is enabled.
internal fun canPinInTribe(
    contact: ContactRow?,
    isOwner: Boolean,
    allowAnyonePin: Boolean = contact?.allowAnyonePin == true,
): Boolean {
    if (!contact.canPostInTribe()) return false
    return isOwner || allowAnyonePin
}

/// Pins the message [uuid] in a tribe, or unpins with null: sends `TribeCmd::Pin` as an
/// onion to the tribe's key (`pin_message_onion`) so only `pin` is mutated without
/// overwriting the full tribe record. Allowed for the owner, or any confirmed active
/// member when `allowAnyonePin` is enabled.
suspend fun Engine.pinMessage(chat: String, uuid: String?, isOwner: Boolean? = null) {
    if (!isConnected) throw NotConnectedException()
    val contact = storage.contact(chat)
    val owner = isOwner ?: ownsTribe(chat, null)
    if (!canPinInTribe(contact, isOwner = owner)) {
        throw TribeRefused("Only the tribe owner can pin messages.")
    }
    val normalized = uuid?.trim()?.takeIf { it.isNotEmpty() }
    if (normalized != null && storage.messageByUuid(chat, normalized)?.isPinnable() != true) {
        throw TribeRefused("That message cannot be pinned.")
    }
    val amountMsat = pinAmountMsat(isOwner = owner, pricePerMessageMsat = contact?.pricePerMessageMsat ?: 0L)
    val (myAlias, _) = sentIdentity(chat, true)
    val alias = myAlias.ifBlank { "Peel user" }
    val seed = seed
    run { time, state ->
        corePinMessageOnion(seed, time, state, chat, normalized, amountMsat.toULong(), alias)
    }
    storage.updateTribePin(chat, normalized)
}

/// What a message to [tribe] pays: its stored price plus escrow, saturating, exactly what the
/// tribes server requires (`tribes/src/forward.rs`), but at least [SEND_FLOOR_MSAT]: the core
/// refuses a tribe message with no sats ("tribe messages must have sats"), so a free tribe sends 1 sat.
/// A tribe with no stored row has no known price, and guessing a low one would be rejected:
/// that is an error, never a default.
internal fun messageAmountMsat(tribe: ContactRow?): Long {
    checkNotNull(tribe) { "This tribe is not known yet, so its price is not either. Open it once it has loaded, then send again." }
    val price = tribe.pricePerMessageMsat.coerceAtLeast(0)
    val escrow = tribe.escrowMsat.coerceAtLeast(0)
    val sum = if (price > Long.MAX_VALUE - escrow) Long.MAX_VALUE else price + escrow
    return maxOf(sum, SEND_FLOOR_MSAT)
}

/// The least a tribe message carries: 1 sat, only because the core needs some sats to send. Not a price.
internal const val SEND_FLOOR_MSAT = 1_000L

// MARK: - Sending a tribe command

/// A tribe message that is a command, sent as any tribe message is (paying the tribe's price).
/// [store] keeps the row, so an approve or reject answers its request here at once.
private suspend fun Engine.sendTribeCommand(chat: String, type: Int, body: String, store: Boolean) {
    if (!isConnected) throw NotConnectedException()
    val amountMsat = tribeMessageAmountMsat(chat)
    val (myAlias, myPhoto) = sentIdentity(chat, true)
    val seed = seed
    val result = run { time, state ->
        coreSend(seed, time, chat, type.toUByte(), body, state, myAlias, myPhoto, amountMsat.toULong(), true)
    }
    if (!store) return
    val sent = result.msgs.firstOrNull()
    storage.insertMessages(
        listOf(
            MessageRow(
                uuid = sent?.uuid, serverIndex = null, type = type, chat = chat, fromMe = true, sender = null, body = body,
                msat = amountMsat, timestamp = System.currentTimeMillis(), tag = sent?.tag, paymentHash = sent?.paymentHash,
                status = "PENDING",
            ),
        ),
    )
}
