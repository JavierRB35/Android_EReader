package com.javierrb35.bibliotecaia.ui

import android.content.SharedPreferences

/** Remembers the library order the owner chose («Ordenar por») between app launches. */
object LibrarySortPreference {
    const val KEY = "library_sort"
    private const val DEFAULT = "relevance"

    /** Unknown or missing values fall back to the default order. */
    fun valid(value: String?): String =
        if (value != null && value in LibrarySearch.SORT_LABELS) value else DEFAULT

    fun load(prefs: SharedPreferences): String = valid(prefs.getString(KEY, null))

    fun save(prefs: SharedPreferences, sort: String) {
        val value = valid(sort)
        if (prefs.getString(KEY, null) != value) prefs.edit().putString(KEY, value).apply()
    }
}
