package com.javierrb35.bibliotecaia.ui

import android.content.Context
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.widget.doOnTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.R

/** Reusable, virtualized single-choice dialog for long category/tag lists. */
internal object SearchableOrganizationChoice {
    fun show(
        context: Context, title: String, values: List<Pair<String, String>>,
        selected: String, onSelected: (String) -> Unit
    ): Unit = show(context, title, values.filter { it.first.isEmpty() },
        OrganizationSearch(values.filterNot { it.first.isEmpty() }) { it.second }, selected, onSelected)

    /** [index] ready-made: sorting thousands of names here would hold back the dialog. */
    fun show(
        context: Context, title: String, unrestricted: List<Pair<String, String>>,
        index: OrganizationSearch<Pair<String, String>>, selected: String, onSelected: (String) -> Unit
    ) {
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(8))
            isFocusableInTouchMode = true
        }
        val search = EditText(context).apply {
            setSingleLine(true)
            hint = context.getString(R.string.organization_search)
        }
        container.addView(search)
        val frame = FrameLayout(context)
        val list = ListView(context).apply { choiceMode = ListView.CHOICE_MODE_SINGLE }
        val empty = TextView(context).apply {
            text = context.getString(R.string.organization_no_matches)
            setPadding(0, dp(16), 0, 0)
        }
        frame.addView(list)
        frame.addView(empty)
        list.emptyView = empty
        container.addView(frame, LinearLayout.LayoutParams(-1, dp(256)))

        var visible = emptyList<Pair<String, String>>()
        fun render(query: String) {
            visible = (if (query.isBlank()) unrestricted else emptyList()) + index.matching(query)
            list.clearChoices()
            list.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_single_choice,
                visible.map { it.second })
            visible.indexOfFirst { it.first == selected }.takeIf { it >= 0 }?.let {
                list.setItemChecked(it, true)
            }
        }
        render("")
        search.doOnTextChanged { text, _, _, _ -> render(text.toString()) }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title).setView(container)
            .setNegativeButton(R.string.dialog_cancel, null).create()
        list.setOnItemClickListener { _, _, position, _ ->
            onSelected(visible[position].first)
            dialog.dismiss()
        }
        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        container.requestFocus()
    }
}
