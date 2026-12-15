package com.javierrb35.bibliotecaia.ui

import android.content.Context
import android.content.Intent

/**
 * Library actions that live in Ajustes but run on the library screen, where their
 * progress and results are shown (UX: pantalla principal limpia, 14/12/2026).
 */
object LibraryShortcuts {
    const val EXTRA_ACTION = "bibliotecaia.library_action"
    const val MISSING_ORIGINALS = "missing_originals"
    const val CATALOG_ALL = "catalog_all"

    fun open(context: Context, action: String) {
        context.startActivity(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_ACTION, action))
    }
}
