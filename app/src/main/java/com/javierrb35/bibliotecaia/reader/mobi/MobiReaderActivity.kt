package com.javierrb35.bibliotecaia.reader.mobi

import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.reader.ChapterSeparator
import com.javierrb35.bibliotecaia.reader.ColumnSection
import com.javierrb35.bibliotecaia.reader.ReaderControl
import com.javierrb35.bibliotecaia.reader.clearTopBar
import com.javierrb35.bibliotecaia.reader.ReaderLook
import com.javierrb35.bibliotecaia.reader.ReaderPalette
import com.javierrb35.bibliotecaia.reader.ReaderSettingsPanel
import com.javierrb35.bibliotecaia.reader.ReadingColumn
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
        /** Characters that fill any screen, so that a jump can leave its line at the top. */
        private const val SCREENFUL = 6000
        private const val MAX_BLOCKS_TO_FILL = 40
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
    /** The text of [section], the block at the top of the screen. */
    private lateinit var content: TextView
    private lateinit var section: BlockSection
    private lateinit var column: ReadingColumn<BlockSection>
    /** The block being read aloud, which may no longer be the one on screen. */
    private var speakingSection: BlockSection? = null
    private lateinit var scroll: SavedMarkScrollView
    private lateinit var status: TextView
    private lateinit var toolbar: LinearLayout
    private lateinit var noteRow: LinearLayout
    /** Full-screen reading, as in EPUB: the controls float over the text. Visible while opening. */
    private var controlsHidden = false
    private var selectionActive = false
    private var selecting: BlockSection? = null
    private var text = ""
    private var chapters = emptyList<MobiBlocks.Chapter>()
    private var blocks = emptyList<MobiBlocks.Block>()
    /** A block of the text inside the column, by its place in [blocks]. */
    private inner class BlockSection(view: TextView) :
        ColumnSection(ChapterSeparator(this@MobiReaderActivity), view) {
        var index = 0
        val block get() = blocks[index]
        val start get() = blocks.getOrNull(index)?.start ?: 0
        var selectionStart = 0
    }
    private val offset get() = section.start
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
            val next = (speakingSection ?: section).index + 1
            if (!loaded || next >= blocks.size) { speech.stop(); return }
            // The voice runs into the next block like the page does; it is usually there already.
            if (column.sections.none { it.index == next }) {
                automaticSpeechAdvance = true
                try { showChunk(blocks[next].start) } finally { automaticSpeechAdvance = false }
            }
            val section = column.sections.first { it.index == next }
            speakingSection = section
            spoken.follow(section.text)
            speech.continueWith(section.text.text.toString())
        }
    }
    private var annotations = emptyList<AnnotationEntity>()
    private var pendingPosition: Job? = null
    private var fontReflowAnchor: Int? = null
    /** Where the text was left by a jump, until it is scrolled: opening a book does not move its position. */
    private var restingAt: Int? = null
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
        content = TextView(this)
        section = BlockSection(content)
        scroll = SavedMarkScrollView(this)
        column = ReadingColumn(scroll)
        column.append(section)
        attachSelection(section)
        spoken = SpokenPassage(content, scroll)
        scroll.attach(content, marksAt = marksOf(section), onMarks = { overlapping ->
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
            if (!controlsHidden) setControlsHidden(true) else turnChapter(direction)
        }, maySwipe = { !selectionActive }, onNavigationGesture = activityCapture::navigationGesture)
        scroll.onSettled = { extendColumn() }
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            if (loaded && fontReflowAnchor == null && !scroll.adjusting) {
                restingAt = null
                column.reading()?.let(::activate)
                if (!spoken.following) {
                    if (!controlsHidden) setControlsHidden(true)
                    activityCapture.movement()
                } else clearBar()
                updateStatus()
                pendingPosition?.cancel()
                pendingPosition = lifecycleScope.launch {
                    delay(850)
                    savePosition(visibleOffset())
                }
                if (column.shortBelow(1)) extendColumn()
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
                val (read, cuts) = withContext(Dispatchers.Default) {
                    val parsed = MobiText.parse(MobiDocument.readHtml(source))
                    parsed to MobiBlocks.split(parsed.text, parsed.chapters, CHUNK)
                }
                if (read.text.isBlank()) error("No se encontró texto legible en este MOBI.")
                text = read.text
                chapters = read.chapters
                blocks = cuts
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

    private fun attachSelection(section: BlockSection) {
        section.text.setTextIsSelectable(true)
        // Taking the focus must not scroll to the start of a block that is seen from its middle.
        section.text.setRevealOnFocusHint(false)
        // Scriptura's native menu preserves Copy / Share / Select all.
        DefinitionUi.attach(this, section.text, aiConfigured(), object : DefinitionUi.Delegate {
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
                AiChatActivity.start(this@MobiReaderActivity, bookId, word, locator(section.start + section.selectionStart))
            }
            override fun captureAnnotation(quote: String, start: Int, end: Int):
                com.javierrb35.bibliotecaia.study.DefinitionAnnotation.Target? {
                val absolute = section.start + start
                return if (SelectionAnchors.exactMatch(text, absolute, quote))
                    com.javierrb35.bibliotecaia.study.DefinitionAnnotation.Target(bookId, locator(absolute), quote)
                else null
            }
            override fun showError(message: String) {
                Toast.makeText(this@MobiReaderActivity, message, Toast.LENGTH_LONG).show()
            }
        }, DefinitionUi.SelectionHandler { quote, start, _ ->
            AnnotationEditor.show(this, bookId, locator(section.start + start), quote, "NOTE")
        }, DefinitionUi.UnderlineHandler { quote, start, _ ->
            lifecycleScope.launch {
                try {
                    repository.addAnnotation(bookId, locator(section.start + start), quote, "", "HIGHLIGHT")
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
            } else AiChatActivity.start(this, bookId, quote, locator(section.start + start))
        }, object : DefinitionUi.SelectionLifecycle {
            override fun onSelectionChanged(start: Int, end: Int) {
                selectionActive = start >= 0 && end > start
                if (selectionActive) {
                    selecting = section
                    section.selectionStart = start
                }
                activityCapture.stateChanged()
            }
            override fun onSelectionFinished() {
                // The end of a selection in one block may arrive once another has begun below.
                if (selecting !== section) return
                selectionActive = false
                activityCapture.stateChanged()
            }
        }, object : DefinitionUi.SavedMarkHandler {
            override fun hasSavedMark(start: Int, end: Int) =
                savedMarksWithin(section, start, end).isNotEmpty()

            override fun onShowSavedMark(start: Int, end: Int) {
                SavedAnnotationSheet.show(this@MobiReaderActivity, repository,
                    savedMarksWithin(section, start, end))
            }
        })
    }

    /**
     * Validated absolute range is the same ground truth paintMarks()
     * uses. Do NOT depend on AnnotationHitSpan surviving TextView's
     * selection/transformation lifecycle (regression since v0.1.40).
     */
    private fun marksOf(section: BlockSection): (Int) -> List<AnnotationEntity> = { textOffset ->
        val absolute = section.start + textOffset
        annotations.filter { saved ->
            val start = validatedMarkOffset(saved)
            saved.deletedAt == null && saved.kind in setOf("NOTE", "HIGHLIGHT") &&
                start != null && absolute >= start &&
                absolute < start + saved.quote.length
        }
    }

    /** The block at the top of the screen is the one the position and the actions refer to. */
    private fun activate(visible: BlockSection) {
        section = visible
        content = visible.text
    }

    private fun clearBar() = clearTopBar(scroll, column.view, top, controlsHidden, column.textTop(section))

    /** The contextual Ver anotación action uses the same painted ranges as tapping. */
    private fun savedMarksWithin(section: BlockSection, start: Int, end: Int): List<AnnotationEntity> {
        if (start < 0 || end <= start) return emptyList()
        val absoluteStart = section.start + start
        val absoluteEnd = section.start + end
        return annotations.filter { saved ->
            val markStart = validatedMarkOffset(saved)
            saved.deletedAt == null && saved.kind in setOf("NOTE", "HIGHLIGHT") &&
                markStart != null && markStart < absoluteEnd &&
                absoluteStart < markStart + saved.quote.length
        }
    }

    /** One screen at a time, running from one block into the next. */
    private fun turnPage(direction: Int) {
        if (!loaded || direction == 0 || fontReflowAnchor != null) return
        returnChip.turned()
        if (scroll.pageBy(direction)) return
        if (direction < 0) blocks.getOrNull(column.first.index - 1)?.let { showChunk(it.start) }
        else blocks.getOrNull(column.last.index + 1)?.let { showChunk(it.start) }
    }

    /**
     * A sideways swipe goes to the start of the next or of the previous chapter, as in EPUB.
     * A MOBI without recognizable chapters keeps turning one screen.
     */
    private fun turnChapter(direction: Int) {
        if (!loaded || direction == 0 || fontReflowAnchor != null) return
        if (chapters.isEmpty()) { turnPage(direction); return }
        val starts = (listOf(0) + chapters.map { it.start }).distinct()
        val current = starts.indexOfLast { it <= visibleOffset().coerceAtLeast(section.start) }
        val target = starts.getOrNull(current + direction) ?: return
        // Leaving a chapter half read may be an accident: offer the way back. At its edge it is reading on.
        val atEdge = if (direction > 0) column.sections.any {
                it.start == target && column.textTop(it) < scroll.scrollY + scroll.height }
            else visibleOffset() == starts[current]
        if (atEdge) returnChip.turned() else returnChip.jumped()
        showChunk(target)
    }

    private fun setControlsHidden(hidden: Boolean) {
        controlsHidden = hidden
        // INVISIBLE, not GONE: no layout is requested, so the reading point cannot move.
        val visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        top.visibility = visibility
        noteRow.visibility = visibility
        returnChip.controlsShown(!hidden, noteRow.height)
        clearBar()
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

    private fun showAt(at: Int) = showChunk(at)

    private fun toggleSpeech() {
        if (speech.active()) { speech.stop(); return }
        if (!loaded) {
            Toast.makeText(this, "El texto MOBI todavía se está preparando.", Toast.LENGTH_SHORT).show()
            return
        }
        // From the first line on screen, not from the start of the block. MOBI text carries no language.
        speakingSection = section
        spoken.follow(content)
        speech.toggle(this, content.text.toString(), visibleOffset() - offset, null, speechListener)
    }

    /** That character on the first line of the screen, with the text around it above and below. */
    private fun showChunk(at: Int, recordPosition: Boolean = true) {
        if (!loaded) return
        activityCapture.navigationBoundary()
        fontReflowAnchor = null
        if (speech.active() && !automaticSpeechAdvance) speech.stop()
        // New text always opens on the full screen, its first lines uncovered.
        setControlsHidden(true)
        val target = at.coerceIn(0, text.lastIndex)
        val index = MobiBlocks.indexOf(blocks, target)
        val present = column.sections.firstOrNull { it.index == index }
        if (present != null && present.text.length() > 0 && column.laidOut &&
            column.lineTop(present, target - present.start) <= scroll.maxScroll) {
            activate(present)
        } else {
            column.keepOnly(section)
            selectionActive = false
            fill(section, index)
            var last = index
            while (last + 1 < blocks.size && last - index < MAX_BLOCKS_TO_FILL &&
                blocks[last].end - target < SCREENFUL) join(prepare(++last), below = true)
        }
        pendingPosition?.cancel()
        placeAt(target) { if (recordPosition) savePosition(target) }
        updateStatus()
    }

    /** Everything that depends on the block, not on where it is in the column. */
    private fun fill(section: BlockSection, index: Int) {
        section.index = index
        section.separator.show(blocks[index].title)
        paintMarks(section)
        style(section)
    }

    private fun prepare(index: Int) = BlockSection(TextView(this)).also {
        attachSelection(it)
        scroll.add(it.text, marksOf(it))
        fill(it, index)
    }

    private fun join(section: BlockSection, below: Boolean) {
        if (below) column.append(section) else column.prepend(section)
        // The padding of a block depends on whether the next one goes on with the same chapter.
        column.sections.forEach(::style)
    }

    /** Keeps a couple of screens ready around the reader; what goes above waits until nothing moves. */
    private fun extendColumn() {
        if (!loaded || fontReflowAnchor != null || !column.laidOut) return
        val mayGrowAbove = scroll.still && !selectionActive
        val below = column.last.index + 1 < blocks.size && column.shortBelow()
        if (!below && !(mayGrowAbove && column.first.index > 0 && column.shortAbove())) {
            if (mayGrowAbove && !speech.active()) column.trim(section)
            return
        }
        scroll.clearCursors()
        join(prepare(if (below) column.last.index + 1 else column.first.index - 1), below)
        scroll.settleSoon()
    }

    private fun aiConfigured() = AiKeyStore.providers().any { AiKeyStore.getKey(this, it) != null }

    /** Restore the underline at the EXACT absolute offset, never at another matching quote. */
    private fun paintMarks() = column.sections.forEach(::paintMarks)

    private fun paintMarks(section: BlockSection) {
        if (!loaded || blocks.isEmpty()) return
        val offset = section.block.start
        val endOffset = section.block.end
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
        section.text.setText(rendered, TextView.BufferType.SPANNABLE)
        // setText leaves the cursor at the start and TextView's next pre-draw would scroll to it.
        (section.text.text as? android.text.Spannable)?.let(android.text.Selection::removeSelection)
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
        (fontReflowAnchor ?: restingAt)?.let { return it }
        return (offset + column.offsetAtTop(section)).coerceAtMost(text.length)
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
    /** Resize the text in place: annotations, speech and absolute text offsets survive. */
    private fun applyFontSizeAt(anchor: Int) {
        if (loaded && fontReflowAnchor == null) {
            activityCapture.navigationBoundary()
            pendingPosition?.cancel()
            placeAt(anchor)
        }
        applySettings()
    }

    /** Once the column is laid out, leaves the line of [anchor] at the top of the screen. */
    private fun placeAt(anchor: Int, done: () -> Unit = {}) {
        fontReflowAnchor = anchor
        activityCapture.stateChanged()
        val target = column.sections.lastOrNull { it.start <= anchor } ?: section
        scroll.clearCursors()
        scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (isDestroyed || target !in column.sections || fontReflowAnchor != anchor) {
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
                if (!column.laidOut) return true
                scroll.viewTreeObserver.removeOnPreDrawListener(this)
                scroll.scrollTo(0, column.lineTop(target, anchor - target.start))
                activate(target)
                fontReflowAnchor = null
                restingAt = anchor
                clearBar()
                activityCapture.stateChanged()
                updateStatus()
                done()
                scroll.settleSoon()
                return true
            }
        })
        scroll.invalidate()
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
    /** The page of one block. Every setter only asks for layout if it changes something. */
    private fun style(section: BlockSection) {
        val next = column.sections.getOrNull(column.sections.indexOf(section) + 1).takeIf { section in column.sections }
        fun continues(at: BlockSection) = at.index > 0 && blocks.getOrNull(at.index)?.title == null
        // A chapter cut into blocks reads as one text: no page margins between them.
        look.applyTo(section.text, topDp = if (continues(section)) 0 else 28,
            bottomDp = if (next != null && continues(next)) 0 else 32)
        section.text.textSize = preferences.getFloat("size", 20f)
        section.separator.paint(look.palette)
    }

    private fun applySettings() {
        look = ReaderLook.read(this)
        val palette = look.palette
        root.setBackgroundColor(palette.background)
        column.sections.forEach(::style)
        palette.applyChrome(top)
        palette.applyChrome(noteRow)
        actionControls.forEach { it.paint(palette) }
        speechBar.paint(palette)
        returnChip.paint(palette)
        status.setTextColor(palette.secondary)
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
