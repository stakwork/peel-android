package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// `Invite.toJson` uses org.json, which needs Robolectric on a plain JVM (see ServerConfigTest).
@RunWith(RobolectricTestRunner::class)
class InviteLinkTest {
    private val key = "02" + "ab".repeat(32)
    private val lsp = "03" + "cd".repeat(32)
    private val info = "${key}_${lsp}_123456"
    private val link = "sphinx.chat://?action=i&d=abc"
    private val peelLink = "peel://join?action=i&d=abc"

    private fun reader(
        code: String = "c0de", host: String? = "lsp.example:8883", inviter: String? = info, alias: String? = "Alice",
    ) = InviteReader { InviteFields(code, host, inviter, alias) }

    private fun refused(text: String, reader: InviteReader): String =
        try { InviteLink.parse(text, reader); fail("expected a refusal"); "" } catch (e: InviteProblem) { e.message!! }

    @Test
    fun `a full link is read`() {
        val invite = InviteLink.parse(link, reader())
        assertEquals(Invite("c0de", "lsp.example:8883", info, "Alice"), invite)
    }

    @Test
    fun `a bare d= is handed to the core as it is, and whitespace around is trimmed`() {
        var seen = ""
        InviteLink.parse("  d=abc\n", InviteReader { seen = it; InviteFields("c", "h:1", info, null) })
        assertEquals("d=abc", seen)
    }

    @Test
    fun `garbage the core cannot read is not an invite`() {
        val failing = InviteReader { throw IllegalArgumentException("no") }
        assertEquals("That doesn't look like a Peel invite.", refused("hello", failing))
        assertEquals("That doesn't look like a Peel invite.", refused("   ", failing))
    }

    @Test
    fun `over-length text is refused before the core sees it`() {
        var called = false
        val spy = InviteReader { called = true; InviteFields("c", "h:1", info, null) }
        val message = refused("d=" + "a".repeat(InviteLink.MAX_LENGTH), spy)
        assertTrue(message.contains("too long"))
        assertEquals(false, called)
        // A whole pasted document: refused on bytes.
        assertTrue(refused("x".repeat(InviteLink.MAX_LENGTH * 4 + 1), spy).contains("too long"))
        assertEquals(false, called)
    }

    @Test
    fun `an invite without an inviter is refused`() {
        assertEquals("That invite names nobody to add.", refused(link, reader(inviter = null)))
        assertEquals("That invite names nobody to add.", refused(link, reader(inviter = "not_contact_info")))
    }

    @Test
    fun `an invite without a server is refused for a signup, not for adding the inviter`() {
        assertEquals("The invite does not say which server to use.", refused(link, reader(host = null)))
        assertNull(InviteLink.parse(link, reader(host = " "), requireServer = false).server)
    }

    /// Checked on the invite step, so a malformed invite never gets past it (iOS `Engine.signupInvite`).
    @Test
    fun `an invite naming a server Peel can't use is refused for a signup, not for adding the inviter`() {
        for (host in listOf("lsp.example", "mqtt://lsp.example:1883", "ftp://lsp.example:21")) {
            assertEquals(host, "The invite names a server Peel can't use.", refused(link, reader(host = host)))
            assertEquals(host, host, InviteLink.parse(link, reader(host = host), requireServer = false).server)
        }
        // TLS by default, or plaintext to this device only.
        assertEquals("lsp.example:8883", InviteLink.parse(peelLink, reader()).server)
        assertEquals("mqtt://127.0.0.1:1883", InviteLink.parse(peelLink, reader(host = "mqtt://127.0.0.1:1883")).server)
    }

    @Test
    fun `either form of a well-formed invite passes the check, a malformed one does not`() {
        for (good in listOf(peelLink, link, "https://s.example/public/join#action=i&d=abc")) {
            assertEquals(good, "lsp.example:8883", InviteLink.parse(good, reader()).server)
        }
        val core = InviteReader { qr -> if (qr.contains("d=abc")) InviteFields("c0de", "lsp.example:8883", info, null) else throw IllegalArgumentException() }
        for (bad in listOf("peel://join?action=i", "peel://join?action=i&x=1", "hello")) {
            assertEquals(bad, "That doesn't look like a Peel invite.", refused(bad, core))
        }
    }

    @Test
    fun `the inviter's contact info is normalised and a blank alias dropped`() {
        val invite = InviteLink.parse(link, reader(inviter = info.uppercase(), alias = "  "))
        assertEquals(info, invite.inviterContactInfo)
        assertNull(invite.inviterAlias)
    }

