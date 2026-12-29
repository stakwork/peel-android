package com.sphinx.peel.engine

import java.net.URI
import org.json.JSONObject

// Which links show their pages' titles and icons unasked, and where those may be read from (stakwork/peel#816, iOS
// `ChatRow.loadsLinkPreviews` and `LinkPreview`). Reading a page tells its site this device's address and when the message
// was read, and someone else chose the address. Pure, JVM-tested.
object LinkPreviewRules {
    /// In a message with more than this many links, none load: each is a request from this device.
    const val MOST_PREVIEWS = 10

    /// What a post an automation made as its person starts with (iOS `Message.agentPrefix`).
    const val AGENT_PREFIX = "[Agent] "

    private val localSuffixes = listOf("localhost", "local", "internal", "lan", "home.arpa")
    private val plainHost = Regex("^[a-z0-9.-]+$")
    private val numericLabel = Regex("^(0x[0-9a-f]*|[0-9]+)$")

    /// An https URL on a named host out on the internet (iOS `Web.isPublic`): no credentials, no IP address (every private
    /// range is one; the resolver also reads `127.1` and `2130706433` as addresses), a name with a dot, and not one only this
    /// network resolves. Judged by the name as written: a public name that resolves to a private address is not caught here.
    fun isPublic(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() != "https" || uri.rawUserInfo != null) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.isEmpty() || !plainHost.matches(host) || '.' !in host) return false
        if (host.split('.').all { numericLabel.matches(it) }) return false
        return localSuffixes.none { host == it || host.endsWith(".$it") }
    }

    /// Whether an agent chose these words, though a person sent them (iOS `Message.keepsLinksUnread`): marked
    /// `metadata.peel.previews: false` by the sending Mac, or, from an older Peel, starting with [AGENT_PREFIX].
    fun keepsLinksUnread(content: String?, body: String?): Boolean {
        if (content?.startsWith(AGENT_PREFIX) == true) return true
        val metadata = runCatching { JSONObject(body ?: return false).opt("metadata") as? String }.getOrNull() ?: return false
        val peel = runCatching { JSONObject(metadata).optJSONObject("peel") }.getOrNull() ?: return false
        return peel.opt("previews") == false
    }

    /// Whether others' links in a chat may load (iOS `AppModel.loadsContactLinks`): a direct message, not the agent's, with
    /// someone you have written to (anyone with your code can add you, and the core asks nobody), while Auto download media
    /// is on. Never a tribe member's.
    fun othersLoad(isTribe: Boolean, isAgent: Boolean, autoDownload: Boolean, youWroteThere: Boolean): Boolean =
        autoDownload && !isTribe && !isAgent && youWroteThere

    /// Whether one message's links load: yours, or another's where [othersLoad]; never words an agent chose, nor a message
    /// of more than [MOST_PREVIEWS] links.
    fun loads(fromMe: Boolean, othersLoad: Boolean, keepsUnread: Boolean, text: String): Boolean =
        (fromMe || othersLoad) && !keepsUnread && MessageMarkup.findLinks(text).size <= MOST_PREVIEWS
}
