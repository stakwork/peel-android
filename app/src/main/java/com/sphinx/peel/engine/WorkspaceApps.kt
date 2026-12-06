package com.sphinx.peel.engine

import java.text.Collator
import org.json.JSONObject

/// An app a linked box lists to its member ([box]; docs/phases/59-box-apps.md), or a workspace app. Ported
/// from PeelCore's `WorkspaceApps.swift`; not ported: the icon table, `waiting`/own-strut apps (the Mac's), and
/// `AgentArtifact.Handle.isAppName` (approximated by [isAppName]).
data class WorkspaceApp(
    val peer: String?,
    val name: String,
    val title: String,
    val about: String? = null,
    val icon: String? = null,
    val version: String? = null,
    val release: String? = null,
    val problems: Int = 0,
    /// Shown from what was kept of a pinned app ([PinnedAppRecord]) until it answers.
    val refreshing: Boolean = false,
    /// The linked box it is on ([BoxLink.url]), with no [peer]: opened on that box as its member ([BoxesModel.page]).
    val box: String? = null,
) {
    /// The key it is pinned by: strut's `@<peer>/<name>` for a workspace's, `box:<box url>#<name>` for a box's. strut's app names
    /// have no `:` or `#`, and a box's address no `#`, so no box's key is ever a workspace's, the person's own, or another box's.
    val id: String get() = box?.let { boxKey(it, name) } ?: peer?.let { "@$it/$name" } ?: name

    /// Neither a workspace's nor a box's: the person's own (Peel's own strut, the Mac's; none on Android yet).
    val isOwn: Boolean get() = peer == null && box == null

    /// Where it comes from as the person reads it: `@workspace`, a box's short name ([BoxLink.shortName], no `@`), or Yours.
    val source: String get() = box?.let { BoxLink.shortName(it) } ?: peer?.let { "@$it" } ?: YOURS

    /// Under the title: where it comes from (when the apps come from several places, [AppsListing.several]) and its version.
    fun caption(showsSource: Boolean): String? =
        listOfNotNull(if (showsSource) source else null, version).takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /// Whether a search finds it: title, what it is for, or where it comes from.
    fun matches(query: String): Boolean =
        listOf(title, about ?: "", source).any { it.contains(query.trim(), ignoreCase = true) }

    companion object {
        const val YOURS = "Yours"
        private const val MAX_TITLE = 64
        private const val MAX_ABOUT = 400

        /// Single-lined, trimmed and capped (iOS `TextLine.clean`).
        internal fun clean(text: String, max: Int): String =
            text.map { if (it.isISOControl() || it.isWhitespace()) ' ' else it }.joinToString("")
                .replace(Regex(" {2,}"), " ").trim().take(max).trim()

        /// A name strut would give an app: `/`-separated segments of
        /// letters, digits, `.`, `_`, `-`, none empty or starting with a dot.
        fun isAppName(name: String): Boolean =
            name.length <= 128 && name.split("/").all { it.isNotEmpty() && !it.startsWith(".") && it.all { c -> c.isLetterOrDigit() && c.code < 128 || c in "._-" } }

        /// One entry of strut's `GET /apps`; null when not pinned as a tab or
        /// with a name strut would not have given it.
        fun parse(peer: String, json: JSONObject): WorkspaceApp? =
            if (json.opt("pinned") != true) null else entry(json, peer = peer, box = null)

        /// One entry as it reads, pinned or not: null with a name strut would not have given it.
        private fun entry(json: JSONObject, peer: String?, box: String?): WorkspaceApp? {
            val name = (json.opt("name") as? String)?.takeIf { it.isNotEmpty() && isAppName(it) } ?: return null
            fun text(key: String) = clean(json.optString(key, ""), 64).ifEmpty { null }
            return WorkspaceApp(
                peer = peer,
                name = name,
                title = clean(json.optString("title", ""), MAX_TITLE).ifEmpty { name },
                about = clean(json.optString("description", ""), MAX_ABOUT).ifEmpty { null },
                icon = text("icon"),
                version = text("activeVersion"),
                release = text("live"),
                problems = (json.opt("warnings") as? Int)?.coerceAtLeast(0) ?: 0,
                box = box,
            )
        }

        /// The apps in strut's `{ apps: [...] }` answer, in its order.
        fun listing(answer: String, peer: String): List<WorkspaceApp> {
            val apps = JSONObject(answer).optJSONArray("apps") ?: return emptyList()
            return (0 until apps.length()).mapNotNull { apps.optJSONObject(it)?.let { e -> parse(peer, e) } }
        }

        /// The libraries strut's own member page leaves out of its list (strut's `web/src/page.ts`, `LIBRARIES`): apps other apps
        /// build on, never opened alone.
        val LIBRARIES = setOf("strut/views")

        /// The apps a box lists to its member in its `{ apps: [...] }` answer, in its order, each on [box] ([BoxLink.url]): every one
        /// but the libraries, as the box's own member page lists them (`memberApps`), pinned as a tab or not. strut reads no query on
        /// `GET /apps`, and leaves admin-only apps out for a person token already.
        fun boxListing(answer: String, box: String): List<WorkspaceApp> {
            val apps = JSONObject(answer).optJSONArray("apps") ?: return emptyList()
            return (0 until apps.length()).mapNotNull { i ->
                apps.optJSONObject(i)?.let { entry(it, peer = null, box = box) }?.takeIf { it.name !in LIBRARIES }
            }
        }

        /// A box's app's key ([id]): `box:<box url>#<name>`.
        fun boxKey(box: String, name: String): String = "box:$box#$name"

        /// Whether [id] is a box's app's key.
        fun isBoxKey(id: String): Boolean = id.startsWith("box:")

        /// A–Z by title (natural number order, like `localizedStandardCompare`);
        /// one title in two places always the same way round.
        fun byTitle(apps: List<WorkspaceApp>): List<WorkspaceApp> {
            val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
            return apps.sortedWith { a, b -> compareStandard(collator, a.title, b.title).takeIf { it != 0 } ?: a.id.compareTo(b.id) }
        }

        private val digits = Regex("(\\d+)")

        private fun compareStandard(collator: Collator, a: String, b: String): Int {
            val pa = digits.split(a).zip(digits.findAll(a).map { it.value }.toList() + "")
            val pb = digits.split(b).zip(digits.findAll(b).map { it.value }.toList() + "")
            for (i in 0 until minOf(pa.size, pb.size)) {
                collator.compare(pa[i].first, pb[i].first).let { if (it != 0) return it }
                val na = pa[i].second.toBigIntegerOrNull()
                val nb = pb[i].second.toBigIntegerOrNull()
                if (na != null && nb != null) na.compareTo(nb).let { if (it != 0) return it }
            }
            return pa.size.compareTo(pb.size)
        }

        /// The sources `apps` come from: Yours first when any, then `@peer` A–Z, then each box's short name A–Z.
        fun sources(apps: List<WorkspaceApp>): List<String> =
            (if (apps.any { it.isOwn }) listOf(YOURS) else emptyList()) +
                apps.mapNotNull { it.peer }.toSortedSet().map { "@$it" } +
                boxes(apps).map { BoxLink.shortName(it) }.distinct()

        /// The boxes `apps` come from, A–Z by short name (then address, for two with the same name).
        private fun boxes(apps: List<WorkspaceApp>): List<String> =
            apps.mapNotNull { it.box }.distinct().sortedWith(compareBy<String>({ BoxLink.shortName(it).lowercase() }, { it }))

        /// Apps' order (docs/phases/59-box-apps.md): the workspaces' apps A–Z by title, as before, then each box's, boxes A–Z by short
        /// name, each box's apps A–Z by title. The same app on Hive and on a box is listed twice, each under its own source.
        fun ordered(apps: List<WorkspaceApp>): List<WorkspaceApp> =
            byTitle(apps.filter { it.box == null }) + boxes(apps).flatMap { box -> byTitle(apps.filter { it.box == box }) }

        /// `apps` from `source` (all when null) that `query` finds, in order.
        fun filter(apps: List<WorkspaceApp>, query: String, source: String?): List<WorkspaceApp> =
            apps.filter { (source == null || it.source == source) && it.matches(query) }
    }
}