    @Test
    fun `only an invite link prefills the invite step`() {
        assertEquals(peelLink, InviteLink.fromDeepLink("sphinx.chat", "i", "sphinx.chat://?action=i&d=abc"))
        assertEquals("x", InviteLink.fromDeepLink("SPHINX.CHAT", "i", "x"))
        assertNull(InviteLink.fromDeepLink("sphinx.chat", "tribeV2", "x"))
        assertNull(InviteLink.fromDeepLink("https", "i", "x"))
        assertNull(InviteLink.fromDeepLink("sphinx.chat", "i", " "))
    }

    @Test
    fun `an invite survives the setting it is stored in`() {
        val invite = Invite("c0de", "lsp:8883", info, "Alice")
        assertEquals(invite, Invite.fromJson(invite.toJson()))
        val bare = Invite("c0de", null, null, null)
        assertEquals(bare, Invite.fromJson(bare.toJson()))
        assertNull(Invite.fromJson(""))
        assertNull(Invite.fromJson(null))
        assertNull(Invite.fromJson("{not json"))
    }

    // A worker's invite link (docs/phases/41-worker-onboarding.md): `&a=` names the public app to open.
    private val worker = "https%3A%2F%2Facme.example.com%2Fpublic%2F%3Fapp%3Dworker"

    @Test
    fun `a worker's link names the app to open, by a peel-open link's rules`() {
        val app = InviteLink.appOf("sphinx.chat://?action=i&d=abc&c=def&a=$worker")!!
        assertEquals("https://acme.example.com/public/?app=worker", app.url)
        assertEquals("worker", app.app)
        assertEquals("https://acme.example.com", app.origin)
        assertEquals("https://acme.example.com", app.seller)
        assertEquals(PublicAppLink.of("https://acme.example.com/public/?app=worker"), app)
        // Anywhere in the link, and a plus stays a plus.
        assertEquals("https://acme.example.com/a+b", InviteLink.appOf("sphinx.chat://?a=https%3A%2F%2Facme.example.com%2Fa+b&action=i&d=abc")!!.url)
    }

    @Test
    fun `no a=, or one that fails the rules, opens nothing and leaves the invite as it is`() {
        assertNull(InviteLink.appOf(link))
        assertNull(InviteLink.appOf("$link&a="))
        // Not https (http only on this device's loopback).
        assertNull(InviteLink.appOf("$link&a=http%3A%2F%2Facme.example.com"))
        assertNull(InviteLink.appOf("$link&a=javascript%3Aalert(1)"))
        // A fragment, credentials, two apps.
        assertNull(InviteLink.appOf("$link&a=https%3A%2F%2Facme.example.com%2F%23x"))
        assertNull(InviteLink.appOf("$link&a=https%3A%2F%2Fu%3Ap%40acme.example.com"))
        assertNull(InviteLink.appOf("$link&a=https%3A%2F%2Facme.example.com%2F%3Fapp%3Da%26app%3Db"))
        // Two a= sections: neither.
        assertNull(InviteLink.appOf("$link&a=$worker&a=$worker"))
        // A broken escape.
        assertNull(InviteLink.appOf("$link&a=https%3A%2F%2Facme.example.com%2"))
        // Only a section named exactly `a`.
        assertNull(InviteLink.appOf("$link&aa=$worker"))
        assertNull(InviteLink.appOf("$link&app=$worker"))
        // The invite is read from the whole link, `a=` and all, as the core reads it (it passes over `a=`), as its peel://join form.
        var seen = ""
        val withApp = "$link&a=$worker"
        InviteLink.parse(withApp, InviteReader { seen = it; InviteFields("c0de", "lsp.example:8883", info, null) })
        assertEquals("$peelLink&a=$worker", seen)
    }

    @Test
    fun `an invite link on the clipboard is taken whole with its app, and nothing else someone copied is`() {
        val app = "https%3A%2F%2Fs.example%2F%3Fapp%3Dstrut%252Fworker%26solo%3D1%26public%3D1"
        val copied = "sphinx.chat://?action=i&d=abc&c=BBBB&a=$app"
        val asPeel = "peel://join?action=i&d=abc&c=BBBB&a=$app"
        assertEquals(asPeel, InviteLink.fromClipboard(copied))
        assertEquals("trimmed", asPeel, InviteLink.fromClipboard("  $copied\n"))
        assertEquals("https://s.example/?app=strut%2Fworker&solo=1&public=1", InviteLink.appOf(InviteLink.fromClipboard(copied)!!)?.url)
        assertEquals(peelLink, InviteLink.fromClipboard("SPHINX.CHAT://?action=i&d=abc"))
        for (other in listOf(
            null, "", "   ", "hello", "d=abc", "action=i&d=abc",
            "sphinx.chat://?action=tribeV2&pubkey=x",
            "sphinx.chat://?action=i", "sphinx.chat://?action=i&d=", "sphinx.chat://?d=abc",
            "sphinx.chat://?action=i&action=i&d=abc",
            "sphinx.chat://?action=i&d=abc and more words",
            "sphinx.chat://?action=i&d=" + "a".repeat(InviteLink.MAX_LENGTH),
        )) assertNull(other, InviteLink.fromClipboard(other))
    }

