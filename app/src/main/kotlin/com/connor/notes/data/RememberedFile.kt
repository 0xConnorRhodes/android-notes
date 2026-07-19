package com.connor.notes.data

import kotlinx.serialization.Serializable

/** A "recent file" entry, mirroring the original's `RememberedFile`. Persisted in
 *  the preferences store and shown on the start page. */
@Serializable
data class RememberedFile(
    val name: String,
    val id: String,
    val uri: String,
    val type: String, // "native" | "asset" | "web" | "couch-synced"
    val pinnedIdx: Int = -1,
) {
    val isPinned: Boolean get() = pinnedIdx >= 0
}

enum class SortOrder { ascending, descending }

enum class RecentFilesSortKey { lastOpened, title, uri }
