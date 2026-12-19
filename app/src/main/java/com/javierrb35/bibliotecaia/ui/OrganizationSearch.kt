package com.javierrb35.bibliotecaia.ui

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** Presentation only: never changes persisted names, IDs, hierarchy or sortOrder. */
internal class OrganizationSearch<T>(items: List<T>, name: (T) -> String) {
    private val entries = items.map { item -> Entry(item, name(item), key(name(item))) }.let { rows ->
        val collator = Collator.getInstance(Locale("es", "ES")).apply {
            strength = Collator.PRIMARY
        }
        rows.sortedWith { a, b ->
            collator.compare(a.name, b.name).takeIf { it != 0 } ?: a.name.compareTo(b.name)
        }
    }

    private data class Entry<T>(val item: T, val name: String, val key: String)

    fun matching(query: String = ""): List<T> {
        val needle = key(query.trim())
        return entries.filter { needle.isEmpty() || it.key.contains(needle) }.map { it.item }
    }

    private companion object {
        val marks = Regex("\\p{M}+")
        fun key(value: String): String = marks.replace(
            Normalizer.normalize(value, Normalizer.Form.NFD), ""
        ).lowercase(Locale.ROOT)
    }
}

/** Checkboxes are keyed by identity, not by the changing position in a filtered list. */
internal class OrganizationSelection(initial: Set<String>) {
    private val checked = initial.toMutableSet()
    fun contains(id: String): Boolean = id in checked
    fun set(id: String, selected: Boolean) {
        if (selected) checked.add(id) else checked.remove(id)
    }
    fun ids(): Set<String> = checked.toSet()
}