    // docs/phases/51-pasted-invite.md: the link a worker is sent is strut's join page, the invite after its `#`.
    private val tasks = "https%3A%2F%2Fs.example%2F%3Fapp%3Dstrut%252Fworker%26solo%3D1%26public%3D1%26input%3Dinvite%253Dstrut-invite.eyJ9.sig%2526type%253Dbook-scan-page"
    private val joinLink = "https://s.example/public/join#action=i&d=abc&c=BBBB&a=$tasks"

    @Test
    fun `strut's join link copied from a message is taken from the clipboard as the link the page opens Peel with`() {
        val asTapped = "peel://join?action=i&d=abc&c=BBBB&a=$tasks"
        assertEquals(asTapped, InviteLink.fromClipboard(joinLink))
        assertEquals(asTapped, InviteLink.fromClipboard("\n$joinLink "))
        // The page's own `?lang=`, an upper-case scheme, and a `sphinx.chat://?` after the `#` (the page drops it too).
        assertEquals(asTapped, InviteLink.fromClipboard("https://s.example/public/join?lang=es#action=i&d=abc&c=BBBB&a=$tasks"))
        assertEquals(asTapped, InviteLink.fromClipboard("HTTPS://s.example/public/join#action=i&d=abc&c=BBBB&a=$tasks"))
        assertEquals(asTapped, InviteLink.fromClipboard("https://s.example/public/join#sphinx.chat://?action=i&d=abc&c=BBBB&a=$tasks"))
        assertEquals(
            "https://s.example/?app=strut%2Fworker&solo=1&public=1&input=invite%3Dstrut-invite.eyJ9.sig%26type%3Dbook-scan-page",
            InviteLink.appOf(InviteLink.fromClipboard(joinLink)!!)?.url,
        )
        for (other in listOf(
            "http://s.example/public/join#action=i&d=abc",
            "https://s.example/public/joinx#action=i&d=abc",
            "https://s.example/join#action=i&d=abc",
            "https://s.example/public/join/#action=i&d=abc",
            "https://u:p@s.example/public/join#action=i&d=abc",
            "https://s.example/public/join",
            "https://s.example/public/join#",
            "https://s.example/public/join#action=tribeV2&pubkey=x",
            "https://s.example/public/join#action=i&d=",
            "https://s.example/public/join#action=i&d=abc and more",
            "peel://open?url=https%3A%2F%2Fs.example%2Fpublic%2Fjoin#action=i&d=abc",
        )) assertNull(other, InviteLink.fromClipboard(other))
    }

    @Test
    fun `an invite pasted or scanned in names its app wherever its sections start`() {
        val want = "https://s.example/?app=strut%2Fworker&solo=1&public=1&input=invite%3Dstrut-invite.eyJ9.sig%26type%3Dbook-scan-page"
        // Strut's join link, as copied from the message it came in: the invite is after `#`.
        assertEquals(want, InviteLink.appOf(joinLink)?.url)
        assertEquals(want, InviteLink.appOf("https://s.example/public/join?lang=es#action=i&d=abc&a=$tasks")?.url)
        // The link the page opens Peel with, and the bare sections the core also reads.
        assertEquals(want, InviteLink.appOf("sphinx.chat://?action=i&d=abc&a=$tasks")?.url)
        assertEquals(want, InviteLink.appOf("d=abc&c=BBBB&a=$tasks")?.url)
        // A join link with no `a=` opens nothing; the invite is read as before.
        assertNull(InviteLink.appOf("https://s.example/public/join#action=i&d=abc"))
        // Whatever form it came in, the core is handed its peel://join link with every section (it finds `d=`/`c=` by prefix and
        // passes over the rest).
        var seen = ""
        InviteLink.parse(joinLink, InviteReader { seen = it; InviteFields("c0de", "lsp.example:8883", info, null) })
        assertEquals("peel://join?action=i&d=abc&c=BBBB&a=$tasks", seen)
    }

    @Test
    fun `every form of an invite normalizes to the peel join link`() {
        assertEquals(peelLink, InviteLink.normalized("peel://join?action=i&d=abc"))
        assertEquals(peelLink, InviteLink.normalized("PEEL://JOIN/?action=i&d=abc"))
        assertEquals(peelLink, InviteLink.normalized("  https://s.example/public/join#action=i&d=abc\n"))
        assertEquals(peelLink, InviteLink.normalized(" $link "))
        assertEquals("peel://join?action=i&d=abc&a=x", InviteLink.normalized("peel://join?action=i&d=abc&a=x"))
    }

