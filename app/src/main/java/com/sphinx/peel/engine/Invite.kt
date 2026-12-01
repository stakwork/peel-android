package com.sphinx.peel.engine

import org.json.JSONObject

/// An invite as the core reads it (`parseInvite`): the code a new account
/// registers with, the server that holds it, and who sent it. Ported from
/// PeelCore's `Engine.Invite` (EngineTypes.swift). `inviterContactInfo` is
/// `pubkey_lsp_scid`, what `addContact` takes.
data class Invite(
    val code: String,
    val server: String?,
    val inviterContactInfo: String?,
    val inviterAlias: String?,
) {
    /// What `Setting.INVITE` holds while the invite is waiting to be used.
    fun toJson(): String = JSONObject().apply {
        put("code", code)
        server?.let { put("server", it) }
        inviterContactInfo?.let { put("inviterContactInfo", it) }
        inviterAlias?.let { put("inviterAlias", it) }
    }.toString()

    companion object {
        /// The invite `Setting.INVITE` holds; null for no value, "" (cleared) or anything unreadable.
        fun fromJson(json: String?): Invite? {
            if (json.isNullOrBlank()) return null
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val code = o.optString("code").takeIf { it.isNotEmpty() } ?: return null
            return Invite(
                code = code,
                server = o.optString("server").takeIf { it.isNotEmpty() },
                inviterContactInfo = o.optString("inviterContactInfo").takeIf { it.isNotEmpty() },
                inviterAlias = o.optString("inviterAlias").takeIf { it.isNotEmpty() },
            )
        }
    }
}

/// Why an invite (or a contact code) was refused, in words for the person.
/// The messages for the invite cases are iOS's own where it has them.
class InviteProblem(message: String) : Exception(message) {
    companion object {
        val NOT_AN_INVITE get() = InviteProblem("That doesn't look like a Peel invite.")
        val TOO_LONG get() = InviteProblem("That is too long to be a Peel invite.")
        val NO_INVITER get() = InviteProblem("That invite names nobody to add.")
        val NO_SERVER get() = InviteProblem("The invite does not say which server to use.")
        /// A server named without TLS (to another machine) or unreadable (`ServerAddress.named`).
        val UNUSABLE_SERVER get() = InviteProblem("The invite names a server Peel can't use.")
    }
}

/// What the core's `parse_invite` says about a text, as plain fields, so the
/// rules around it need no native library to be tested.
data class InviteFields(
    val code: String,
    val lspHost: String?,
    val inviterContactInfo: String?,
    val inviterAlias: String?,
)

/// The one place the native library is touched for reading an invite.
fun interface InviteReader {
    /// Throws for text the core cannot read.
    fun read(inviteQr: String): InviteFields

    companion object {
        val Native = InviteReader { qr ->
            val parsed = uniffi.sphinxrs.parseInvite(qr)
            InviteFields(parsed.code, parsed.lspHost, parsed.inviterContactInfo, parsed.inviterAlias)
        }
    }
}

object InviteLink {
    /// Longer than any invite can be: what a QR code holds at most (iOS `ContactCode.maxLength`).
    const val MAX_LENGTH = 3000

    /// A pasted whole document is refused before it is walked (iOS `maxLength * 4` bytes).
    private const val MAX_BYTES = MAX_LENGTH * 4

    /// The official apps' invite link, `sphinx.chat://?action=i&d=…`: still read everywhere (the Sphinx apps', strut's, and
    /// invites Peel made before sphinx-rs v0.8.46), shown and handed on as its [PEEL_SCHEME] form.
    const val SCHEME = "sphinx.chat"

    /// Peel's own invite link, `peel://join?action=i&d=…`: the same sections as the [SCHEME] link (iOS `InviteLink`). The core
    /// reads it as it reads the [SCHEME] one and makes it (`makePeelInvite`, sphinx-rs v0.8.46, stakwork/sphinx#453), so every
    /// invite read here is handed on, shown and parsed as this form.
    const val PEEL_SCHEME = "peel"
    private const val PEEL_HOST = "join"
    private const val PEEL_PREFIX = "$PEEL_SCHEME://$PEEL_HOST?"
    private const val SPHINX_PREFIX = "$SCHEME://?"

    /// `link`, an invite link of either form, as `peel://join?…` with the same sections: what is shown, copied and shared.
    /// Anything else (not an invite link, or one whose result would not read back) is returned as it is.
    fun toPeelLink(link: String): String {
        val sections = sections(link)?.takeIf { invite(link) != null } ?: return link
        val shared = PEEL_PREFIX + sections
        return if (fromPeelLink(shared) == shared) shared else link
    }

