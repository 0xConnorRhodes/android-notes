package com.connor.notes.ui

import com.connor.notes.sync.NoteEntry
import java.util.Locale

// Folder/path helpers behind the home list. Pure functions of the tree the
// list is showing, so they behave the same on the cached snapshot (before the
// first listing) and on the directory listing, and a folder that a sync adds
// or removes under the user is just a different input.

/** Folder paths ([currentFolder] up one level), with a trailing '/'. "" = root. */
internal fun parentFolder(folder: String): String {
    val trimmed = folder.removeSuffix("/")
    if (trimmed.isEmpty()) return ""
    val up = trimmed.substringBeforeLast('/', "")
    return if (up.isEmpty()) "" else "$up/"
}

/** Direct subfolder names (no trailing slash) immediately under [currentFolder]. */
internal fun childFolders(entries: List<NoteEntry>, currentFolder: String): List<String> {
    val prefix = currentFolder
    val seen = LinkedHashSet<String>()
    for (e in entries) {
        if (!e.path.startsWith(prefix)) continue
        val rest = e.path.removePrefix(prefix)
        val slash = rest.indexOf('/')
        if (slash >= 0) seen += prefix + rest.substring(0, slash)
    }
    return seen.sortedBy { it.substringAfterLast('/').lowercase(Locale.getDefault()) }
}

/** Notes that live directly inside [currentFolder] (no deeper '/' after it). */
internal fun directNotes(entries: List<NoteEntry>, currentFolder: String): List<NoteEntry> {
    return entries.filter { e ->
        e.path.startsWith(currentFolder) && !e.path.removePrefix(currentFolder).contains('/')
    }
}

/** Every note anywhere under [currentFolder]'s subtree (root → all notes). */
internal fun subtreeNotes(entries: List<NoteEntry>, currentFolder: String): List<NoteEntry> {
    if (currentFolder.isEmpty()) return entries
    return entries.filter { it.path.startsWith(currentFolder) }
}
