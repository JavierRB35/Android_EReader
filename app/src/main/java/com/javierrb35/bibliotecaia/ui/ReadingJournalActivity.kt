package com.javierrb35.bibliotecaia.ui

import android.app.DatePickerDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RatingBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookReview
import com.javierrb35.bibliotecaia.data.HistoricalReading
import com.javierrb35.bibliotecaia.data.ReadingJournal
import com.javierrb35.bibliotecaia.data.ReadingRepository
import com.javierrb35.bibliotecaia.data.ReadingStatus
import com.javierrb35.bibliotecaia.sync.DeviceIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * «Mi lectura» de una obra: cuándo la leíste (cada lectura y relectura, con
 * fecha de inicio y de fin) y tu valoración con estrellas y comentario.
 */
class ReadingJournalActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_BOOK_ID = "book_id"
        fun start(context: Context, bookId: String) {
            context.startActivity(Intent(context, ReadingJournalActivity::class.java)
                .putExtra(EXTRA_BOOK_ID, bookId))
        }
        private val DATE: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        fun format(date: LocalDate?): String = date?.format(DATE) ?: "sin fecha"
        /** Texto de una lectura para la lista y para las pruebas. */
        fun describe(record: HistoricalReading): String = when {
            record.started != null && record.date != null ->
                "Del ${format(record.started)} al ${format(record.date)}"
            record.started != null -> "Empezada el ${format(record.started)} · en curso"
            record.date != null -> "Terminada el ${format(record.date)}"
            else -> "Fecha desconocida"
        }
    }

    private val db by lazy { AppDatabase.get(applicationContext) }
    private var journal: ReadingJournal? = null
    private var book: BookEntity? = null
    private var snapshot: ReadingJournal.Snapshot? = null
    private var reviewDirty = false
    private var binding = false

    private lateinit var bookTitle: TextView
    private lateinit var rating: RatingBar
    private lateinit var ratingLabel: TextView
    private lateinit var comment: EditText
    private lateinit var reviewDate: TextView
    private lateinit var saveReviewButton: MaterialButton
    private lateinit var deleteReview: MaterialButton
    private lateinit var readingsList: LinearLayout
    private lateinit var readingsEmpty: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        if (bookId == null) { finish(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bia_background))
            setPadding(dp(20), dp(12), dp(20), dp(16))
        }
        root.addView(headerRow())
        bookTitle = TextView(this).apply {
            textSize = 15f
            maxLines = 2
            setTextColor(getColor(R.color.bia_text_secondary))
            setPadding(dp(4), dp(6), 0, dp(4))
        }
        root.addView(bookTitle)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            id = R.id.readingJournalScroll
            isFillViewport = true
            addView(body)
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        body.addView(section("Valoración"))
        rating = RatingBar(this).apply {
            id = R.id.readingJournalRating
            numStars = 5
            stepSize = 0.5f
            setIsIndicator(false)
            progressTintList = ColorStateList.valueOf(getColor(R.color.bia_accent))
            secondaryProgressTintList = ColorStateList.valueOf(getColor(R.color.bia_accent))
            progressBackgroundTintList = ColorStateList.valueOf(getColor(R.color.bia_outline))
            contentDescription = "Estrellas de tu valoración"
            setOnRatingBarChangeListener { _, value, _ ->
                updateRatingLabel(BookReview.halfStarsOf(value))
                if (!binding) markDirty()
            }
        }
        body.addView(rating, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(4)
        })
        ratingLabel = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER_HORIZONTAL
            setTextColor(getColor(R.color.bia_text_secondary))
        }
        body.addView(ratingLabel, LinearLayout.LayoutParams(-1, -2))
        comment = EditText(this).apply {
            id = R.id.readingJournalComment
            hint = "Tu reseña: qué te pareció, qué destacarías…"
            minLines = 3
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(BookReview.MAX_COMMENT))
            setTextColor(getColor(R.color.bia_text))
            setHintTextColor(getColor(R.color.bia_text_secondary))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) { if (!binding) markDirty() }
            })
        }
        body.addView(comment, wide())
        reviewDate = TextView(this).apply {
            id = R.id.readingJournalReviewDate
            textSize = 12f
            setTextColor(getColor(R.color.bia_text_secondary))
        }
        body.addView(reviewDate, wide())
        val reviewActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        deleteReview = button("Borrar", primary = false) { confirmDeleteReview() }
        saveReviewButton = button("Guardar valoración", primary = true) { saveReview() }.apply {
            id = R.id.readingJournalSaveReview
        }
        reviewActions.addView(deleteReview, LinearLayout.LayoutParams(0, -2, 1f))
        reviewActions.addView(saveReviewButton, LinearLayout.LayoutParams(0, -2, 2f).apply { marginStart = dp(10) })
        body.addView(reviewActions, wide())

        val readingsHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        readingsHeader.addView(section("Lecturas"), LinearLayout.LayoutParams(0, -2, 1f))
        readingsHeader.addView(MaterialButton(this).apply {
            backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            elevation = 0f
            id = R.id.readingJournalAddReading
            text = "+ Añadir lectura"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            setTextColor(getColor(R.color.bia_accent))
            setOnClickListener { editReading(null) }
        })
        body.addView(readingsHeader, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        body.addView(TextView(this).apply {
            text = "Cada vez que leas o releas el libro, añade una lectura con sus fechas."
            textSize = 12f
            setTextColor(getColor(R.color.bia_text_secondary))
        })
        readingsEmpty = TextView(this).apply {
            text = "Aún no has registrado ninguna lectura."
            textSize = 14f
            setTextColor(getColor(R.color.bia_text_secondary))
            setPadding(0, dp(12), 0, dp(12))
        }
        body.addView(readingsEmpty)
        readingsList = LinearLayout(this).apply {
            id = R.id.readingJournalReadings
            orientation = LinearLayout.VERTICAL
        }
        body.addView(readingsList, wide())

        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        if (savedInstanceState != null) {
            pendingRating = savedInstanceState.getInt("rating", -1)
            pendingComment = savedInstanceState.getString("comment")
        }
        load(bookId)
    }

    private var pendingRating = -1
    private var pendingComment: String? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (reviewDirty) {
            outState.putInt("rating", BookReview.halfStarsOf(rating.rating))
            outState.putString("comment", comment.text.toString())
        }
    }

    private fun load(bookId: String) {
        lifecycleScope.launch {
            try {
                val (loaded, j) = withContext(Dispatchers.IO) {
                    db.bookDao().findById(bookId) to
                        ReadingJournal(db, DeviceIdentity.id(applicationContext))
                }
                if (loaded == null) {
                    Toast.makeText(this@ReadingJournalActivity, R.string.book_not_found, Toast.LENGTH_SHORT).show()
                    finish(); return@launch
                }
                book = loaded
                journal = j
                bookTitle.text = loaded.title
                refresh(keepDraft = pendingRating >= 0 || pendingComment != null)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Toast.makeText(this@ReadingJournalActivity, "No se pudo abrir tu registro de lectura.", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private suspend fun refresh(keepDraft: Boolean = false) {
        val b = book ?: return
        val j = journal ?: return
        val next = withContext(Dispatchers.IO) { j.load(b.contentHash) }
        snapshot = next
        binding = true
        val review = next.review
        if (keepDraft) {
            rating.rating = (if (pendingRating >= 0) pendingRating else review?.halfStars ?: 0) / 2f
            comment.setText(pendingComment ?: review?.comment.orEmpty())
            pendingRating = -1; pendingComment = null
            reviewDirty = true
        } else if (!reviewDirty) {
            rating.rating = (review?.halfStars ?: 0) / 2f
            comment.setText(review?.comment.orEmpty())
        }
        binding = false
        updateRatingLabel(BookReview.halfStarsOf(rating.rating))
        reviewDate.text = review?.let { "Valoración guardada el ${format(it.date)}" } ?: "Aún no has valorado este libro."
        deleteReview.isEnabled = review != null
        saveReviewButton.isEnabled = reviewDirty
        renderReadings(next.readings)
    }

    private fun updateRatingLabel(halfStars: Int) {
        ratingLabel.text = if (halfStars == 0) "Toca las estrellas para valorar"
        else ReadingJournalSummaryText.stars(halfStars) + " de 5"
    }

    private fun markDirty() {
        reviewDirty = true
        if (::saveReviewButton.isInitialized) saveReviewButton.isEnabled = true
    }

    private fun renderReadings(entries: List<ReadingJournal.Entry>) {
        readingsList.removeAllViews()
        readingsEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        // Numeradas en orden cronológico: la primera lectura es la 1.ª.
        val total = entries.size
        entries.forEachIndexed { index, entry ->
            val number = total - index
            val r = entry.record
            readingsList.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_book_detail_row)
                setPadding(dp(14), dp(10), dp(12), dp(10))
                minimumHeight = dp(48)
                isClickable = true
                isFocusable = true
                addView(TextView(context).apply {
                    text = (if (number == 1) "Primera lectura" else "$number.ª lectura") +
                        if (r.inProgress) " · en curso" else ""
                    textSize = 13f
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setTextColor(getColor(if (r.inProgress) R.color.bia_accent else R.color.bia_text))
                })
                addView(TextView(context).apply {
                    text = describe(r)
                    textSize = 13f
                    setTextColor(getColor(R.color.bia_text))
                })
                if (r.note.isNotBlank()) addView(TextView(context).apply {
                    text = r.note
                    textSize = 12f
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(getColor(R.color.bia_text_secondary))
                })
                contentDescription = "Lectura $number: ${describe(r)}. Toca para editar."
                setOnClickListener { editReading(entry) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
    }

    private fun editReading(entry: ReadingJournal.Entry?) {
        val b = book ?: return
        var started = entry?.record?.started
        var finished = if (entry == null) LocalDate.now() else entry.record.date
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val startButton = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        val endButton = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        fun renderDates() {
            startButton.text = "Empecé: ${format(started)}"
            endButton.text = if (finished == null) "Terminé: aún leyendo" else "Terminé: ${format(finished)}"
        }
        startButton.apply {
            id = R.id.readingJournalStartDate
            isAllCaps = false
            setOnClickListener {
                pickDate("¿Cuándo empezaste?", started ?: finished ?: LocalDate.now(), "Sin fecha") {
                    started = it; renderDates()
                }
            }
        }
        endButton.apply {
            id = R.id.readingJournalEndDate
            isAllCaps = false
            setOnClickListener {
                pickDate("¿Cuándo terminaste?", finished ?: LocalDate.now(), "Aún leyendo") {
                    finished = it; renderDates()
                }
            }
        }
        renderDates()
        layout.addView(startButton, LinearLayout.LayoutParams(-1, -2))
        layout.addView(endButton, LinearLayout.LayoutParams(-1, -2))
        val note = EditText(this).apply {
            id = R.id.readingJournalNote
            hint = "Nota (opcional): dónde, en qué edición, con quién…"
            setText(entry?.record?.note.orEmpty())
            filters = arrayOf(InputFilter.LengthFilter(4000))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        layout.addView(note, LinearLayout.LayoutParams(-1, -2))
        val builder = AlertDialog.Builder(this)
            .setTitle(if (entry == null) "Nueva lectura" else "Editar lectura")
            .setView(layout)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton("Guardar", null)
        if (entry != null) builder.setNeutralButton("Eliminar") { _, _ -> confirmDeleteReading(entry) }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val today = LocalDate.now()
                val from = started
                val until = finished
                val error = when {
                    from == null && until == null && note.text.isBlank() ->
                        "Indica al menos una fecha o una nota."
                    (from?.isAfter(today) == true) || (until?.isAfter(today) == true) ->
                        "Las fechas no pueden ser futuras."
                    from != null && until != null && from.isAfter(until) ->
                        "La fecha de fin es anterior a la de inicio."
                    else -> null
                }
                if (error != null) {
                    Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val record = entry?.record?.copy(started = from, date = until, note = note.text.toString().trim())
                    ?: ReadingJournal.newReading(b.contentHash, from, until, note.text.toString())
                dialog.dismiss()
                saveReading(record, entry)
            }
        }
        dialog.show()
    }

    private fun pickDate(title: String, initial: LocalDate, clearLabel: String, done: (LocalDate?) -> Unit) {
        val picker = DatePickerDialog(this, { _, y, m, d -> done(LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth)
        picker.setTitle(title)
        picker.datePicker.maxDate = System.currentTimeMillis()
        picker.setButton(DialogInterface.BUTTON_NEUTRAL, clearLabel) { _, _ -> done(null) }
        picker.show()
    }

    private fun saveReading(record: HistoricalReading, entry: ReadingJournal.Entry?) {
        val b = book ?: return
        val j = journal ?: return
        val others = snapshot?.readings.orEmpty().map { it.record }
        lifecycleScope.launch {
            try {
                val status = withContext(Dispatchers.IO) {
                    j.saveReading(record, entry?.edit)
                    val current = db.bookDao().findById(b.id)?.readingStatus ?: b.readingStatus
                    ReadingJournal.suggestedStatus(current, others, record)?.also {
                        ReadingRepository(db).setReadingStatus(b.id, it)
                    }
                }
                if (status != null) Toast.makeText(this@ReadingJournalActivity,
                    "Estado del libro: " + statusName(status), Toast.LENGTH_SHORT).show()
                refresh()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Toast.makeText(this@ReadingJournalActivity, "No se pudo guardar la lectura.", Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }

    private fun confirmDeleteReading(entry: ReadingJournal.Entry) {
        AlertDialog.Builder(this)
            .setTitle("Eliminar lectura")
            .setMessage(describe(entry.record) + "\n\nNo cambia el estado del libro ni el tiempo de lectura medido.")
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton("Eliminar") { _, _ ->
                val j = journal ?: return@setPositiveButton
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { j.deleteReading(entry) }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        Toast.makeText(this@ReadingJournalActivity, "No se pudo eliminar la lectura.", Toast.LENGTH_LONG).show()
                    }
                    refresh()
                }
            }.show()
    }

    private fun saveReview(then: (() -> Unit)? = null) {
        val b = book ?: return
        val j = journal ?: return
        val halfStars = BookReview.halfStarsOf(rating.rating)
        val text = comment.text.toString().trim()
        if (halfStars == 0 && text.isEmpty()) {
            Toast.makeText(this, "Elige las estrellas o escribe un comentario.", Toast.LENGTH_LONG).show()
            return
        }
        val review = BookReview(b.contentHash, halfStars, text, LocalDate.now())
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { j.saveReview(review, snapshot?.reviewEdit) }
                reviewDirty = false
                Toast.makeText(this@ReadingJournalActivity, "Valoración guardada.", Toast.LENGTH_SHORT).show()
                refresh()
                then?.invoke()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Toast.makeText(this@ReadingJournalActivity, "No se pudo guardar la valoración.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmDeleteReview() {
        val j = journal ?: return
        val current = snapshot?.review ?: return
        AlertDialog.Builder(this)
            .setTitle("Borrar valoración")
            .setMessage("Se quitarán las estrellas y el comentario de este libro.")
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton("Borrar") { _, _ ->
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            j.saveReview(current.copy(deleted = true, date = LocalDate.now()), snapshot?.reviewEdit)
                        }
                        reviewDirty = false
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        Toast.makeText(this@ReadingJournalActivity, "No se pudo borrar la valoración.", Toast.LENGTH_LONG).show()
                    }
                    refresh()
                }
            }.show()
    }

    private fun leave() {
        if (!reviewDirty) { finish(); return }
        AlertDialog.Builder(this)
            .setTitle("¿Guardar tu valoración?")
            .setMessage("Has cambiado las estrellas o el comentario.")
            .setNegativeButton("Descartar") { _, _ -> reviewDirty = false; finish() }
            .setPositiveButton("Guardar") { _, _ -> saveReview { finish() } }
            .show()
    }

    private fun statusName(status: ReadingStatus): String = when (status) {
        ReadingStatus.FINISHED -> "Leído"
        ReadingStatus.READING -> "Leyendo"
        else -> status.name
    }

    private fun headerRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = "‹"
            textSize = 30f
            gravity = Gravity.CENTER
            contentDescription = "Volver"
            setTextColor(getColor(R.color.bia_accent))
            setBackgroundResource(R.drawable.bg_premium_note)
            isClickable = true
            isFocusable = true
            setOnClickListener { leave() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        row.addView(TextView(this).apply {
            text = "Mi lectura"
            textSize = 20f
            setTypeface(EditorialTypeface.serif(context), Typeface.BOLD)
            setTextColor(getColor(R.color.bia_text))
            setPadding(dp(12), 0, 0, 0)
        })
        return row
    }

    private fun section(label: String) = TextView(this).apply {
        text = label.uppercase()
        textSize = 12f
        letterSpacing = 0.07f
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(getColor(R.color.bia_text))
        setPadding(0, dp(14), 0, dp(4))
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = MaterialButton(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        minHeight = dp(52)
        cornerRadius = dp(15)
        backgroundTintList = ColorStateList.valueOf(
            getColor(if (primary) R.color.bia_accent else R.color.bia_surface_high))
        setTextColor(getColor(if (primary) R.color.bia_background else R.color.bia_text))
        setOnClickListener { onClick() }
    }

    private fun wide() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