    /// The invite in `peel://join?action=i&d=…`, as `peel://join?<the same query>` (the scheme and host in lower case); null
    /// for any other text, or one that is not an invite (exactly one `action=i`, a non-empty `d=`). No path, user info or
    /// fragment: any page can open a `peel:` link (iOS `fromPeelLink`).
    fun fromPeelLink(text: String?): String? {
        if (text.isNullOrEmpty() || text.length > MAX_LENGTH || text.any { it.isWhitespace() }) return null
        val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != PEEL_SCHEME || uri.host?.lowercase() != PEEL_HOST) return null
        if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
        if (uri.rawUserInfo != null || uri.rawFragment != null) return null
        val query = uri.rawQuery ?: return null
        return invite(PEEL_PREFIX + query)
    }

    /// What follows either link's prefix, in any case; null for other text.
    private fun sections(link: String): String? = listOf(PEEL_PREFIX, SPHINX_PREFIX)
        .firstOrNull { link.startsWith(it, ignoreCase = true) }
        ?.let { link.substring(it.length) }

    /// `link` when it is an invite link of either form with exactly one `action=i` and a `d=` that says something.
    private fun invite(link: String): String? {
        val parts = sections(link)?.split('&') ?: return null
        if (parts.count { it == "action=i" } != 1 || parts.none { it.startsWith("d=") && it.length > 2 }) return null
        return link
    }

    /// Reads what was pasted or scanned: the full link, or the bare `d=…`
    /// the core also reads. An invite must say who sent it (they are added
    /// once the account is online), and a signup needs the server it names.
    fun parse(text: String, reader: InviteReader = InviteReader.Native, requireServer: Boolean = true): Invite {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw InviteProblem.TOO_LONG
        // Every invite form as its `peel://join` link, which the core reads; anything else goes to the core as it came.
        val trimmed = normalized(text)
        if (trimmed.isEmpty()) throw InviteProblem.NOT_AN_INVITE
        if (trimmed.length > MAX_LENGTH) throw InviteProblem.TOO_LONG
        val parsed = try {
            reader.read(trimmed)
        } catch (e: Exception) {
            throw InviteProblem.NOT_AN_INVITE
        }
        if (parsed.code.isBlank()) throw InviteProblem.NOT_AN_INVITE
        val inviter = parsed.inviterContactInfo?.let { ContactCode.contactInfo(it.trim()) } ?: throw InviteProblem.NO_INVITER
        val server = parsed.lspHost?.trim()?.takeIf { it.isNotEmpty() }
        // A signup needs a server Peel connects to (TLS, or this device): checked here, before Continue, as iOS's
        // `Engine.signupInvite` does, so a malformed one never gets past the invite step.
        if (requireServer && server == null) throw InviteProblem.NO_SERVER
        if (requireServer && runCatching { ServerAddress.named(server!!) }.isFailure) throw InviteProblem.UNUSABLE_SERVER
        return Invite(
            code = parsed.code,
            server = server,
            inviterContactInfo = inviter,
            inviterAlias = parsed.inviterAlias?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    /// The text of an incoming `sphinx.chat://?action=i&d=…` or `peel://join?action=i&d=…` link, as its `peel://join?…` link
    /// (a `sphinx.chat` one that is not a whole invite comes as it is, for [parse] to refuse), or null for any other URI (so a
    /// link for something else, a tribe say, never lands in the invite field).
    fun fromDeepLink(scheme: String?, action: String?, uri: String?): String? {
        if (action != "i" || uri.isNullOrBlank()) return null
        return when (scheme?.lowercase()) {
            SCHEME -> toPeelLink(uri)
            PEEL_SCHEME -> fromPeelLink(uri)
            else -> null
        }
    }

    /// An invite link on the clipboard, `peel://join?…` too (docs/phases/46-invite-from-clipboard.md): strut's join page copies
    /// `sphinx.chat://?action=i&d=…` as it downloads Peel, since nothing carries a tapped link across an install; a worker
    /// may instead have copied the join link itself from the message it came in (`https://<strut>/public/join#action=i&…`,
    /// [fromJoinLink]) (docs/phases/51-pasted-invite.md). Each is taken as its `peel://join?…` link. Only a whole link, held
    /// to [fromDeepLink]'s rule (`action=i`) and naming a `d=`; anything else someone copied is null, so it never lands in the
    /// invite field.
    fun fromClipboard(text: String?): String? {
        val trimmed = text?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        // Not a link on its own: a shared invite message (InviteShare) carries one among its words.
        if (trimmed.any { it.isWhitespace() }) return if (startsWithLink(trimmed)) null else find(trimmed)
        if (trimmed.length > MAX_LENGTH) return null
        val link = when {
            trimmed.startsWith(SPHINX_PREFIX, ignoreCase = true) -> trimmed
            trimmed.startsWith("$PEEL_SCHEME://", ignoreCase = true) -> return fromPeelLink(trimmed)
            else -> fromJoinLink(trimmed) ?: return null
        }
        return invite(link)?.let(::toPeelLink)
    }

    /// Any form an invite arrives in, as its `peel://join?…` link, which the core reads: `peel://join?…` ([fromPeelLink]),
    /// strut's join link ([fromJoinLink]), a `sphinx.chat` link, or a shared message around one ([find]). Text that is none
    /// of them comes back trimmed, for the caller's own checks to refuse. Every onboarding invite source (paste, scan, the
    /// field) and [parse] go through it.
    fun normalized(text: String): String {
        val trimmed = text.trim()
        return fromClipboard(trimmed) ?: trimmed
    }

    /// Whether the text's first whitespace-separated word is itself an invite link (`peel://…`, `sphinx.chat://?…` or a join link). Text
    /// that begins so is someone's mangled link, not a message about one (iOS's rule), so [fromClipboard] refuses it and
    /// [parse] reads it as it always did, whole.
    private fun startsWithLink(text: String): Boolean {
        val first = text.trimStart().split(Regex("\\s+"), limit = 2)[0]
        return first.startsWith(SPHINX_PREFIX, ignoreCase = true) || first.startsWith("$PEEL_SCHEME://", ignoreCase = true) ||
            fromJoinLink(first) != null
    }

    /// The first invite in free text, as its `peel://join?…` link: the text is split on whitespace, each word stripped of
    /// punctuation a message wraps a link in, and the first one [fromClipboard] accepts wins. Null when there is none.
    fun find(text: String): String? {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        val edge = "<>()[]\"'`.,;:!?"
        return text.split(Regex("\\s+")).asSequence()
            .map { it.trim { c -> c in edge } }
            .filter { it.isNotEmpty() && it.length <= MAX_LENGTH }
            .mapNotNull { fromClipboard(it) }
            .firstOrNull()
    }

    /// The strut join page the Stadeum "Invite worker" flow uses today (stakwork/strut `src/public-join.ts`); change it
    /// here to move it. An https link is what a messenger makes tappable and what a phone can open before Peel is installed.
    const val JOIN_HOST = "https://strut.stadeum.stakwork.ai"

    /// The join link for an invite link of either form (`peel://join?…` or `sphinx.chat://?…`), as strut's `joinLink`
    /// (`src/payments/invites.ts`) makes it: the invite after `#` so it never reaches a server. Null for anything that is not
    /// an invite (no `action=i&`, no `d=`, a `#` or whitespace). No `a=` is added: an invite made in Peel opens no app.
    fun joinLink(link: String, host: String = JOIN_HOST): String? {
        val trimmed = link.trim()
        val q = sections(trimmed) ?: trimmed
        if (!q.startsWith("action=i&") || q.any { it == '#' || it.isWhitespace() }) return null
        if (q.split('&').none { it.startsWith("d=") && it.length > 2 }) return null
        return "${host.trimEnd('/')}/public/join#$q"
    }

    /// Strut's join page path (stakwork/strut `src/public-join.ts`): the invite rides after its `#`.
    private const val JOIN_PATH = "/public/join"

    /// The invite in strut's join link, `https://<strut>/public/join[?lang=…]#action=i&d=…&c=…&a=…`, as the
    /// `sphinx.chat://?action=i&…` link with the same sections ([fromClipboard] hands it on as its `peel://join` form); null
    /// for any other text. https only, no user info, the
    /// path exactly the join page's; the part after `#` is taken as the page takes it (a `sphinx.chat://?` before it dropped).
    fun fromJoinLink(text: String): String? {
        val hash = text.indexOf('#').takeIf { it >= 0 } ?: return null
        val page = runCatching { java.net.URI(text.substring(0, hash)) }.getOrNull() ?: return null
        if (page.scheme?.lowercase() != "https" || page.host.isNullOrEmpty() || page.rawUserInfo != null || page.rawPath != JOIN_PATH) return null
        val invite = text.substring(hash + 1).let { if (it.startsWith("$SCHEME://?", ignoreCase = true)) it.substring(SCHEME.length + 4) else it }
        return "$SCHEME://?$invite"
    }

    /// The section of a worker's invite link that names the app to open (docs/phases/41-worker-onboarding.md).
    const val APP_SECTION = "a="

    /// The public strut app a worker's invite link names, `…&a=<percent-encoded address>`, to open once the account is ready
    /// (docs/phases/41-worker-onboarding.md). It lives only in the link: the core finds `d=`/`c=`/`t=` by prefix and passes
    /// over it, so the link still goes to the core whole, and the mixer never sees it. Held to a `peel://open?url=` link's rules
    /// ([PublicAppLink.of]); null when there is no `a=`, more than one, or it fails them, and the invite is read as before.
    /// The sections are read as the core reads them, from whatever follows the first `?` or `#` (strut's join link carries the
    /// invite after `#`; docs/phases/51-pasted-invite.md), or the whole text when it has neither (a bare `d=…&a=…`).
    fun appOf(link: String): PublicAppLink? {
        val start = link.indexOfFirst { it == '?' || it == '#' }
        val sections = link.substring(start + 1).split('&').filter { it.startsWith(APP_SECTION) }
        val encoded = sections.singleOrNull()?.removePrefix(APP_SECTION) ?: return null
        return percentDecode(encoded)?.let(PublicAppLink::of)
    }
}
