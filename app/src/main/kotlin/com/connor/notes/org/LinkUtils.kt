package com.connor.notes.org

import com.connor.notes.data.DataSource
import com.connor.notes.net.Tls
import okhttp3.Request

/** Link helpers — a focused port of the original's `pages/document/links.dart`:
 *  `#+LINK:` abbreviation expansion, org-document URL detection, and relative
 *  file-link classification. */

private val linkAbbreviationRe = Regex("^(\"[^\"]+\"|\\S+)\\s+(\\S+)$")

data class LinkAbbreviation(val linkword: String, val format: String)

/** Read `#+LINK: linkword format` declarations from the document. */
fun OrgDocument.linkAbbreviations(): List<LinkAbbreviation> = keywords
    .filter { it.key.equals("LINK", ignoreCase = true) }
    .mapNotNull { kw ->
        val m = linkAbbreviationRe.matchEntire(kw.value.trim()) ?: return@mapNotNull null
        val lw = m.groupValues[1].let { if (it.startsWith("\"")) it.trim('"') else it }
        LinkAbbreviation(lw, m.groupValues[2])
    }

/** Expand an abbreviated link (`linkword:tag`) using the doc's #+LINK: table. */
fun OrgDocument.expandAbbreviatedUrl(location: String): String? {
    val colon = location.indexOf(':')
    if (colon < 0) return null
    val linkword = location.substring(0, colon)
    val tag = location.substring(colon + 1)
    val abbr = linkAbbreviations().firstOrNull { it.linkword.equals(linkword, ignoreCase = true) }
        ?: return null
    val f = abbr.format
    return when {
        f.contains("%s") -> f.replaceFirst("%s", tag)
        f.contains("%h") -> f.replaceFirst("%h", java.net.URLEncoder.encode(tag, "UTF-8"))
        else -> f + tag
    }
}

/** Heuristic: does [target] look like a path to an org file? */
fun looksLikeOrgPath(target: String): Boolean =
    target.substringBefore('#').substringBefore('?').lowercase().endsWith(".org")

/** Classify a link target that is a bare/bracket file reference.
 *  Returns the relative path if it looks like a relative file link, else null. */
fun relativeFileTarget(target: String): String? {
    val t = target.trim()
    if (t.startsWith("file:")) {
        val p = t.substring(5)
        return p.removePrefix("./").ifEmpty { return null }
    }
    if (t.startsWith("./") || t.startsWith("../")) return t
    // Bare relative path: no scheme, not a fragment/id/cite, has a file-ish shape.
    if (t.contains("://")) return null
    if (t.startsWith("#") || t.startsWith("*")) return null
    if (t.startsWith("(")) return null
    if (t.contains(':') && !t.startsWith('/')) return null // scheme-ish
    if (t.isEmpty()) return null
    return t
}

/** Probe a URL to decide whether it points at an Org document (HEAD request +
 *  .org suffix check). Mirrors the original's `looksLikeOrgLink`. Best-effort: any
 *  I/O failure returns false. */
suspend fun looksLikeOrgLink(url: String): Boolean {
    if (url.lowercase().endsWith(".org")) return true
    if (url.startsWith("org-social:", true)) return true
    return runCatching {
        val client = Tls.newClient()
        val req = Request.Builder().url(url).head().build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@runCatching false
            val ct = res.header("content-type")?.lowercase() ?: return@runCatching false
            if (ct.startsWith("text/org") || ct.startsWith("text/plain")) return@runCatching true
            if (ct.startsWith("application/octet-stream") &&
                !url.substringAfterLast('/', "").contains('.')
            ) return@runCatching true
            false
        }
    }.getOrDefault(false)
}

/** Resolve a relative target against [source] and read its bytes, if the
 *  source supports relative resolution (asset/web/couch do; native does not). */
suspend fun resolveRelativeBytes(source: DataSource, relativePath: String): ByteArray? =
    runCatching { source.resolveRelative(relativePath).bytes() }.getOrNull()
