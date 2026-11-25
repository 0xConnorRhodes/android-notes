package com.connor.notes.ui.synced

/**
 * Create-from-search (design approved 2026-11-25, option B): while
 * searching, a round "+" button inside the search field (before the
 * clear button) creates a note named after the query, and the
 * no-results screen offers the same action as a row under the
 * "No notes match" text. The results list itself never gets a
 * create row.
 *
 * The new file is named exactly the query text plus `.org`
 * ("Casey curry" -> "Casey curry.org"), in the notes root.
 * The button and row show only when the query is non-empty, carries
 * no path separator, and no existing note's file name matches the
 * candidate. File-name comparison ignores case, the same case
 * handling the search itself uses (path contains, ignoreCase).
 */

/** Candidate filename for a search query, or "" when none can be created. */
internal fun candidateFilename(query: String): String {
    val q = query.trim()
    if (q.isEmpty() || q.contains('/') || q.contains('\\')) return ""
    return "$q.org"
}

/** True when some note's filename (basename of its path) equals [candidate], ignoring case. */
internal fun exactNoteExists(candidate: String, notePaths: Iterable<String>): Boolean {
    if (candidate.isEmpty()) return false
    return notePaths.any { it.substringAfterLast('/').equals(candidate, ignoreCase = true) }
}

/** Visibility for the in-field "+" button and the no-results create row. */
internal fun showCreateFromSearch(query: String, notePaths: Iterable<String>): Boolean {
    val candidate = candidateFilename(query)
    return candidate.isNotEmpty() && !exactNoteExists(candidate, notePaths)
}
