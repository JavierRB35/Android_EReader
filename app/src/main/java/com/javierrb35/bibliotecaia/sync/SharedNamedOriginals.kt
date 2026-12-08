package com.javierrb35.bibliotecaia.sync

import java.util.Locale

/** Native readable originals in the library folder keep their original names. */
internal object SharedNamedOriginals {
    private val formats = setOf("epub", "pdf", "mobi")
    private fun extension(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    internal fun validName(name: String): Boolean =
        name.isNotBlank() && name.length <= 240 &&
            name.none { it == '/' || it == '\\' || it.isISOControl() } &&
            !name.startsWith('.') && name.substringBeforeLast('.').isNotBlank() &&
            extension(name) in formats
}
