package com.javierrb35.bibliotecaia.reader.mobi

import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.reader.ReaderControl
import com.javierrb35.bibliotecaia.reader.clearTopBar
import com.javierrb35.bibliotecaia.reader.ReaderLook
import com.javierrb35.bibliotecaia.reader.ReaderPalette
import com.javierrb35.bibliotecaia.reader.ReaderSettingsPanel
import com.javierrb35.bibliotecaia.reader.ReadingTimeLeft
import com.javierrb35.bibliotecaia.reader.ReturnChip
import com.javierrb35.bibliotecaia.reader.speech.ReaderSpeechBar
import com.javierrb35.bibliotecaia.reader.speech.SpokenPassage
import com.javierrb35.bibliotecaia.ui.EditorialTypeface

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Html
import android.text.SpannableString
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.text.style.BackgroundColorSpan
import android.net.Uri
import android.view.View
import android.view.ViewTreeObserver
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingRepository
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.reader.annotations.AnnotationHitSpan
import com.javierrb35.bibliotecaia.reader.annotations.SavedMarkScrollView
import com.javierrb35.bibliotecaia.reader.annotations.SavedAnnotationSheet
import com.javierrb35.bibliotecaia.reader.speech.ReaderSpeech
import com.javierrb35.bibliotecaia.ai.AiChatActivity
import com.javierrb35.bibliotecaia.ai.AiKeyStore
import com.javierrb35.bibliotecaia.study.DefinitionUi
import com.javierrb35.bibliotecaia.study.SelectionAnchors
import com.javierrb35.bibliotecaia.ui.AnnotationEditor
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Native, network-free text view for the supported MOBI 6 subset. */
class MobiReaderActivity : AppCompatActivity(),
    com.javierrb35.bibliotecaia.analytics.ReadingAnnotationCaptureOwner {
    companion object {
        fun start(context: Context, bookId: String, locatorJson: String? = null) {
            context.startActivity(Intent(context, MobiReaderActivity::class.java)
                .putExtra("book_id", bookId).putExtra("locator", locatorJson))
        }
        private const val CHUNK = 12000
        // The last reading position must survive Activity destruction. The
        // lifecycle-bound UI scope is cancelled when the screen is closed.
        private val positionWrites = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val positionMutex = Mutex()
    }
    private lateinit var bookId: String
    // Lectura bajo demanda: copia temporal pineada y su procedencia.
    private var tempPinnedHash: String? = null
    private var openedFromTemp = false
    private lateinit var root: FrameLayout
    private lateinit var top: LinearLayout
    private lateinit var content: TextView
    private lateinit var scroll: SavedMarkScrollView
    private lateinit var status: TextView
    private lateinit var toolbar: LinearLayout
    private lateinit var noteRow: LinearLayout
    /** Full-screen reading, as in EPUB: the controls float over the text. Visible while opening. */
    private var controlsHidden = false
    private var selectionActive = false
    private var text = ""
    private var offset = 0
    private var endOffset = 0
    private var loaded = false
    private val speech = ReaderSpeech()
    private lateinit var speechButton: ReaderControl
    private lateinit var speechBar: ReaderSpeechBar
    private lateinit var spoken: SpokenPassage
    private lateinit var returnChip: ReturnChip<Int>
    private lateinit var heading: TextView
    private var actionControls = emptyList<ReaderControl>()
    private var look = ReaderLook(0, true, 1, 1, ReaderLook.SYSTEM_BRIGHTNESS, false)
    private var audioReading = false
    private val activityCapture by lazy {
        com.javierrb35.bibliotecaia.analytics.ReaderActivityCapture(this, visibleContent = {
            if (loaded && ::content.isInitialized && fontReflowAnchor == null)
                com.javierrb35.bibliotecaia.analytics.VisibleReadingContent.from(
                    content, "mobi", offset) else null
        }) { activityModality() }
    }

    override fun observeReadingAnnotationEditor(dialog: androidx.appcompat.app.AlertDialog, input: android.widget.EditText) {
        activityCapture.observeAnnotationEditor(dialog, input)
    }

    override fun onResume() {
        super.onResume()
        activityCapture.resume()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        activityCapture.stateChanged()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        activityCapture.interaction()
    }

    private fun activityModality(): String? {
        if (!loaded || !::content.isInitialized || !content.isShown ||
            content.layout == null || fontReflowAnchor != null || selectionActive) return null
        if (audioReading) return "LISTENING"
        return if (!speech.active() || speech.paused()) "VISUAL_ESTIMATED" else null
    }

    private var automaticSpeechAdvance = false
    private val speechListener = object : ReaderSpeech.Listener {
        override fun onSpeaking(active: Boolean) {
            if (::speechButton.isInitialized) {
                speechButton.text = if (active) "Detener" else "Escuchar"
                speechButton.setIconResource(if (active) R.drawable.ic_reader_stop else R.drawable.ic_reader_listen)
                speechBar.speaking(active)
                if (!active) spoken.clear()
            }
            activityCapture.stateChanged()
        }
        override fun onAudioActivity(active: Boolean) {
            audioReading = active
            activityCapture.stateChanged()
        }
        override fun onPaused(paused: Boolean) {
            speechBar.paused(paused)
            activityCapture.stateChanged()
        }
        override fun onSegment(start: Int, end: Int) = spoken.segment(start, end, look.palette)
        override fun onWord(offset: Int) {
            if (fontReflowAnchor == null) spoken.word(offset,
                if (controlsHidden) 0 else top.height, if (controlsHidden) 0 else noteRow.height)
        }
        override fun onError(message: String) {
            Toast.makeText(this@MobiReaderActivity, message, Toast.LENGTH_LONG).show()
        }
        override fun onFinished() {
            if (loaded && endOffset < text.length) {
                automaticSpeechAdvance = true
                try { showChunk(endOffset) } finally { automaticSpeechAdvance = false }
                speech.continueWith(content.text.toString())
            } else speech.stop()
        }
    }
    private var annotations = emptyList<AnnotationEntity>()
    private var selectedAbsoluteOffset = 0
    private var pendingPosition: Job? = null
    private var fontReflowAnchor: Int? = null
    @Volatile private var positionRevision = 0L
    @Volatile private var lastQueuedOffset: Int? = null
    private var touchX = 0f
    private var touchY = 0f
    private val repository by lazy { ReadingRepository(this) }
    private val preferences by lazy { getSharedPreferences("mobi_reader", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bookId = intent.getStringExtra("book_id") ?: run { finish(); return }
        root = FrameLayout(this)
        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
        toolbar = LinearLayout(this)
        // Revisión UX 1.0: same back arrow as the EPUB reader, not a text button.
        toolbar.addView(button("") { finish() }.apply {
            setIconResource(R.drawable.ic_editorial_back)
            iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
            iconSize = dp(24)
            iconPadding = 0
            setPadding(0, 0, 0, 0)
            contentDescription = "Volver a la biblioteca"
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        toolbar.gravity = android.view.Gravity.CENTER_VERTICAL
        toolbar.setPadding(dp(14), dp(8), dp(16), dp(3))
        heading = TextView(this).apply {
            textSize = 19f
            typeface = EditorialTypeface.serif(context)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(13), 0, 0, 0)
        }
        toolbar.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(toolbar)
        // The same row of actions as the EPUB reader; MOBI has no table of contents.
        speechButton = ReaderControl(this, R.drawable.ic_reader_listen, "Escuchar") { toggleSpeech() }
        actionControls = listOf(
            ReaderControl(this, R.drawable.ic_premium_search, "Buscar") { search() },
            ReaderControl(this, R.drawable.ic_reader_text, "Aa") { settings() },
            ReaderControl(this, R.drawable.ic_note, "Notas") { showAnnotations() },
            speechButton)
        top.addView(ReaderControl.row(this, actionControls).apply { setPadding(dp(8), 0, dp(8), dp(6)) })
        status = TextView(this).apply {
            text = "Abriendo MOBI…"
            textSize = 13f
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        content = TextView(this).apply {
            setTextIsSelectable(true)

        }
        // Scriptura's native menu preserves Copy / Share / Select all.
        DefinitionUi.attach(this, content, aiConfigured(), object : DefinitionUi.Delegate {
            override fun openExternal(url: String) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: Exception) {
                    Toast.makeText(this@MobiReaderActivity,
                        "No se pudo abrir la fuente externa.", Toast.LENGTH_LONG).show()
                }
            }
            override fun explainWithGemini(word: String) {
                AiChatActivity.start(this@MobiReaderActivity, bookId, word, locator(selectedAbsoluteOffset))
            }
            override fun captureAnnotation(quote: String, start: Int, end: Int):
                com.javierrb35.bibliotecaia.study.DefinitionAnnotation.Target? {
                val absolute = offset + start
                return if (SelectionAnchors.exactMatch(text, absolute, quote))
                    com.javierrb35.bibliotecaia.study.DefinitionAnnotation.Target(bookId, locator(absolute), quote)
                else null
            }
            override fun showError(message: String) {
                Toast.makeText(this@MobiReaderActivity, message, Toast.LENGTH_LONG).show()
            }
        }, DefinitionUi.SelectionHandler { quote, start, _ ->
            AnnotationEditor.show(this, bookId, locator(offset + start), quote, "NOTE")
        }, DefinitionUi.UnderlineHandler { quote, start, _ ->
            lifecycleScope.launch {
                try {
                    repository.addAnnotation(bookId, locator(offset + start), quote, "", "HIGHLIGHT")
                    Toast.makeText(this@MobiReaderActivity,
                        "Texto subrayado.", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(this@MobiReaderActivity,
                        "No se pudo guardar el subrayado.", Toast.LENGTH_LONG).show()
                }
            }
        }, DefinitionUi.FragmentHandler { quote, start, _ ->
            if (quote.length > 1200) {
                Toast.makeText(this, "Selecciona un máximo de 1.200 caracteres.",
                    Toast.LENGTH_LONG).show()
            } else AiChatActivity.start(this, bookId, quote, locator(offset + start))
        }, object : DefinitionUi.SelectionLifecycle {
            override fun onSelectionChanged(start: Int, end: Int) {
                selectionActive = start >= 0 && end > start
                activityCapture.stateChanged()
                if (selectionActive) selectedAbsoluteOffset = offset + start
            }
            override fun onSelectionFinished() { selectionActive = false; activityCapture.stateChanged() }
        }, object : DefinitionUi.SavedMarkHandler {
            override fun hasSavedMark(start: Int, end: Int) =
                savedMarksWithin(start, end).isNotEmpty()

            override fun onShowSavedMark(start: Int, end: Int) {
                SavedAnnotationSheet.show(this@MobiReaderActivity, repository,
                    savedMarksWithin(start, end))
            }
        })
        scroll = SavedMarkScrollView(this).apply { addView(content) }
        spoken = SpokenPassage(content, scroll)
        scroll.attach(content, marksAt = { textOffset ->
            // Validated absolute range is the same ground truth paintMarks()
            // uses. Do NOT depend on AnnotationHitSpan surviving TextView's
            // selection/transformation lifecycle (regression since v0.1.40).
            val absolute = offset + textOffset
            annotations.filter { saved ->
                val start = validatedMarkOffset(saved)
                saved.deletedAt == null && saved.kind in setOf("NOTE", "HIGHLIGHT") &&
                    start != null && absolute >= start &&
                    absolute < start + saved.quote.length
            }
        }, onMarks = { overlapping ->
            SavedAnnotationSheet.show(this, repository, overlapping)
        }, onUnmarkedTap = {
            // With the controls on screen any tap only puts them away (see the EPUB reader).
            val zone = scroll.tapZone()
            if (!controlsHidden) setControlsHidden(true)
            else if (zone == 0) setControlsHidden(false)
            else turnPage(zone)
        }, onMarkedLongPress = { saved ->
            SavedAnnotationSheet.show(this, repository, saved)
        }, onHorizontalSwipe = { direction ->
            if (!controlsHidden) setControlsHidden(true) else turnPage(direction)
        }, maySwipe = { !selectionActive }, onNavigationGesture = activityCapture::navigationGesture)
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            if (loaded && fontReflowAnchor == null) {
                if (!spoken.following) {
                    if (!controlsHidden) setControlsHidden(true)
                    activityCapture.movement()
                } else clearTopBar(scroll, content, top, controlsHidden)
                updateStatus()
                pendingPosition?.cancel()
                pendingPosition = lifecycleScope.launch {
                    delay(850)
                    savePosition(visibleOffset())
                }
            }
        }
        // The text always fills the screen: showing or hiding the controls never re-lays it out.
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val marks = LinearLayout(this).apply {
            setPadding(dp(12), dp(4), dp(12), dp(8))
            // One tap saves the bookmark, as in EPUB; a long press adds a note to it.
            addView(button("Marcador") { if (loaded) saveBookmark(locator(visibleOffset())) }.apply {
                contentDescription = "Guardar marcador en esta posición. Mantén pulsado para añadirle una nota"
                setOnLongClickListener {
                    if (loaded) AnnotationEditor.show(this@MobiReaderActivity,
                        bookId, locator(visibleOffset()), "", "BOOKMARK")
                    true
                }
            })
            addView(button("Nota") {
                if (loaded) AnnotationEditor.show(this@MobiReaderActivity,
                    bookId, locator(visibleOffset()), "", "NOTE")
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }
        speechBar = ReaderSpeechBar(this, speech)
        noteRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            addView(speechBar, LinearLayout.LayoutParams(-1, -2))
            addView(status)
            addView(marks)
        }
        root.addView(top, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.TOP))
        root.addView(noteRow, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        returnChip = ReturnChip(this, { if (loaded) visibleOffset() else null }) { showAt(it) }
        root.addView(returnChip, FrameLayout.LayoutParams(-2, -2,
            android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16) })
        noteRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!controlsHidden) returnChip.post { returnChip.controlsShown(!controlsHidden, noteRow.height) }
        }
        setContentView(root)
        applySettings()
        lifecycleScope.launch {
            try {
                val book = AppDatabase.get(this@MobiReaderActivity).bookDao().findById(bookId)
                    ?: error("El libro ya no está en la biblioteca.")
                // Lectura bajo demanda: protege la copia temporal mientras el
                // lector viva; el original permanente tiene prioridad.
                TempReadingCache.pin(book.contentHash)
                tempPinnedHash = book.contentHash
                val source = TempReadingCache.resolve(applicationContext, book)
                    ?: error("El original de este MOBI no está disponible en este dispositivo.")
                openedFromTemp = source.parentFile == TempReadingCache.directory(applicationContext.cacheDir)
                val saved = savedInstanceState?.getInt("offset") ?: parseOffset(
                    intent.getStringExtra("locator") ?: repository.position(bookId)?.locator)
                text = withContext(Dispatchers.Default) {
                    // Html's parser creates no browser and cannot execute scripts or fetch images.
                    Html.fromHtml(MobiDocument.readHtml(source), Html.FROM_HTML_MODE_LEGACY)
                        .toString().trim()
                }
                if (text.isBlank()) error("No se encontró texto legible en este MOBI.")
                title = book.title
                heading.text = book.title
                activityCapture.bind(book.contentHash)
                loaded = true
                repository.markOpened(bookId)
                // Opening alone must not publish a synthetic offset while a
                // peer position may still be arriving. A real jump/scroll saves.
                showChunk(saved.coerceIn(0, text.lastIndex), recordPosition = false)
                lastQueuedOffset = visibleOffset()
                // The first few times, say how to bring the controls back (counter shared with EPUB).
                getSharedPreferences("epub_reader", MODE_PRIVATE).let { shared ->
                    val shown = shared.getInt("fullscreen_hint", 0)
                    if (shown < 3) {
                        shared.edit().putInt("fullscreen_hint", shown + 1).apply()
                        Toast.makeText(this@MobiReaderActivity,
                            "Toca el centro de la pantalla para mostrar u ocultar los controles.",
                            Toast.LENGTH_LONG).show()
                    }
                }
                launch {
                    repository.observeAnnotations(bookId).collect { notes ->
                        annotations = notes
                        if (loaded) paintMarks()
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                // Una copia temporal ilegible se descarta para recuperar un
                // original fresco en el próximo intento.
                if (openedFromTemp) tempPinnedHash?.let {
                    TempReadingCache.invalidate(applicationContext, it)
                }
                status.text = com.javierrb35.bibliotecaia.ui.UserMessage.of(error, "No se pudo abrir el MOBI.")
            }
        }
    }

    /** The contextual Ver anotación action uses the same painted ranges as tapping. */
    private fun savedMarksWithin(start: Int, end: Int): List<AnnotationEntity> {
        if (start < 0 || end <= start) return emptyList()
        val absoluteStart = offset + start
        val absoluteEnd = offset + end
        return annotations.filter { saved ->
            val markStart = validatedMarkOffset(saved)
            saved.deletedAt == null && saved.kind in setOf("NOTE", "HIGHLIGHT") &&
                markStart != null && markStart < absoluteEnd &&
                absoluteStart < markStart + saved.quote.length
        }
    }

    /** One screen at a time; the neighbouring block of text only at its end or start. */
    private fun turnPage(direction: Int) {
        if (!loaded || direction == 0) return
        returnChip.turned()
        if (scroll.pageBy(direction)) return
        if (direction < 0 && offset > 0) showChunk((offset - CHUNK).coerceAtLeast(0))
        if (direction > 0 && endOffset < text.length) showChunk(endOffset)
    }

    private fun setControlsHidden(hidden: Boolean) {
        controlsHidden = hidden
        // INVISIBLE, not GONE: no layout is requested, so the reading point cannot move.
        val visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        top.visibility = visibility
        noteRow.visibility = visibility
        returnChip.controlsShown(!hidden, noteRow.height)
        clearTopBar(scroll, content, top, hidden)
    }

    /** Volume keys turn the page when the reader has asked for it, as in EPUB. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val direction = volumeTurn(keyCode) ?: return super.onKeyDown(keyCode, event)
        if (!controlsHidden) setControlsHidden(true) else turnPage(direction)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent?): Boolean =
        volumeTurn(keyCode) != null || super.onKeyUp(keyCode, event)

    private fun volumeTurn(keyCode: Int): Int? = when {
        !look.volumeKeys || !loaded || speech.active() -> null
        keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> 1
        keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP -> -1
        else -> null
    }

    /** What is left of the book, from the first line on screen. */
    private fun updateStatus() {
        if (!loaded || text.isEmpty()) return
        val at = visibleOffset()
        status.text = "${at * 100L / text.length} % · quedan ${ReadingTimeLeft.label(text.length - at)}"
    }

    /** That character at the top of the screen, inside a block with text before it whenever there is any. */
    private fun showAt(at: Int) {
        val target = at.coerceIn(0, text.lastIndex)
        showChunk(target / CHUNK * CHUNK, recordPosition = false)
        val block = offset
        content.post {
            val layout = content.layout ?: return@post
            if (!loaded || offset != block) return@post
            scroll.scrollTo(0, layout.getLineTop(layout.getLineForOffset(
                (target - block).coerceIn(0, content.length()))) + content.totalPaddingTop)
            savePosition(target)
            updateStatus()
        }
    }

    private fun toggleSpeech() {
        if (speech.active()) { speech.stop(); return }
        if (!loaded) {
            Toast.makeText(this, "El texto MOBI todavía se está preparando.", Toast.LENGTH_SHORT).show()
            return
        }
        // From the first line on screen, not from the start of the block. MOBI text carries no language.
        speech.toggle(this, content.text.toString(), visibleOffset() - offset, null, speechListener)
    }

    private fun showChunk(at: Int, recordPosition: Boolean = true) {
        if (!loaded) return
        activityCapture.navigationBoundary()
        fontReflowAnchor = null
        if (speech.active() && !automaticSpeechAdvance) speech.stop()
        // New text always opens on the full screen, its first lines uncovered.
        setControlsHidden(true)
        offset = at.coerceIn(0, text.lastIndex)
        // Never split a UTF-16 surrogate pair between views or saved locators.
        if (offset > 0 && Character.isLowSurrogate(text[offset])) offset--
        endOffset = (offset + CHUNK).coerceAtMost(text.length)
        if (endOffset < text.length && Character.isLowSurrogate(text[endOffset])) endOffset--
        content.text = text.substring(offset, endOffset)
        scroll.scrollTo(0, 0)
        paintMarks()
        updateStatus()
        if (recordPosition) savePosition(offset)
        content.post { activityCapture.stateChanged() }
    }

    private fun aiConfigured() = AiKeyStore.providers().any { AiKeyStore.getKey(this, it) != null }

    /** Restore the underline at the EXACT absolute offset, never at another matching quote. */
    private fun paintMarks() {
        if (!loaded || endOffset <= offset || endOffset > text.length) return
        val rendered = SpannableString(text.substring(offset, endOffset))
        for (mark in annotations) {
            if (mark.quote.isBlank() || mark.locator == null) continue
            val at = validatedMarkOffset(mark) ?: continue
            val range = SelectionAnchors.visibleRange(text, at, mark.quote, offset, endOffset)
                ?: continue
            val start = range.first
            val end = range.last + 1
            if (mark.kind == "HIGHLIGHT") {
                rendered.setSpan(BackgroundColorSpan(look.palette.highlight), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                rendered.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (mark.kind == "NOTE") {
                rendered.setSpan(BackgroundColorSpan(0x66b59b62),
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                rendered.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else continue
            rendered.setSpan(AnnotationHitSpan(mark.id), start, end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val position = scroll.scrollY
        content.setText(rendered, TextView.BufferType.SPANNABLE)
        if (position != 0) scroll.post { scroll.scrollTo(0, position) }
    }

    private fun validatedMarkOffset(mark: AnnotationEntity): Int? {
        if (mark.quote.isBlank() || mark.locator == null) return null
        val at = runCatching {
            val locator = JSONObject(mark.locator)
            if (locator.optString("format") != "MOBI" || locator.optInt("textVersion", 1) != 1)
                return@runCatching null
            locator.optInt("offset", -1)
        }.getOrNull() ?: return null
        return at.takeIf { SelectionAnchors.exactMatch(text, it, mark.quote) }
    }

    private fun visibleOffset(): Int {
        fontReflowAnchor?.let { return it }
        val layout = content.layout ?: return offset
        val line = layout.getLineForVertical((scroll.scrollY - content.paddingTop).coerceAtLeast(0))
        return (offset + layout.getLineStart(line)).coerceAtMost(text.length)
    }
    private fun locator(at: Int) = JSONObject().put("format", "MOBI")
        .put("offset", at).put("textVersion", 1).toString()
    private fun parseOffset(json: String?): Int = runCatching {
        val obj = JSONObject(json ?: "{}")
        if (obj.optString("format") == "MOBI") obj.optInt("offset", 0) else 0
    }.getOrDefault(0)
    private fun savePosition(at: Int, publishExit: Boolean = false) {
        if (!loaded || text.isEmpty()) return
        val id = bookId
        val bounded = at.coerceIn(0, text.length)
        val location = locator(bounded)
        val progress = bounded.toFloat() / text.length
        if (lastQueuedOffset == bounded) {
            if (publishExit) positionWrites.launch {
                positionMutex.withLock { }
            }
            return
        }
        lastQueuedOffset = bounded
        val revision = ++positionRevision
        val repo = ReadingRepository(applicationContext)
        // UNDISPATCHED schedules this write before the Activity can finish;
        // serialized writes prevent an old chunk-start from replacing a later
        // precise scroll position.
        positionWrites.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                positionMutex.withLock {
                    if (revision == positionRevision) {
                        repo.savePosition(id, location, progress)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (revision == positionRevision) lastQueuedOffset = null
                android.util.Log.e("BibliotecaMobiPosition", "Unable to persist reading position", failure)
            }
        }
    }
    override fun onPause() {
        activityCapture.pause()
        speech.stop()
        pendingPosition?.cancel()
        if (loaded) savePosition(visibleOffset(), publishExit = true)
        super.onPause()
    }
    override fun onDestroy() {
        activityCapture.pause()
        speech.shutdown()
        pendingPosition?.cancel()
        super.onDestroy()
        // El lector ya no usa la copia temporal; la limpieza puede retirarla.
        tempPinnedHash?.let(TempReadingCache::unpin)
        tempPinnedHash = null
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("offset", visibleOffset()); super.onSaveInstanceState(outState)
    }
    private fun search() {
        if (!loaded) return
        val query = EditText(this).apply { hint = "Texto del libro"; setSingleLine() }
        com.javierrb35.bibliotecaia.reader.ReaderDialogs.builder(this).setTitle("Buscar en el libro")
            .setView(com.javierrb35.bibliotecaia.reader.ReaderDialogs.field(query))
            .setPositiveButton("Buscar") { _, _ ->
                val term = query.text.toString().trim()
                if (term.isEmpty()) return@setPositiveButton
                val index = text.indexOf(term, (visibleOffset() + 1).coerceAtMost(text.length), true)
                    .takeIf { it >= 0 } ?: text.indexOf(term, 0, true)
                if (index >= 0) { returnChip.jumped(); showChunk(index) }
                else Toast.makeText(this, "No se encontró el texto.", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Cancelar", null).show()
    }
    /** The book's own list of marks, as in the EPUB reader: read, go to, edit or delete each one. */
    private fun showAnnotations() {
        val saved = annotations.filter { it.deletedAt == null }
        if (saved.isEmpty()) {
            Toast.makeText(this, "Aún no tienes notas ni marcadores en este libro.", Toast.LENGTH_LONG).show()
            return
        }
        val dialogs = com.javierrb35.bibliotecaia.reader.ReaderDialogs
        dialogs.builder(this).setTitle("Mis subrayados y anotaciones")
            .setItems(saved.map { dialogs.annotationLabel(it.kind, it.quote, it.body) }.toTypedArray()) { _, index ->
                val note = saved[index]
                val hasTextMark = note.kind in setOf("NOTE", "HIGHLIGHT")
                val choices = when (note.kind) {
                    "HIGHLIGHT" -> arrayOf("Leer anotación", "Ir al texto", "Quitar subrayado")
                    "NOTE" -> arrayOf("Leer anotación", "Ir al texto", "Editar nota", "Eliminar anotación")
                    else -> arrayOf("Ir al texto", "Editar nota", "Eliminar anotación")
                }
                dialogs.builder(this).setTitle(note.quote.ifBlank { "Anotación" }.take(120))
                    .setItems(choices) { _, selected ->
                        if (hasTextMark && selected == 0) {
                            SavedAnnotationSheet.show(this, repository, listOf(note))
                        } else when (if (hasTextMark) selected - 1 else selected) {
                            // A visit: it shows the passage without rewriting the reading position.
                            0 -> if (loaded) {
                                returnChip.jumped()
                                showChunk(parseOffset(note.locator), recordPosition = false)
                            }
                            1 -> if (note.kind == "HIGHLIGHT") removeAnnotation(note, "No se pudo quitar el subrayado.")
                                else AnnotationEditor.edit(this, note)
                            2 -> dialogs.builder(this).setTitle("Eliminar anotación")
                                .setMessage("¿Quieres eliminar esta anotación? El libro original no cambiará.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Eliminar") { _, _ ->
                                    removeAnnotation(note, "No se pudo eliminar la anotación.")
                                }.show()
                        }
                    }.setNegativeButton("Cerrar", null).show()
            }.setNegativeButton("Cerrar", null).show()
    }

    private fun removeAnnotation(note: AnnotationEntity, failure: String) {
        lifecycleScope.launch {
            try { repository.setDeleted(note.id, true) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { Toast.makeText(this@MobiReaderActivity, failure, Toast.LENGTH_LONG).show() }
        }
    }

    private fun settings() {
        val at = visibleOffset()
        ReaderSettingsPanel.show(this, object : ReaderSettingsPanel.Host {
            // Shown as a percentage like the EPUB reader (20 sp is 100 %).
            override fun fontPercent() = kotlin.math.round(preferences.getFloat("size", 20f) * 5f).toInt()
            override fun stepFont(larger: Boolean) {
                val old = preferences.getFloat("size", 20f)
                val next = (old + if (larger) 2 else -2).coerceIn(14f, 36f)
                if (next == old) return
                preferences.edit().putFloat("size", next).apply()
                applyFontSizeAt(at)
            }
            override fun lookChanged(relayout: Boolean) {
                val theme = look.theme
                if (relayout) applyFontSizeAt(at) else applySettings()
                // The wash of the underlined passages belongs to the theme.
                if (look.theme != theme) paintMarks()
            }
        })
    }
    /** Resize the current chunk in place: annotations, speech and absolute text offsets survive. */
    private fun applyFontSizeAt(anchor: Int) {
        if (loaded && fontReflowAnchor == null) {
            activityCapture.navigationBoundary()
            fontReflowAnchor = anchor
            activityCapture.stateChanged()
            pendingPosition?.cancel()
            val chunkStart = offset
            scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (isDestroyed || offset != chunkStart || fontReflowAnchor != anchor) {
                        scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        return true
                    }
                    val layout = content.layout ?: return true
                    if (content.isLayoutRequested || scroll.isLayoutRequested) return true
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    val local = (anchor - chunkStart).coerceIn(0, content.length())
                    scroll.scrollTo(0, layout.getLineTop(layout.getLineForOffset(local)) + content.totalPaddingTop)
                    fontReflowAnchor = null
                    clearTopBar(scroll, content, top, controlsHidden)
                    activityCapture.stateChanged()
                    updateStatus()
                    return true
                }
            })
            scroll.invalidate()
        }
        applySettings()
    }
    private fun saveBookmark(locator: String) {
        lifecycleScope.launch {
            val saved = try {
                repository.addAnnotation(bookId, locator, "", "", "BOOKMARK")
                true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { false }
            android.widget.Toast.makeText(this@MobiReaderActivity,
                if (saved) "Marcador guardado. Está en «Notas»." else "No se pudo guardar el marcador.",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    private fun applySettings() {
        look = ReaderLook.read(this)
        val palette = look.palette
        root.setBackgroundColor(palette.background)
        look.applyTo(content, topDp = 28, bottomDp = 32)
        palette.applyChrome(top)
        palette.applyChrome(noteRow)
        actionControls.forEach { it.paint(palette) }
        speechBar.paint(palette)
        returnChip.paint(palette)
        status.setTextColor(palette.secondary)
        content.textSize = preferences.getFloat("size", 20f)
        look.applyBrightness(window)
        palette.applySystemBars(window)
    }
    private fun button(label: String, action: () -> Unit) =
        com.google.android.material.button.MaterialButton(this).apply {
            text = label
            isAllCaps = false
            minHeight = dp(48)
            minWidth = dp(48)
            minimumWidth = dp(48)
            cornerRadius = resources.getDimensionPixelSize(R.dimen.bia_radius_button)
            backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.bia_surface_high))
            setTextColor(getColor(R.color.bia_text))
            strokeWidth = dp(1)
            strokeColor = android.content.res.ColorStateList.valueOf(getColor(R.color.bia_accent_low))
            setOnClickListener { action() }
        }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
