package com.javierrb35.bibliotecaia.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.sync.PcCatalogue
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Libros añadidos por semana»: what the updater service (and any other device
 * that adds books) has added to the library, grouped by week. Read-only; a book
 * opens its usual detail screen.
 */
class LibraryArrivalsActivity : AppCompatActivity() {
    private sealed class Row {
        data class Header(val text: String) : Row()
        data class Book(val item: LibraryArrivals.Item, val detail: String) : Row()
    }

    private val db by lazy { AppDatabase.get(applicationContext) }
    private var weeks: List<LibraryArrivals.Week> = emptyList()
    private var rows: List<Row> = emptyList()
    private lateinit var summary: TextView
    private lateinit var copy: MaterialButton
    private val adapter = Adapter()

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(this, id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bia_background))
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        layout.addView(TextView(this).apply {
            text = TITLE
            textSize = 24f
            typeface = EditorialTypeface.serif(context)
            setTextColor(color(R.color.bia_text))
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            setPadding(0, dp(14), 0, dp(4))
        })
        summary = TextView(this).apply {
            textSize = 14f
            setTextColor(color(R.color.bia_text_secondary))
            setPadding(0, 0, 0, dp(8))
        }
        layout.addView(summary)
        copy = MaterialButton(this).apply {
            text = "Copiar registro"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            cornerRadius = dp(12)
            backgroundTintList = ColorStateList.valueOf(color(R.color.bia_surface_high))
            setTextColor(color(R.color.bia_text))
            strokeWidth = dp(1)
            strokeColor = ColorStateList.valueOf(color(R.color.bia_outline))
            visibility = View.GONE
            setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(TITLE, LibraryArrivals.text(weeks)))
                Toast.makeText(this@LibraryArrivalsActivity, "Registro copiado.", Toast.LENGTH_SHORT).show()
            }
        }
        layout.addView(copy, LinearLayout.LayoutParams(-1, -2))
        layout.addView(RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@LibraryArrivalsActivity)
            adapter = this@LibraryArrivalsActivity.adapter
            clipToPadding = false
            setPadding(0, 0, 0, dp(28))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Reloaded whenever the catalogue is read again while this screen is open.
                PcCatalogue.changes.collectLatest { load() }
            }
        }
    }

    private suspend fun load() {
        val app = applicationContext
        val items = withContext(Dispatchers.IO) {
            val arrivals = PcCatalogue.arrivals(app).associateBy { it.hash }
            arrivals.keys.chunked(500).flatMap { db.backupDao().booksByHashes(it) }.mapNotNull { book ->
                arrivals[book.contentHash]?.let { arrival ->
                    LibraryArrivals.Item(book.id, book.title, book.authors,
                        if (arrival.at > 0) arrival.at else book.addedAt, arrival.device)
                }
            }
        }
        weeks = LibraryArrivals.weeks(items, ZoneId.systemDefault())
        val several = LibraryArrivals.origins(items).size > 1
        rows = weeks.flatMap { week ->
            listOf<Row>(Row.Header(LibraryArrivals.label(week.start) + " · " + LibraryArrivals.count(week.items.size))) +
                week.items.map { Row.Book(it, LibraryArrivals.detail(it, several)) }
        }
        summary.text = LibraryArrivals.summary(items)
        copy.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val params = RecyclerView.LayoutParams(-1, -2)
            if (viewType == 0) return Holder(TextView(parent.context).apply {
                layoutParams = params
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(color(R.color.bia_accent))
                setPadding(0, dp(21), 0, dp(6))
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            })
            return Holder(LinearLayout(parent.context).apply {
                layoutParams = params
                orientation = LinearLayout.VERTICAL
                minimumHeight = dp(48)
                setPadding(0, dp(8), 0, dp(8))
                isClickable = true
                isFocusable = true
                val ripple = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                setBackgroundResource(ripple.resourceId)
                addView(TextView(context).apply {
                    textSize = 16f
                    setTextColor(color(R.color.bia_text))
                })
                addView(TextView(context).apply {
                    textSize = 13f
                    setTextColor(color(R.color.bia_text_secondary))
                })
            })
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = row.text
                is Row.Book -> {
                    val group = holder.itemView as LinearLayout
                    (group.getChildAt(0) as TextView).text = row.item.title
                    (group.getChildAt(1) as TextView).apply {
                        text = row.detail
                        visibility = if (row.detail.isEmpty()) View.GONE else View.VISIBLE
                    }
                    group.setOnClickListener { BookDetailActivity.start(this@LibraryArrivalsActivity, row.item.bookId) }
                }
            }
        }
    }

    companion object {
        const val TITLE = "Libros añadidos por semana"
    }
}
