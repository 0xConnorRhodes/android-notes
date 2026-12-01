package com.connor.notes.data

/** The editor toolbar's buttons, in shipped default order (15 kept buttons in
 *  their historical order, then the 7 new ones). The enum is the single
 *  source of truth for the button list; persistence stores ids and
 *  re-derives order/visibility from it, so a future app update that adds an
 *  enum entry automatically appends the new button (visible) at the end of
 *  any saved custom order.
 *
 *  Pure data (no Android/Compose deps) so JVM unit tests can exercise the
 *  parse/serialize round trip. */
enum class ToolbarButton(val id: String, val label: String) {
    Undo("undo", "Undo"),
    Redo("redo", "Redo"),
    Headline("headline", "Insert headline"),
    UnorderedList("unordered_list", "Unordered list"),
    OrderedList("ordered_list", "Ordered list"),
    Outdent("outdent", "Outdent"),
    Indent("indent", "Indent"),
    Bold("bold", "Bold"),
    Italic("italic", "Italic"),
    Underline("underline", "Underline"),
    Strikethrough("strikethrough", "Strikethrough"),
    Code("code", "Code"),
    Link("link", "Link"),
    Hyperlink("hyperlink", "Insert hyperlink"),
    AttachImage("attach_image", "Attach image"),
    InsertDate("insert_date", "Insert date"),
    SpecialKey("special_key", "Special Key"),
    CheckList("check_list", "Check list"),
    DuplicateLines("duplicate_lines", "Duplicate lines"),
    DeleteLines("delete_lines", "Delete lines"),
    InsertSnippet("insert_snippet", "Insert snippet"),
    StartNewLine("start_new_line", "Start new line"),
    Quote("quote", "Quote"),
    Tags("tags", "Add tags");

    companion object {
        fun fromId(id: String): ToolbarButton? = entries.firstOrNull { it.id == id }

        /** Comma-separated ids → button list in saved order. Unknown ids are
         *  dropped (removed button), and enum entries missing from the string
         *  (a new button from an app update) are appended at the end, so they
         *  always appear on the bar. Duplicates keep their first position. */
        fun parseOrder(csv: String?): List<ToolbarButton> {
            val ids = csv?.split(',')?.mapNotNull { fromId(it.trim()) } ?: emptyList()
            val seen = linkedSetOf<ToolbarButton>()
            ids.forEach { seen.add(it) }
            entries.forEach { seen.add(it) } // append unknown-to-prefs buttons last
            return seen.toList()
        }

        fun serializeOrder(order: List<ToolbarButton>): String =
            order.joinToString(",") { it.id }

        fun parseHidden(csv: String?): Set<ToolbarButton> =
            csv?.split(',')?.mapNotNull { fromId(it.trim()) }?.toSet() ?: emptySet()

        fun serializeHidden(hidden: Set<ToolbarButton>): String =
            hidden.joinToString(",") { it.id }
    }
}

/** A snapshot of the toolbar customization prefs, rendered by the editor bar.
 *  Hosts collect the prefs flow and hand the current value to [com.connor.notes.ui.editor.OrgEditor],
 *  so a change made in settings recomposes an already-open editor immediately. */
data class ToolbarConfig(
    /** The whole bar (all three edit surfaces). */
    val visible: Boolean = true,
    /** Full button order, hidden ones included (they keep their slot). */
    val order: List<ToolbarButton> = ToolbarButton.entries.toList(),
    /** Buttons currently not rendered. */
    val hidden: Set<ToolbarButton> = emptySet(),
) {
    /** Buttons the bar renders, in order. */
    val shown: List<ToolbarButton> get() = order.filter { it !in hidden }
}
