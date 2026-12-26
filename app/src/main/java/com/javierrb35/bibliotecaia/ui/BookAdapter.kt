package com.javierrb35.bibliotecaia.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.LibraryRatings
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Real covers loaded off-thread; view recycling cancels pending updates. */
class BookAdapter(
    private val onLongClick: ((BookEntity) -> Unit)? = null,
    // UX mejora 2: visible download button on every book without a device copy.
    private val onDownload: ((BookEntity) -> Unit)? = null,
    private val onClick: (BookEntity) -> Unit
) : RecyclerView.Adapter<BookAdapter.Holder>() {
    private val items = mutableListOf<BookEntity>()
    private var editions: Map<String, List<BookEntity>> = emptyMap()
    private var selectedIds: Set<String> = emptySet()
    // «Mi lectura»: SHA-256 del original → medias estrellas; solo obras valoradas.
    private var ratings: Map<String, Int> = emptyMap()

    /** Refresca solo la línea de datos de las fichas cuya valoración cambia. */
    fun showRatings(next: Map<String, Int>) {
        if (next == ratings) return
        val old = ratings
        ratings = next.toMap()
        items.forEachIndexed { index, book ->
            if (variants(book).any { old[it.contentHash] != next[it.contentHash] })
                notifyItemChanged(index, RATING_PAYLOAD)
        }
    }

    private fun halfStars(book: BookEntity): Int =
        ratings[book.contentHash] ?: variants(book).firstNotNullOfOrNull { ratings[it.contentHash] } ?: 0
    fun showSelection(ids: Set<String>) {
        val changed = (selectedIds - ids) + (ids - selectedIds)
        selectedIds = ids.toSet()
        items.forEachIndexed { index, book ->
            if (book.id in changed) notifyItemChanged(index, SELECTION_PAYLOAD)
        }
    }

    private fun bindSelection(holder: Holder, book: BookEntity) {
        val card = holder.itemView as com.google.android.material.card.MaterialCardView
        val context = card.context
        val selected = book.id in selectedIds
        card.isSelected = selected
        val surface = context.getColor(R.color.bia_surface)
        val accent = context.getColor(R.color.bia_accent)
        card.setCardBackgroundColor(if (selected)
            androidx.core.graphics.ColorUtils.blendARGB(surface, accent, .30f) else surface)
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == SELECTION_PAYLOAD || it == COVER_PAYLOAD || it == RATING_PAYLOAD }) {
            val book = items[position]
            if (RATING_PAYLOAD in payloads) bindMeta(holder, book, variants(book))
            if (SELECTION_PAYLOAD in payloads) bindSelection(holder, book)
            if (COVER_PAYLOAD in payloads && holder.fallback.visibility == View.VISIBLE) {
                if (holder.job?.isActive == true) holder.coverRefreshPending = true
                else loadCover(holder, book, variants(book))
            }
        } else super.onBindViewHolder(holder, position, payloads)
    }

    private companion object {
        const val SELECTION_PAYLOAD = "book_selection"
        const val COVER_PAYLOAD = "book_cover"
        const val RATING_PAYLOAD = "book_rating"
    }

    // A cover becoming available must not invalidate every row or restart
    // an active touch gesture. Payloads reuse the existing visible holders.
    fun refreshCovers() {
        if (items.isNotEmpty()) notifyItemRangeChanged(0, items.size, COVER_PAYLOAD)
    }

    private fun bindDownload(holder: Holder, book: BookEntity, variants: List<BookEntity>) {
        val button = holder.download ?: return
        val downloadable = onDownload != null &&
            book.format != com.javierrb35.bibliotecaia.data.BookFormat.PDF &&
            variants.none { com.javierrb35.bibliotecaia.backup.CentralCatalogue.local(it) }
        button.visibility = if (downloadable) View.VISIBLE else View.GONE
        button.contentDescription = button.context.getString(R.string.library_download_book, book.title)
        button.setOnClickListener(if (downloadable) View.OnClickListener { onDownload?.invoke(book) } else null)
    }

    private fun variants(book: BookEntity) = editions[book.id].orEmpty().ifEmpty { listOf(book) }

    internal var mode: LibraryViewMode = LibraryViewMode.GRID
        set(value) { if (field != value) { field = value; notifyDataSetChanged() } }
    var grid: Boolean
        get() = mode == LibraryViewMode.GRID
        set(value) { mode = if (value) LibraryViewMode.GRID else LibraryViewMode.CARDS }

    fun submit(books: List<BookEntity>, alternatives: Map<String, List<BookEntity>> = emptyMap()) {
        if (items == books && editions == alternatives) return
        val old = items.toList()
        val oldEditions = editions
        // Next window of a large library: the same rows plus new ones at the end.
        // A full diff of thousands of rows on the main thread stuttered on every append.
        if (old.isNotEmpty() && books.size > old.size &&
            old.indices.all { old[it] === books[it] && oldEditions[old[it].id] == alternatives[old[it].id] }) {
            editions = alternatives.toMap()
            items.addAll(books.subList(old.size, books.size))
            notifyItemRangeInserted(old.size, books.size - old.size)
            return
        }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = books.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                old[oldItemPosition].id == books[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val previous = old[oldItemPosition]
                val next = books[newItemPosition]
                return previous == next && oldEditions[previous.id] == alternatives[next.id]
            }
        })
        editions = alternatives.toMap()
        items.clear()
        items.addAll(books)
        diff.dispatchUpdatesTo(this)
    }

    class Holder(view: View, val scope: CoroutineScope?) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.txtBookTitle)
        val authors: TextView = view.findViewById(R.id.txtBookAuthors)
        val format: TextView = view.findViewById(R.id.txtBookFormat)
        val progressText: TextView = view.findViewById(R.id.txtBookProgress)
        val progress: LinearProgressIndicator = view.findViewById(R.id.bookProgress)
        val coverTitle: TextView = view.findViewById(R.id.txtCoverTitle)
        val coverAuthor: TextView? = view.findViewById(R.id.txtCoverAuthor)
        val fallback: View = view.findViewById(R.id.coverFallback)
        val cover: ImageView = view.findViewById(R.id.imgBookCover)
        val download: View? = view.findViewById(R.id.btnBookDownload)
        var job: Job? = null
        var boundId: String? = null
        var coverRefreshPending = false
        var spokenMeta: CharSequence = ""
    }

    override fun getItemViewType(position: Int) = mode.ordinal
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(when (LibraryViewMode.entries[viewType]) {
            LibraryViewMode.GRID -> R.layout.item_book
            LibraryViewMode.CARDS -> R.layout.item_book_list
            LibraryViewMode.COMPACT -> R.layout.item_book_compact
        }, parent, false),
        parent.findViewTreeLifecycleOwner()?.lifecycleScope
    )
    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val book = items[position]
        val context = holder.itemView.context
        holder.job?.cancel()
        holder.coverRefreshPending = false
        holder.boundId = book.id
        holder.title.text = book.title
        holder.authors.text = book.authors ?: ""
        val variants = variants(book)
        // The compact row has a tiny cover: its initial reads, a title would not.
        holder.coverTitle.text = if (mode == LibraryViewMode.COMPACT)
            book.title.trim().take(1).uppercase() else book.title
        holder.coverAuthor?.text = book.authors.orEmpty()
        holder.fallback.background = CoverArt.binding(context, book, framed = mode != LibraryViewMode.COMPACT)
        holder.cover.setImageDrawable(null)
        holder.fallback.visibility = View.VISIBLE
        bindMeta(holder, book, variants)
        bindSelection(holder, book)
        bindDownload(holder, book, variants)
        holder.itemView.setOnClickListener { onClick(book) }
        holder.itemView.setOnLongClickListener(if (onLongClick == null) null else View.OnLongClickListener {
            onLongClick.invoke(book)
            true
        })
        loadCover(holder, book, variants)
    }

    /** Año, valoración, descarga y serie; progreso y descripción accesible. */
    private fun bindMeta(holder: Holder, book: BookEntity, variants: List<BookEntity>) {
        val context = holder.itemView.context
        // Prefer a sourced original publication year, never a file/creation date.
        val year = book.originalPublicationYear
            ?: variants.firstNotNullOfOrNull { it.originalPublicationYear }
            ?: book.publicationYear
            ?: variants.firstNotNullOfOrNull { it.publicationYear }
        // Revisión UX 1.0: an unknown year says nothing, so it takes no room on the card.
        val yearLabel = year?.toString().orEmpty()
        val seriesLabel = book.series?.takeIf { it.isNotBlank() }?.let { name ->
            " · " + name.take(60) + (book.seriesIndex?.let { n ->
                " nº " + (if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()) } ?: "")
        }.orEmpty()
        // Series last: a long name is ellipsized without hiding «No descargado».
        val halfStars = halfStars(book)
        val head = if (book.favorite) "$yearLabel  ★".trim() else yearLabel
        val tail = (if (variants.none { com.javierrb35.bibliotecaia.backup.CentralCatalogue.local(it) })
            " · " + context.getString(R.string.central_not_downloaded) else "") + seriesLabel
        // «Mi lectura»: the stars right after the year, only when the book is rated.
        holder.format.text = (head + (if (halfStars > 0) " · " + LibraryRatings.glyphs(halfStars) else "") + tail).removePrefix(" · ")
        holder.spokenMeta = (head + (if (halfStars > 0) ", " + LibraryRatings.spoken(halfStars) else "") + tail)
            .removePrefix(", ").removePrefix(" · ")
        val percent = (book.progress.coerceIn(0f, 1f) * 100).roundToInt()
        holder.progress.setProgressCompat(percent, false)
        holder.progress.visibility = if (percent > 0) View.VISIBLE else View.GONE
        // A book already opened (also one read without downloading it) is no longer «Sin empezar».
        holder.progressText.text = when {
            percent > 0 -> context.getString(R.string.bia_progress, percent)
            book.readingStatus == com.javierrb35.bibliotecaia.data.ReadingStatus.FINISHED ->
                context.getString(R.string.status_finished)
            book.lastOpenedAt != null || book.readingStatus == com.javierrb35.bibliotecaia.data.ReadingStatus.READING ->
                context.getString(R.string.bia_started)
            else -> context.getString(R.string.bia_not_started)
        }
        holder.itemView.contentDescription = if (holder.fallback.visibility == View.VISIBLE)
            context.getString(R.string.bia_missing_cover_description, book.title) +
                ", ${book.authors.orEmpty()}, ${holder.spokenMeta}, ${holder.progressText.text}"
        else "${book.title}, ${book.authors.orEmpty()}, ${holder.spokenMeta}, ${holder.progressText.text}"
    }

    private fun loadCover(holder: Holder, book: BookEntity, variants: List<BookEntity>) {
        val context = holder.itemView.context
        holder.job = holder.scope?.launch {
            var bitmap = BookCoverLoader.load(context, book)
            for (alternative in variants.drop(1)) {
                if (bitmap != null) break
                bitmap = BookCoverLoader.load(context, alternative)
            }
            if (holder.boundId == book.id) {
                val retry = holder.coverRefreshPending
                holder.coverRefreshPending = false
                if (bitmap != null) {
                    holder.cover.setImageBitmap(bitmap)
                    holder.fallback.visibility = View.GONE
                    holder.itemView.contentDescription = "${book.title}, ${book.authors.orEmpty()}, ${holder.spokenMeta}, ${holder.progressText.text}"
                } else if (retry) loadCover(holder, book, variants)
            }
        }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.job?.cancel()
        holder.boundId = null
        holder.coverRefreshPending = false
        holder.cover.setImageDrawable(null)
        super.onViewRecycled(holder)
    }
}
