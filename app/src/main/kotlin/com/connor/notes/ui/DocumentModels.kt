package com.connor.notes.ui

/** A document search query: plain substring or regular expression. */
data class SearchQuery(
    val queryString: String,
    val type: QueryType = QueryType.plain,
) {
    val isEmpty: Boolean get() = queryString.isEmpty()

    /** Compile to a matcher returning match ranges within a string. */
    fun matches(text: String): List<IntRange> {
        if (isEmpty) return emptyList()
        return when (type) {
            QueryType.plain -> {
                val idxs = mutableListOf<IntRange>()
                var start = 0
                while (true) {
                    val i = text.indexOf(queryString, start, ignoreCase = true)
                    if (i < 0) break
                    idxs += i until (i + queryString.length)
                    start = i + queryString.length
                }
                idxs
            }
            QueryType.regex -> {
                val re = runCatching { Regex(queryString, RegexOption.IGNORE_CASE) }.getOrNull() ?: return emptyList()
                re.findAll(text).map { it.range }.toList()
            }
        }
    }
}

enum class QueryType { plain, regex }

/** Sparse-tree filter: sections matching any of these facets are kept, along
 *  with their ancestors (mirrors the original's FilterData). Empty == no filter. */
data class FilterData(
    val keywords: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val priorities: List<String> = emptyList(),
    val customFilter: String = "",
) {
    val isEmpty: Boolean
        get() = keywords.isEmpty() && tags.isEmpty() && priorities.isEmpty() && customFilter.isBlank()
}