    @Test
    fun `text that is no invite comes back trimmed`() {
        assertEquals("not an invite", InviteLink.normalized("  not an invite "))
        for (text in listOf(
            "peel://join", "peel://join?action=i", "peel://join?action=i&d=", "peel://join?action=i&action=i&d=abc",
            "peel://join/x?action=i&d=abc", "peel://join?action=i&d=abc#x", "peel://open?action=i&d=abc",
        )) assertEquals(text, InviteLink.normalized(text))
    }

    @Test
    fun `parse reads a peel join link`() {
        assertEquals(Invite("c0de", "lsp.example:8883", info, "Alice"), InviteLink.parse("peel://join?action=i&d=abc", reader()))
    }

    /// The core (sphinx-rs v0.8.46) reads `peel://join` itself, so every invite form reaches it as that link.
    @Test
    fun `the core is handed the peel join link for every form`() {
        for (text in listOf(peelLink, link, "  $link\n", "https://s.example/public/join#action=i&d=abc", "PEEL://JOIN?action=i&d=abc")) {
            var seen = ""
            InviteLink.parse(text, InviteReader { seen = it; InviteFields("c", "h:1", info, null) })
            assertEquals(text, peelLink, seen)
        }
    }

    @Test
    fun `a peel join link is kept with its query, strictly`() {
        val query = "action=i&d=abc&c=BBBB&a=https%3A%2F%2Fs.example%2F"
        val taken = "peel://join?$query"
        assertEquals(taken, InviteLink.fromPeelLink("peel://join?$query"))
        assertEquals(taken, InviteLink.fromPeelLink("PEEL://JOIN/?$query"))
        assertEquals(taken, InviteLink.fromDeepLink("peel", "i", "peel://join?$query"))
        assertEquals(taken, InviteLink.fromClipboard("  peel://join?$query\n"))
        assertEquals(peelLink, InviteLink.fromDeepLink("sphinx.chat", "i", "sphinx.chat://?action=i&d=abc"))
        for (other in listOf(
            null, "", "peel://join", "peel://join?", "peel://join?action=i", "peel://join?action=i&d=", "peel://join?d=abc",
            "peel://join?action=i&action=i&d=abc", "peel://join?action=tribeV2&d=abc", "peel://join/x?action=i&d=abc",
            "peel://join?action=i&d=abc#frag", "peel://u@join?action=i&d=abc", "peel://joined?action=i&d=abc",
            "peel://tribe?action=i&d=abc", "peel://open?action=i&d=abc", "peel://join?action=i&d=abc and more",
            "https://join?action=i&d=abc",
        )) {
            assertNull(other, InviteLink.fromPeelLink(other))
            assertNull(other, InviteLink.fromClipboard(other))
            assertNull(other, InviteLink.fromDeepLink("peel", "i", other))
        }
        assertNull(InviteLink.fromDeepLink("peel", "tribeV2", "peel://join?action=i&d=abc"))
    }

    @Test
    fun `an invite is shared as a peel join link with the query unchanged`() {
        assertEquals("peel://join?action=i&d=abc&c=BBBB", InviteLink.toPeelLink("sphinx.chat://?action=i&d=abc&c=BBBB"))
        assertEquals("peel://join?action=i&d=abc", InviteLink.toPeelLink("SPHINX.CHAT://?action=i&d=abc"))
        assertEquals("nothing", InviteLink.toPeelLink("nothing"))
        val link = "sphinx.chat://?action=i&d=abc&c=BBBB"
        assertEquals("peel://join?action=i&d=abc&c=BBBB", InviteLink.fromPeelLink(InviteLink.toPeelLink(link)))
        // Made as peel://join since sphinx-rs v0.8.46: shared as made.
        assertEquals(peelLink, InviteLink.toPeelLink(peelLink))
        assertEquals(peelLink, InviteLink.toPeelLink("PEEL://JOIN?action=i&d=abc"))
        assertEquals("peel://join?action=i", InviteLink.toPeelLink("peel://join?action=i"))
        assertEquals(peelLink, InviteRecord("c", peelLink, 1, null, null, "t", InviteRecord.Status.READY, 0).shareLink)
        assertEquals("peel://join?action=i&d=abc", InviteRecord("c", "sphinx.chat://?action=i&d=abc", 1, null, null, "t", InviteRecord.Status.READY, 0).shareLink)
    }
}
