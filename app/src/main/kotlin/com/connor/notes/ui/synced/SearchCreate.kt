package com.connor.notes.ui.synced

/**
 * Create-from-search: while searching on the notes home, a circular FAB
 * offers to create a brand-new note named after the query.
 *
 * The candidate filename is purely mechanical — lowercase the query, join its
 * whitespace-separated words with hyphens, append `.org`:
 * "Casey curry" → "casey-curry.org". The FAB shows only when the query
 * is non-empty AND no existing note is named exactly the candidate (filename
 * equality, so a note in any folder suppresses it).
 */

/** Candidate filename for a search query, or "" for a blank query. */
internal fun candidateFilename(query: String): String {
    val q = query.trim()
    if (q.isEmpty()) return ""
    return q.lowercase().split(Regex("\\s+")).joinToString("-") + ".org"
}

/** True when some note's filename (basename of its path) equals [candidate]. */
internal fun exactNoteExists(candidate: String, notePaths: Iterable<String>): Boolean {
    return notePaths.any { it.substringAfterLast('/') == candidate }
}

/** FAB visibility: non-empty query and no existing note with the candidate filename. */
internal fun showCreateFromSearch(query: String, notePaths: Iterable<String>): Boolean {
    val candidate = candidateFilename(query)
    return candidate.isNotEmpty() && !exactNoteExists(candidate, notePaths)
}
