package com.connor.notes.ui

sealed interface Screen {
    data object List : Screen
    data class Editor(val id: String?) : Screen   // null id = new note
}
