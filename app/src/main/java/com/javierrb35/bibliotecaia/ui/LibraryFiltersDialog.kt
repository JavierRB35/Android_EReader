package com.javierrb35.bibliotecaia.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Names offered by «Filtros», already sorted and searchable. Build it off the main
 * thread: sorting thousands of tags there froze the screen.
 */
internal class LibraryFilterOptions(categories: List<String>, tags: List<String>, collections: List<String>) {
    val categories = index(categories)
    val tags = index(tags)
    val collections: List<Pair<String, String>> = index(collections).matching()

    private fun index(names: List<String>) = OrganizationSearch(names.distinct().map { it to it }) { it.second }
}

/**
 * «Filtros y ordenación». It is on screen as soon as it is asked for: the names that
 * come from the database are filled in when they are read, and until then their
 * fields say «Cargando…» and keep the filter that was already set.
 */
internal object LibraryFiltersDialog {
    fun show(
        context: Context, scope: CoroutineScope, old: LibrarySearch.Filters, sortLabels: List<Pair<String, String>>,
        options: suspend () -> LibraryFilterOptions, years: suspend () -> List<Int>,
        onApply: (LibrarySearch.Filters) -> Unit
    ): AlertDialog {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val category = SearchableField(container, "Género o categoría", old.category)
        val tag = SearchableField(container, "Etiqueta", old.tag)
        val collection = SpinnerField(container, "Colección", old.collection)
        val format = SpinnerField(container, "Formato", old.format)
            .apply { fill(listOf("" to "Todos", "EPUB" to "EPUB", "MOBI" to "MOBI")) }
        val decade = SpinnerField(container, "Época", old.decade)
        val availability = SpinnerField(container, "Disponibilidad", old.availability)
            .apply { fill(listOf("" to "Todos", "local" to "Descargados", "remote" to "No descargados")) }
        val sort = SpinnerField(container, "Ordenar por", old.sort).apply { fill(sortLabels) }
        val favorite = CheckBox(context).apply { text = "Solo favoritos"; isChecked = old.favorite }
        container.addView(favorite)

        // Started before show(): names already in memory are in place in the first frame.
        val loads = listOf(
            scope.launch {
                val names = loaded { options() }
                if (names == null) listOf(category, tag, collection).forEach { it.unavailable() } else {
                    category.fill(names.categories)
                    tag.fill(names.tags)
                    collection.fill(ALL + names.collections)
                }
            },
            scope.launch {
                val found = loaded { years() }
                if (found == null) decade.unavailable() else decade.fill(ALL + LibrarySearch.periods(found))
            })
        return MaterialAlertDialogBuilder(context)
            .setTitle("Filtros y ordenación").setView(ScrollView(context).apply { addView(container) })
            .setNegativeButton(R.string.dialog_cancel, null)
            .setNeutralButton("Restablecer") { _, _ -> onApply(LibrarySearch.Filters()) }
            .setPositiveButton("Aplicar") { _, _ ->
                onApply(LibrarySearch.Filters(category.value, tag.value, collection.value, format.value,
                    availability.value, favorite.isChecked, sort.value, decade.value))
            }
            .setOnDismissListener { loads.forEach { it.cancel() } }
            .show()
    }

    private val ALL = listOf("" to "Todas")

    private suspend fun <T : Any> loaded(read: suspend () -> T): T? = try { read() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.w("LibraryFilters", "Filter options not read", e); null }

    private abstract class Field(protected val title: String) {
        /** The chosen value; the one that was already set while the options are not there. */
        abstract val value: String
        abstract fun unavailable()
    }

    /** A button that opens a searchable list: categories and tags can be thousands. */
    private class SearchableField(parent: ViewGroup, title: String, selected: String) : Field(title) {
        override var value = selected
            private set
        private val button = MaterialButton(parent.context, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { isAllCaps = false }

        init {
            parent.addView(heading(parent.context, title))
            parent.addView(button, LinearLayout.LayoutParams(-1, -2))
            say(parent.context.getString(R.string.library_filter_loading))
            button.isEnabled = false
        }

        fun fill(names: OrganizationSearch<Pair<String, String>>) {
            say(label())
            button.isEnabled = true
            button.setOnClickListener {
                // A value that no book has any more stays on offer while it is the chosen one.
                val gone = value.takeIf { it.isNotEmpty() && names.matching().none { (name, _) -> name == it } }
                SearchableOrganizationChoice.show(button.context, title,
                    ALL + listOfNotNull(gone?.let { it to it }), names, value) { value = it; say(label()) }
            }
        }

        override fun unavailable() = say(value.ifEmpty { button.context.getString(R.string.library_filter_unavailable) })

        private fun label() = value.ifEmpty { ALL.first().second }

        private fun say(text: String) {
            button.text = text
            button.contentDescription = "$title: $text"
        }
    }

    private class SpinnerField(parent: ViewGroup, title: String, private val selected: String) : Field(title) {
        private var choices = emptyList<Pair<String, String>>()
        private val spinner = Spinner(parent.context)
        override val value: String
            get() = if (choices.isEmpty()) selected else choices[spinner.selectedItemPosition.coerceAtLeast(0)].first

        init {
            parent.addView(heading(parent.context, title))
            parent.addView(spinner)
            say(parent.context.getString(R.string.library_filter_loading))
        }

        fun fill(values: List<Pair<String, String>>) {
            val all = if (values.none { it.first == selected }) values + (selected to selected) else values
            labels(all.map { it.second })
            spinner.setSelection(all.indexOfFirst { it.first == selected }.coerceAtLeast(0))
            spinner.isEnabled = true
            choices = all
        }

        override fun unavailable() =
            say(selected.ifEmpty { spinner.context.getString(R.string.library_filter_unavailable) })

        private fun say(text: String) {
            labels(listOf(text))
            spinner.isEnabled = false
        }

        private fun labels(texts: List<String>) {
            spinner.adapter = ArrayAdapter(spinner.context, android.R.layout.simple_spinner_dropdown_item, texts)
        }
    }

    private fun heading(context: Context, title: String): View =
        TextView(context).apply { text = title; setPadding(0, 12, 0, 4) }
}
