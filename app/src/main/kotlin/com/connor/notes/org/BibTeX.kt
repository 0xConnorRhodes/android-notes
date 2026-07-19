package com.connor.notes.org

/** A tiny BibTeX reader — enough to resolve `[cite:@key]` citations the way
 *  the original app does (via `petit_bibtex` on the Dart side). Handles one or many
 *  `@type{key, field = {value}, field2 = "value2", …}` entries, nested braces
 *  in values, and `@string`/`@comment` skimming. It is intentionally lenient. */
object BibTeX {

    data class Entry(val type: String, val key: String, val fields: Map<String, String>)

    private val entryStart = Regex("@(\\w+)\\s*\\{", RegexOption.IGNORE_CASE)

    fun parse(text: String): List<Entry> {
        val out = mutableListOf<Entry>()
        var i = 0
        while (i < text.length) {
            val m = entryStart.find(text, i) ?: break
            val type = m.groupValues[1]
            val bodyStart = m.range.last + 1
            val braces = matchBraces(text, bodyStart)
            if (braces == null) { i = m.range.last + 1; continue }
            val bodyEnd = braces.first
            val body = text.substring(bodyStart, bodyEnd)
            when (type.lowercase()) {
                "string", "comment", "preamble" -> { /* skip */ }
                else -> parseEntryBody(type, body)?.let(out::add)
            }
            i = bodyEnd + 1
        }
        return out
    }

    private fun parseEntryBody(type: String, body: String): Entry? {
        // key, field=value, field=value
        val parts = splitTopLevel(body, ',')
        if (parts.isEmpty()) return null
        val key = parts.first().trim()
        if (key.isEmpty()) return null
        val fields = LinkedHashMap<String, String>()
        for (part in parts.drop(1)) {
            val eq = part.indexOf('=')
            if (eq < 0) continue
            val name = part.substring(0, eq).trim().lowercase()
            val raw = part.substring(eq + 1).trim()
            if (name.isNotEmpty()) fields[name] = unquote(raw)
        }
        return Entry(type, key, fields)
    }

    /** Split on [sep] at brace/paren depth 0. */
    private fun splitTopLevel(s: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var depth = 0
        var inStr: Char? = null
        for (c in s) {
            when {
                inStr != null -> {
                    cur.append(c)
                    if (c == inStr) inStr = null
                }
                c == '"' || c == '\'' -> { inStr = c; cur.append(c) }
                c == '{' || c == '(' -> { depth++; cur.append(c) }
                c == '}' || c == ')' -> { depth--; cur.append(c) }
                c == sep && depth == 0 -> { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun matchBraces(s: String, from: Int): Pair<Int, Char>? {
        var depth = 0
        for (i in from until s.length) {
            when (s[i]) {
                '{', '(' -> depth++
                '}', ')' -> { depth--; if (depth == 0) return i to s[i] }
            }
        }
        return null
    }

    private fun unquote(raw: String): String {
        val t = raw.trim()
        return when {
            t.startsWith('{') && t.endsWith('}') -> t.substring(1, t.length - 1)
            t.startsWith('"') && t.endsWith('"') -> t.substring(1, t.length - 1)
            else -> t
        }.replace(Regex("\\s+"), " ")
    }

    /** Pretty-print a field value: strip one layer of braces/quotes, expand
     *  month abbreviations, decorate pages/volume/number — mirrors the original's
     *  `EntryPresentation.getPrettyValue`. */
    fun prettyValue(fields: Map<String, String>, key: String): String? {
        val v = fields[key] ?: return null
        var r = v.trim()
        // Peel brace/quote/url wrappers.
        while (true) {
            val peeled = when {
                r.startsWith("{") && r.endsWith("}") -> r.substring(1, r.length - 1)
                r.startsWith("\"") && r.endsWith("\"") -> r.substring(1, r.length - 1)
                r.startsWith("\\url{") && r.endsWith("}") -> r.substring(5, r.length - 1)
                else -> break
            }
            r = peeled
        }
        r = r.replace(Regex("\\{([^}]*)}"), { it.groupValues[1] })
        r = when (key) {
            "pages" -> if (r.contains('-') || r.contains(',')) "pp. ${r.replace("--", "–")}" else "p. $r"
            "volume" -> "Vol. $r"
            "number" -> "No. $r"
            "month" -> expandMonth(r)
            else -> r
        }
        if (key == "doi" && !r.contains("://") && !r.startsWith("doi:")) r = "doi:$r"
        return r
    }

    private fun expandMonth(m: String): String = when (m.lowercase()) {
        "jan" -> "January"; "feb" -> "February"; "mar" -> "March"; "apr" -> "April"
        "may" -> "May"; "jun" -> "June"; "jul" -> "July"; "aug" -> "August"
        "sep" -> "September"; "oct" -> "October"; "nov" -> "November"; "dec" -> "December"
        else -> m
    }

    fun entryUrl(fields: Map<String, String>): String? {
        val raw = prettyValue(fields, "url") ?: prettyValue(fields, "howpublished") ?: prettyValue(fields, "doi")
            ?: return null
        return when {
            raw.startsWith("doi:") -> "https://doi.org/" + raw.substring(4)
            raw.contains("://") -> raw
            else -> null
        }
    }
}

/** Extract `#+BIBLIOGRAPHY: path` targets from a document's keywords. */
fun OrgDocument.bibliographies(): List<String> = keywords
    .filter { it.key.equals("BIBLIOGRAPHY", ignoreCase = true) }
    .mapNotNull { kw ->
        val v = kw.value.trim()
        when {
            v.isEmpty() -> null
            v.startsWith("\"") && v.endsWith("\"") -> v.substring(1, v.length - 1)
            else -> v
        }
    }
