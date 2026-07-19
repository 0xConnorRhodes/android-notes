package com.connor.notes.ui.narrow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.connor.notes.NotesApp
import com.connor.notes.data.WritableDataSource
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.applyDefaultVisibility
import com.connor.notes.org.replaceNode
import com.connor.notes.org.sectionForTarget
import com.connor.notes.org.toPlainText
import com.connor.notes.ui.resolveSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class NarrowUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "",
    val doc: OrgDocument? = null,
    val section: OrgSection? = null,
)

/** Loads the parent document and resolves the narrow [target] to a section.
 *  Edit-back splices an edited section back into the parent doc and writes it. */
class NarrowViewModel(
    private val app: NotesApp,
    val sourceType: String,
    val sourceArg: String,
    private val target: String,
) : ViewModel() {

    private val _state = MutableStateFlow(NarrowUiState())
    val state = _state.asStateFlow()
    val source = resolveSource(app, app, sourceType, sourceArg)

    init { load() }

    private fun load() {
        val src = source ?: run {
            _state.value = NarrowUiState(loading = false, error = "No data source"); return
        }
        viewModelScope.launch {
            try {
                val text = src.content()
                val doc = withContext(Dispatchers.Default) {
                    OrgParser.parse(text).also { applyDefaultVisibility(it) }
                }
                val section = doc.sectionForTarget(target)
                _state.value = NarrowUiState(
                    loading = false,
                    title = section?.headline?.toPlainText() ?: target,
                    doc = doc,
                    section = section,
                )
                if (section == null) _state.value = _state.value.copy(error = "Section not found: $target")
            } catch (e: Exception) {
                _state.value = NarrowUiState(loading = false, error = e.message ?: e.toString())
            }
        }
    }

    /** The text to seed the editor with: just this section's serialization. */
    fun sectionMarkup(): String? =
        state.value.section?.let { OrgSerializer.serializeSection(it) }

    /** Splice an edited section back into the parent doc and persist. */
    fun applySectionEdit(editedMarkup: String, onResult: (Boolean, String?) -> Unit) {
        val original = state.value.section ?: return onResult(false, "No section")
        val doc = state.value.doc ?: return onResult(false, "No document")
        val src = source as? WritableDataSource ?: return onResult(false, "Read-only source")
        viewModelScope.launch {
            try {
                val editedDoc = withContext(Dispatchers.Default) { OrgParser.parse(editedMarkup) }
                val editedSection = editedDoc.sections.firstOrNull()
                    ?: return@launch onResult(false, "Edit produced no section")
                // Re-level the edited section to match the original's depth so the
                // splice doesn't change the tree structure.
                val relabeled = relabel(editedSection, original.headline?.level ?: 1)
                val newDoc = doc.replaceNode(original, relabeled) as OrgDocument
                val markup = OrgSerializer.serialize(newDoc)
                withContext(Dispatchers.IO) { src.write(markup) }
                _state.value = _state.value.copy(section = relabeled, doc = newDoc)
                onResult(true, "Saved")
            } catch (e: Exception) {
                onResult(false, e.message)
            }
        }
    }

    private fun relabel(section: OrgSection, level: Int): OrgSection {
        val h = section.headline ?: return section
        val newH = h.copy(level = level)
        return OrgSection(newH, section.body)
    }

    companion object {
        fun factory(app: NotesApp, type: String, arg: String, target: String): ViewModelProvider.Factory =
            com.connor.notes.ui.viewModelFactory { NarrowViewModel(app, type, arg, target) }
    }
}
