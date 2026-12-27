@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.javierrb35.bibliotecaia.reader.epub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.text.SpannableString
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.text.style.BackgroundColorSpan
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.GestureDetector
import com.javierrb35.bibliotecaia.reader.gestures.HorizontalSwipeGesture
import android.os.Bundle
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.javierrb35.bibliotecaia.reader.ChapterBreak
import com.javierrb35.bibliotecaia.reader.ChapterSeparator
import com.javierrb35.bibliotecaia.reader.ColumnSection
import com.javierrb35.bibliotecaia.reader.ReaderControl
import com.javierrb35.bibliotecaia.reader.clearTopBar
import com.javierrb35.bibliotecaia.reader.ReaderDialogs
import com.javierrb35.bibliotecaia.reader.ReaderLook
import com.javierrb35.bibliotecaia.reader.ReaderPalette
import com.javierrb35.bibliotecaia.reader.ReaderSettingsPanel
import com.javierrb35.bibliotecaia.reader.ReadingColumn
import com.javierrb35.bibliotecaia.reader.ReadingTimeLeft
import com.javierrb35.bibliotecaia.reader.ReturnChip
import com.javierrb35.bibliotecaia.ui.EditorialTypeface
import org.readium.r2.navigator.epub.css.FontStyle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import com.javierrb35.bibliotecaia.data.ReadingRepository
import com.javierrb35.bibliotecaia.reader.annotations.AnnotationHitSpan
import com.javierrb35.bibliotecaia.reader.annotations.SavedMarkScrollView
import com.javierrb35.bibliotecaia.reader.annotations.SavedAnnotationSheet
import com.javierrb35.bibliotecaia.reader.speech.ReaderSpeech
import com.javierrb35.bibliotecaia.reader.speech.ReaderSpeechBar
import com.javierrb35.bibliotecaia.reader.speech.SpokenPassage
import com.javierrb35.bibliotecaia.ai.AiChatActivity
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.ai.AiKeyStore
import com.javierrb35.bibliotecaia.study.DefinitionUi
import com.javierrb35.bibliotecaia.study.WordMeaning
import com.javierrb35.bibliotecaia.ui.AnnotationEditor
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import org.json.JSONObject
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.preferences.Color as ReaderColor
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.epub.EpubLayout
import org.readium.r2.shared.publication.presentation.presentation
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.getOrElse

/** Offline EPUB reading using Readium; original files are never rewritten. */
class EpubReaderActivity : AppCompatActivity(), EpubNavigatorFragment.Listener,
    com.javierrb35.bibliotecaia.analytics.ReadingAnnotationCaptureOwner {
    companion object {
        private const val BOOK = "book_id"
        private const val LOCATION = "locator"
        private const val VIEW_SAVED_TEXT_ID = 0x5C124
        private const val MATCH_SHOWN_MS = 6_000L
        private const val VERTICAL_GESTURES_MIGRATION = "vertical_gestures_v1"
        /** Files looked at, at most, to find where the next chapter begins. */
        private const val MAX_NEIGHBOUR_FILES = 40
        /** Files added, at most, to fill the screen under the line a chapter opens at. */
        private const val MAX_FILES_TO_FILL = 40
        private val saves = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val saveMutex = Mutex()
        fun start(context: Context, bookId: String, locatorJson: String? = null) {
            context.startActivity(Intent(context, EpubReaderActivity::class.java)
                .putExtra(BOOK, bookId).putExtra(LOCATION, locatorJson))
        }
    }

    private lateinit var bookId: String
    // Lectura bajo demanda: copia temporal pineada y su procedencia.
    private var tempPinnedHash: String? = null
    private var openedFromTemp = false
    private val repository by lazy { ReadingRepository(applicationContext) }
    private val preferences by lazy { getSharedPreferences("epub_reader", MODE_PRIVATE) }
    private var publication: Publication? = null
    private var navigator: EpubNavigatorFragment? = null
    private var pendingSave: Job? = null
    private var searchJob: Job? = null
    private var latest: Locator? = null
    private var annotations = emptyList<AnnotationEntity>()
    private lateinit var root: FrameLayout
    private lateinit var controls: LinearLayout
    private lateinit var readerBookTitle: TextView
    private lateinit var footer: LinearLayout
    private lateinit var sectionLabel: TextView
    private lateinit var positionLabel: TextView
    private lateinit var bookmarkButton: MaterialButton
    /** Full-screen reading: the text owns the whole screen and the controls float over it. */
    private var controlsHidden = true
    private lateinit var chapterSeek: SeekBar
    private var seeking = false
    private var readiumSelectionActive = false
    private var nativeSelectionActive = false
    private lateinit var loading: TextView
    private lateinit var webFrame: FrameLayout
    /** Runs one chapter into the next in «Diseño original». */
    private lateinit var readiumFlow: ReadiumFlow
    private lateinit var nativeScroll: SavedMarkScrollView
    /** The text of [nativeSection], the chapter at the top of the screen. */
    private lateinit var nativeText: TextView
    private lateinit var nativeSection: NativeSection
    private lateinit var column: ReadingColumn<NativeSection>
    /** The chapter being read aloud, which may no longer be the one on screen. */
    private var speakingSection: NativeSection? = null
    private lateinit var speechButton: ReaderControl
    private lateinit var speechBar: ReaderSpeechBar
    private lateinit var spoken: SpokenPassage
    private lateinit var returnChip: ReturnChip<ReadingPoint>
    private var actionControls = emptyList<ReaderControl>()

    /** A place to come back to, in the layout it was read in. */
    private class ReadingPoint(val native: Boolean, val chapter: Int, val offset: Int, val locator: Locator?)
    private val speech = ReaderSpeech()
    private var audioReading = false
    private val activityCapture by lazy {
        com.javierrb35.bibliotecaia.analytics.ReaderActivityCapture(this, visibleContent = {
            if (nativeMode && ::nativeText.isInitialized && !nativeRestoring)
                com.javierrb35.bibliotecaia.analytics.VisibleReadingContent.from(
                    nativeText, nativeChapter?.href.orEmpty()) else if (!nativeMode) observedReadiumViewport() else null
        }) { activityModality() }
    }

    private var readiumViewport: com.javierrb35.bibliotecaia.analytics.ReadingViewport? = null
    private var readiumViewportAt = 0L
    private var readiumViewportHref: String? = null
    private var readiumViewportRequestAt = -2_000L
    private var readiumViewportJob: kotlinx.coroutines.Job? = null

    private fun invalidateReadingViewport() {
        activityCapture.navigationBoundary()
        readiumViewportJob?.cancel()
        readiumViewportJob = null
        readiumViewport = null
        readiumViewportHref = null
    }

    private fun observedReadiumViewport(): com.javierrb35.bibliotecaia.analytics.ReadingViewport? {
        val fragment = navigator ?: return null
        val locator = latest ?: return null
        // Between two chapters the locator speaks of one of them only.
        if (!readiumFlow.aligned) return null
        val href = locator.href.toString()
        val now = android.os.SystemClock.elapsedRealtime()
        if (readiumViewportJob?.isActive != true && now - readiumViewportRequestAt >= 2_000L) {
            readiumViewportRequestAt = now
            readiumViewportJob = lifecycleScope.launch {
                val value = try {
                    ReadiumReadingViewport.decode(fragment.evaluateJavascript(ReadiumReadingViewport.script()), href)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (!nativeMode && navigator === fragment && latest == locator && hasWindowFocus() &&
                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    readiumViewport = value
                    readiumViewportHref = href
                    readiumViewportAt = android.os.SystemClock.elapsedRealtime()
                    activityCapture.stateChanged()
                }
            }
        }
        return readiumViewport?.takeIf { readiumViewportHref == href && now - readiumViewportAt in 0L..15_000L }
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
        if (publication == null || !::loading.isInitialized || loading.visibility == View.VISIBLE ||
            nativeRestoring || nativeSelectionActive || readiumSelectionActive) return null
        if (audioReading) return "LISTENING"
        if (speech.active() && !speech.paused()) return null
        val ready = if (nativeMode) nativeChapter != null && nativeScroll.isShown && nativeText.layout != null
            else latest != null && webFrame.isShown
        return if (ready) "VISUAL_ESTIMATED" else null
    }

    override fun onPause() {
        activityCapture.pause()
        readiumViewportJob?.cancel()
        readiumViewportJob = null
        readiumViewport = null
        readiumViewportHref = null
        super.onPause()
    }

    private var pendingSpeechStart = false
    private var advanceSpeech = false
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
        override fun onSegment(start: Int, end: Int) {
            if (nativeMode && !nativeRestoring) spoken.segment(start, end, ReaderPalette.at(themeIndex))
        }
        override fun onWord(offset: Int) {
            if (nativeMode && !nativeRestoring) spoken.word(offset,
                if (controlsHidden) 0 else controls.height, if (controlsHidden) 0 else footer.height)
        }
        override fun onError(message: String) { toast(message) }
        override fun onFinished() = speakNextChapter()
    }
    private var nativeMode = true
    private var nativeChapter: NativeEpubText.Chapter? = null
    private var nativeIndex = 0
    private var nativeLoading: Job? = null
    private var nativeExtending: Job? = null
    private var nativeTurning: Job? = null
    /** Files without readable text (a cover, a plate): only «Diseño original» can show them. */
    private val textless = HashSet<Int>()
    private var nativeSave: Job? = null
    private var nativeTouchX = 0f
    private var nativeTouchY = 0f
    private var nativeGeneration = 0
    private var nativeRestoring = false
    private var nativeFontReflowOffset: Int? = null
    private var nativeRestoreTarget: String? = null
    private var nativeMoved = false
    private var readiumMoved = false
    private var readiumNavigationArmed = false
    /** Locator de una VISITA (Ir al texto de una anotación): se muestra pero
     *  jamás reemplaza la posición de lectura guardada del usuario. */
    private var readiumVisitedLocator: Locator? = null
    @Volatile private var lastQueuedLocator: String? = null
    @Volatile private var positionWriteRevision = 0L
    private var lastNativeReadiumKey: String? = null
    private var nativeReadiumRefresh: Job? = null
    private val themeIndex get() = look.theme
    private var look = ReaderLook(0, true, 1, 1, ReaderLook.SYSTEM_BRIGHTNESS, false)
    private var fontScale = 1.1f
    private var scroll = false

    /** One file of the book in the column. [chapter] is null when it has no text of its own. */
    private inner class NativeSection(text: TextView) : ColumnSection(ChapterSeparator(this@EpubReaderActivity), text) {
        var index = 0
        var chapter: NativeEpubText.Chapter? = null
        /** Contents entries that open somewhere in this chapter, by where they start in its text. */
        var entries = emptyList<ContentsPlace>()
        var selectionStart = 0
        /** Nothing starts here: the previous file goes on without a break. */
        val continues get() = separator.visibility != View.VISIBLE
    }
    private class ContentsEntry(val href: String, val title: String, val depth: Int)
    private class ContentsPlace(val offset: Int, val title: String, val depth: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Publication opens asynchronously. Do not ask FragmentManager to restore a navigator
        // without its publication factory after process death; restore our persisted Locator instead.
        super.onCreate(null)
        bookId = intent.getStringExtra(BOOK) ?: run { finish(); return }
        look = ReaderLook.read(this)
        fontScale = preferences.getFloat("font", 1.1f).coerceIn(.75f, 2f)
        // Existing paginated installations are migrated once to the safer
        // vertical-scrolling default. Aa still lets the reader opt into pages.
        val migrated = preferences.getBoolean(VERTICAL_GESTURES_MIGRATION, false)
        scroll = if (migrated) preferences.getBoolean("scroll", true) else true
        if (!migrated) preferences.edit().putBoolean("scroll", true)
            .putBoolean(VERTICAL_GESTURES_MIGRATION, true).apply()
        nativeMode = preferences.getBoolean("native_selection", true)
        createLayout()
        val restored = savedInstanceState?.getString(LOCATION) ?: intent.getStringExtra(LOCATION)
        lifecycleScope.launch {
            try {
                val book = AppDatabase.get(this@EpubReaderActivity).bookDao().findById(bookId)
                    ?: error("El libro ya no está en la biblioteca.")
                readerBookTitle.text = book.title
                // Lectura bajo demanda: protege la copia temporal mientras el
                // lector viva y resuelve el original permanente o, en su defecto,
                // la copia temporal verificada. La identidad del libro no cambia.
                TempReadingCache.pin(book.contentHash)
                tempPinnedHash = book.contentHash
                val savedLocator = restored ?: repository.position(bookId)?.locator
                lastQueuedLocator = savedLocator
                val initial = parseLocator(savedLocator)
                val source = TempReadingCache.resolve(applicationContext, book)
                    ?: error("El original de este libro no está disponible en este dispositivo.")
                openedFromTemp = source.parentFile == TempReadingCache.directory(applicationContext.cacheDir)
                val opened = EpubOpener.open(applicationContext, source)
                publication = opened
                if (opened.isRestricted) error("Este EPUB está protegido y no se puede abrir.")
                activityCapture.bind(book.contentHash)
                val fragment = lifecycle.withResumed {
                    supportFragmentManager.fragmentFactory = EpubNavigatorFactory(opened).createFragmentFactory(
                        initialLocator = initial, initialPreferences = readerPreferences(), listener = this@EpubReaderActivity,
                        configuration = EpubNavigatorFragment.Configuration(
                            selectionActionModeCallback = com.javierrb35.bibliotecaia.study.ReadiumDictionaryCallback(
                                this@EpubReaderActivity, selectionCallback
                            ) { navigator?.currentSelection()?.locator?.text?.highlight }
                        ).apply {
                            addFontFamilyDeclaration(FontFamily("Literata"), listOf(FontFamily("serif"))) {
                                addFontFace {
                                    addSource(EditorialTypeface.REGULAR)
                                    setFontWeight(200..900)
                                    setFontStyle(FontStyle.NORMAL)
                                }
                                addFontFace {
                                    addSource(EditorialTypeface.ITALIC)
                                    setFontWeight(200..900)
                                    setFontStyle(FontStyle.ITALIC)
                                }
                            }
                        }
                    )
                    val created = supportFragmentManager.fragmentFactory.instantiate(classLoader, EpubNavigatorFragment::class.java.name)
                        as EpubNavigatorFragment
                    supportFragmentManager.beginTransaction().replace(R.id.epub_navigator, created).commitNow()
                    created
                }
                navigator = fragment
                // Decorations are interactive: tapping a saved NOTE opens
                // the existing edit/delete dialog instead of leaving an
                // unresponsive coloured fragment in the Readium WebView.
                fragment.addDecorationListener("annotations",
                    object : DecorableNavigator.Listener {
                        override fun onDecorationActivated(
                            event: DecorableNavigator.OnActivatedEvent
                        ): Boolean {
                            val mark = annotations.firstOrNull {
                                it.id == event.decoration.id
                            } ?: return false
                            if (mark.deletedAt != null || mark.kind !in setOf("NOTE", "HIGHLIGHT")) return false
                            readiumHitRequest++
                            showSavedTextMark(mark)
                            return true
                        }
                    })
                repository.markOpened(bookId)
                if (nativeMode) {
                    val initialIndex = opened.readingOrder.indexOfFirst {
                        initial?.href?.toString() == it.url().toString()
                    }.coerceAtLeast(0)
                    val initialOffset = NativeEpubAnchors.point(savedLocator)?.offset
                    nativeRestoreTarget = savedLocator
                    showNativeChapter(initialIndex, initialOffset ?: 0,
                        restoreFraction = if (initialOffset == null) initial?.locations?.progression else null,
                        recordPosition = false)
                } else {
                    showReadingSurface()
                    loading.visibility = View.GONE
                    activityCapture.stateChanged()
                }
                hintFullScreen()
                // Neither side tap nor keyboard arrows turn a page. Readium
                // handles horizontal swipes in paginated mode; ReadiumTouchFrame
                // owns axis-locked chapter swipes in vertical scroll mode.
                fragment.addInputListener(object : InputListener {
                    override fun onTap(event: TapEvent): Boolean {
                        if (nativeMode) return false
                        // Readium consumes direct decoration activations first.
                        // For a generic tap, try geometry/native bridge before
                        // toggling concentration. event.point is relative to
                        // the publication view in physical pixels.
                        showReadiumMarkedAt(event.point.x, event.point.y, toggleIfMiss = true)
                        return true
                    }
                })
                launch {
                    fragment.currentLocator.collect { locator ->
                        // Keep the WebView resource locator even while its
                        // native TextView surface is visible. Otherwise an
                        // immediate Maquetación toggle on the SAME chapter
                        // has no href for the saved-note bridge until the user
                        // manually navigates to another chapter.
                        val previous = latest
                        latest = locator
                        if (previous == null) activityCapture.stateChanged()
                        if (!nativeMode) {
                            refreshNativeReadiumMarks(fragment)
                            sectionLabel.text = locator.title.orEmpty()
                            sectionLabel.visibility = if (locator.title.isNullOrBlank()) View.GONE else View.VISIBLE
                            // Same words as «Texto adaptable»; without the text there is no time left to estimate.
                            val chapters = publication?.readingOrder.orEmpty()
                            val chapter = chapters.indexOfFirst {
                                it.url().toString().substringBefore('#') == locator.href.toString().substringBefore('#')
                            }
                            val percent = (100 * if (chapter >= 0)
                                (chapter + (locator.locations.progression ?: 0.0)) / chapters.size
                                else locator.locations.totalProgression ?: 0.0).toInt().coerceIn(0, 100)
                            positionLabel.contentDescription = null
                            positionLabel.text = if (chapter >= 0) "$percent % · ${chapter + 1}/${chapters.size}" else "$percent %"
                            // Do not manufacture a newer position merely by opening
                            // a book on another screen. Save subsequent navigation.
                            if (readiumNavigationArmed && previous != null && previous != locator) readiumMoved = true
                            // Una visita a una anotación muestra el pasaje pero
                            // nunca regraba la posición de lectura (defecto: los
                            // marcadores "se perdían" tras consultar uno).
                            if (readiumVisitedLocator != null && locator == readiumVisitedLocator) {
                                readiumVisitedLocator = null
                                return@collect
                            }
                            if (!readiumMoved) return@collect
                            pendingSave?.cancel()
                            pendingSave = lifecycleScope.launch {
                                delay(900)
                                try { persist(locator) }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { toast("No se pudo guardar la posición. Comprueba el espacio disponible.") }
                            }
                        }
                    }
                }
                launch {
                    repository.observeAnnotations(bookId).collect { saved ->
                        val changed = annotations != saved
                        annotations = saved
                        if (changed && nativeMode && nativeChapter != null) paintNativeMarks()
                        fragment.applyDecorations(EpubAnnotationMarks.forReadium(saved), "annotations")
                        if (!nativeMode) {
                            lastNativeReadiumKey = null
                            refreshNativeReadiumMarks(fragment)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Una copia temporal que no se puede abrir se descarta para que
                // el próximo intento recupere un original fresco.
                if (openedFromTemp) tempPinnedHash?.let {
                    TempReadingCache.invalidate(applicationContext, it)
                }
                loading.visibility = View.VISIBLE
                // Nothing to read: leave the way back in sight.
                setControlsHidden(false)
                activityCapture.stateChanged()
                loading.text = com.javierrb35.bibliotecaia.ui.UserMessage.of(failure, "No se ha podido abrir este EPUB. El original se conserva.")
            }
        }
    }

    private fun createLayout() {
        root = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.bia_background))
        }
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bia_surface))
            // An overlay: a touch on its empty areas must not reach the text underneath.
            isClickable = true
        }
        val heading = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14.dp, 8.dp, 16.dp, 3.dp)
        }
        heading.addView(button("") { finish() }.apply {
            setIconResource(R.drawable.ic_editorial_back)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconSize = 24.dp
            iconPadding = 0
            setPadding(0, 0, 0, 0)
            contentDescription = "Volver a la biblioteca"
            minimumWidth = 46.dp
            minWidth = 46.dp
        }, LinearLayout.LayoutParams(48.dp, 48.dp))
        val identity = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(13.dp, 0, 0, 0)
        }
        readerBookTitle = TextView(this).apply {
            text = "Tu lectura"
            textSize = 19f
            typeface = EditorialTypeface.serif(context)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(getColor(R.color.bia_text))
        }
        identity.addView(readerBookTitle)
        heading.addView(identity, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(heading)
        speechButton = ReaderControl(this, R.drawable.ic_reader_listen, "Escuchar") { toggleSpeech() }
        actionControls = listOf(
            ReaderControl(this, R.drawable.ic_ux_list, getString(R.string.epub_contents)) { showContents() },
            ReaderControl(this, R.drawable.ic_premium_search, getString(R.string.epub_search)) { search() },
            ReaderControl(this, R.drawable.ic_reader_text, getString(R.string.epub_settings)) { settings() },
            ReaderControl(this, R.drawable.ic_note, "Notas") { showAnnotations() },
            speechButton)
        controls.addView(ReaderControl.row(this, actionControls).apply { setPadding(8.dp, 0, 8.dp, 6.dp) })
        controls.addView(View(this).apply {
            setBackgroundColor(getColor(R.color.bia_outline))
        }, LinearLayout.LayoutParams(-1, 1.dp))
        val frame = FrameLayout(this)
        webFrame = ReadiumTouchFrame(this).apply { id = R.id.epub_navigator }
        frame.addView(webFrame, FrameLayout.LayoutParams(-1, -1))
        readiumFlow = ReadiumFlow(webFrame, readiumFlowHost)
        webFrame.viewTreeObserver.addOnPreDrawListener { readiumFlow.sync(); true }
        nativeText = TextView(this).apply {
            id = R.id.epub_native_text
            setTextIsSelectable(true)
            isLongClickable = true
        }
        nativeScroll = SavedMarkScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            visibility = View.INVISIBLE
        }
        column = ReadingColumn(nativeScroll)
        nativeSection = NativeSection(nativeText)
        column.append(nativeSection)
        frame.addView(nativeScroll, FrameLayout.LayoutParams(-1, -1))
        spoken = SpokenPassage(nativeText, nativeScroll)
        attachNativeSelection(nativeSection)
        loading = TextView(this).apply {
            text = getString(R.string.epub_opening); textSize = 18f; gravity = android.view.Gravity.CENTER
            isClickable = true
            setPadding(24.dp, 24.dp, 24.dp, 24.dp)
        }
        frame.addView(loading, FrameLayout.LayoutParams(-1, -1))
        // The reading surface never changes size: showing or hiding the controls cannot
        // re-layout the text nor move the reading point.
        root.addView(frame, FrameLayout.LayoutParams(-1, -1))
        footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bia_surface))
            isClickable = true
        }
        footer.addView(View(this).apply {
            setBackgroundColor(getColor(R.color.bia_outline))
        }, LinearLayout.LayoutParams(-1, 1.dp))
        chapterSeek = SeekBar(this).apply {
            max = 1000
            contentDescription = "Moverse por el capítulo"
            setPadding(24.dp, 10.dp, 24.dp, 2.dp)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) seekNativeChapter(progress / 1000f)
                }
                override fun onStartTrackingTouch(bar: SeekBar) { returnChip.jumped(); seeking = true }
                override fun onStopTrackingTouch(bar: SeekBar) { seeking = false }
            })
        }
        speechBar = ReaderSpeechBar(this, speech)
        footer.addView(speechBar, LinearLayout.LayoutParams(-1, -2))
        footer.addView(chapterSeek, LinearLayout.LayoutParams(-1, -2))
        val footerRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.dp, 8.dp, 12.dp, 8.dp)
        }
        val place = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 48.dp
            setPadding(12.dp, 0, 8.dp, 0)
        }
        fun placeLine(size: Float) = TextView(this).apply {
            textSize = size
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            place.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        sectionLabel = placeLine(15f).apply { typeface = EditorialTypeface.serif(context); visibility = View.GONE }
        positionLabel = placeLine(13f).apply { text = "0 %" }
        footerRow.addView(place, LinearLayout.LayoutParams(0, -2, 1f))
        bookmarkButton = button(getString(R.string.epub_bookmark)) {
            val locator = if (nativeMode) nativeLocator(visibleNativeOffset(), "")
                else latest?.toJSON()?.toString()
            // Revisión UX 1.0: a bookmark is one tap; a long press adds a note to it.
            locator?.let { saveBookmark(it) }
        }.apply {
            contentDescription = "Guardar marcador en esta posición. Mantén pulsado para añadirle una nota"
            setOnLongClickListener {
                val locator = if (nativeMode) nativeLocator(visibleNativeOffset(), "")
                    else latest?.toJSON()?.toString()
                locator?.let { AnnotationEditor.show(this@EpubReaderActivity, bookId, it, "", "BOOKMARK") }
                true
            }
        }
        footerRow.addView(bookmarkButton,
            LinearLayout.LayoutParams(-2, 48.dp).apply { marginEnd = 6.dp })
        footer.addView(footerRow)
        root.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        returnChip = ReturnChip(this, ::currentPoint, ::goTo)
        root.addView(returnChip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = 16.dp })
        // The voice bar comes and goes with the controls on screen: the chip stays above them.
        footer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!controlsHidden) returnChip.post { returnChip.controlsShown(!controlsHidden, footer.height) }
        }
        // INVISIBLE, not GONE: toggling them requests no layout at all.
        controls.visibility = View.INVISIBLE
        footer.visibility = View.INVISIBLE
        setContentView(root)
        applyTheme()
    }


    /** Scriptura's exact native TextView selection mechanism, not Readium WebView handles. */
    private fun attachNativeSelection(section: NativeSection) {
        // Taking the focus must not scroll to the start of a chapter that is seen from its middle.
        section.text.setRevealOnFocusHint(false)
        DefinitionUi.attach(this, section.text, aiConfigured(), object : DefinitionUi.Delegate {
            override fun openExternal(url: String) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: Exception) { toast("No se pudo abrir la fuente externa.") }
            }
            override fun explainWithGemini(word: String) {
                val locator = nativeLocator(section.selectionStart, word, section)
                AiChatActivity.start(this@EpubReaderActivity, bookId, word, locator)
            }
            override fun captureAnnotation(quote: String, start: Int, end: Int):
                com.javierrb35.bibliotecaia.study.DefinitionAnnotation.Target? =
                nativeLocator(start, quote, section)?.let {
                    com.javierrb35.bibliotecaia.study.DefinitionAnnotation.Target(bookId, it, quote)
                }
            override fun showError(message: String) = toast(message)
        }, DefinitionUi.SelectionHandler { quote, start, _ ->
            val locator = nativeLocator(start, quote, section)
            if (locator != null) AnnotationEditor.show(this, bookId, locator, quote, "NOTE")
            else toast("No hay un capítulo de lectura disponible.")
        }, DefinitionUi.UnderlineHandler { quote, start, _ ->
            val locator = nativeLocator(start, quote, section)
            if (locator == null) toast("No se ha podido anclar el subrayado.")
            else lifecycleScope.launch {
                try {
                    repository.addAnnotation(bookId, locator, quote, "", "HIGHLIGHT")
                    toast("Texto subrayado.")
                } catch (_: Exception) { toast("No se pudo guardar el subrayado.") }
            }
        }, DefinitionUi.FragmentHandler { quote, start, _ ->
            if (quote.length > 1200) toast("Selecciona un máximo de 1.200 caracteres.")
            else {
                val locator = nativeLocator(start, quote, section)
                if (locator != null) AiChatActivity.start(this, bookId, quote, locator)
            }
        }, object : DefinitionUi.SelectionLifecycle {
            override fun onSelectionChanged(start: Int, end: Int) {
                nativeSelectionActive = start >= 0 && end > start
                if (nativeSelectionActive) {
                    nativeSelecting = section
                    section.selectionStart = start
                }
                activityCapture.stateChanged()
            }
            override fun onSelectionFinished() {
                // The end of a selection in one chapter may arrive once another has begun below.
                if (nativeSelecting !== section) return
                nativeSelectionActive = false
                activityCapture.stateChanged()
            }
        }, object : DefinitionUi.SavedMarkHandler {
            override fun hasSavedMark(start: Int, end: Int) =
                nativeSavedMarksWithin(section, start, end).isNotEmpty()

            override fun onShowSavedMark(start: Int, end: Int) {
                SavedAnnotationSheet.show(this@EpubReaderActivity, repository,
                    nativeSavedMarksWithin(section, start, end))
            }
        })

        if (section === nativeSection) attachNativeGestures(section)
        else nativeScroll.add(section.text) { at -> nativeMarksAt(section, at) }
    }

    /**
     * Scriptura's working v0.1.38 path: the validated saved anchor is the source of truth, not a
     * transient CharacterStyle span that TextView may drop when selection/rendering changes.
     * paintNativeMarks() uses this EXACT same validated range.
     */
    private fun nativeMarksAt(section: NativeSection, at: Int): List<AnnotationEntity> {
        val chapter = section.chapter ?: return emptyList()
        return annotations.filter { mark ->
            mark.deletedAt == null && mark.kind in setOf("NOTE", "HIGHLIGHT") &&
                nativeMarkRange(mark, chapter)?.contains(at) == true
        }
    }

    /** The gestures of the whole column; each chapter only brings its own marks. */
    private fun attachNativeGestures(first: NativeSection) {
        // Scriptura parity: short tap opens all annotations at the character,
        // long-press/drag remains owned by TextView's native selection mode.
        nativeScroll.attach(first.text, marksAt = { at -> nativeMarksAt(first, at) }, onMarks = { overlapping ->
            SavedAnnotationSheet.show(this, repository, overlapping)
        }, onUnmarkedTap = {
            // Decisión del propietario (22/12/2026): los bordes pasan de pantalla, el centro
            // muestra u oculta los controles.
            // With the controls on screen any tap only puts them away: the lines they
            // cover have not been read yet, so the page must not turn underneath them.
            if (nativeMode) {
                val zone = nativeScroll.tapZone()
                val plate = column.sections.firstOrNull { it.chapter == null && nativeScroll.tappedOn(it.text) }
                if (!controlsHidden) setControlsHidden(true)
                else if (plate != null && zone == 0) showNativeChapter(plate.index)
                else if (zone == 0) setControlsHidden(false)
                else turnNativePage(zone)
            }
        }, onMarkedLongPress = { marked ->
            SavedAnnotationSheet.show(this, repository, marked)
        }, onHorizontalSwipe = { direction ->
            // Decisión del propietario (27/12/2026): se lee de corrido y deslizar de lado
            // cambia de capítulo.
            if (nativeMode) { if (!controlsHidden) setControlsHidden(true) else turnNativeChapter(direction) }
        }, maySwipe = { !nativeSelectionActive }, onNavigationGesture = activityCapture::navigationGesture)
        nativeScroll.onSettled = { extendNativeColumn() }
        nativeScroll.setOnScrollChangeListener { _, _, _, _, _ ->
            if (nativeMode && nativeChapter != null && !nativeRestoring && !nativeScroll.adjusting) {
                column.reading { it.chapter != null }?.let(::activate)
                // Reading on by dragging puts the controls away; the bar that moves the text does not.
                if (!controlsHidden && !seeking && !spoken.following) setControlsHidden(true)
                else clearNativeTopBar()
                if (!spoken.following) activityCapture.movement()
                nativeMoved = true
                updateNativeProgress()
                scheduleNativeSave()
                // About to reach the end of what is prepared: do not wait for the text to stop.
                if (column.shortBelow(1)) extendNativeColumn()
            }
        }
    }

    private var nativeSelecting: NativeSection? = null

    private fun clearNativeTopBar() =
        clearTopBar(nativeScroll, column.view, controls, controlsHidden, column.textTop(nativeSection))

    /** The chapter at the top of the screen is the one the labels, the position and the actions refer to. */
    private fun activate(section: NativeSection) {
        if (section === nativeSection && nativeChapter === section.chapter) return
        nativeText.id = View.NO_ID
        section.text.id = R.id.epub_native_text
        nativeSection = section
        nativeText = section.text
        nativeChapter = section.chapter
        nativeIndex = section.index
    }

    /** Native Android selection acts on verified painted spans, not quote guesses. */
    private fun nativeSavedMarksWithin(section: NativeSection, start: Int, end: Int): List<AnnotationEntity> {
        if (start < 0 || end <= start) return emptyList()
        val chapter = section.chapter ?: return emptyList()
        // The same persisted, verified anchors must work for both tapping
        // and a long-press selection, including previously imported notes.
        return annotations.filter { note ->
            val range = nativeMarkRange(note, chapter)
            note.deletedAt == null && note.kind in setOf("NOTE", "HIGHLIGHT") &&
                range != null && range.first < end && start <= range.last
        }
    }

    /** Toggle between precise native text selection and Readium's rich EPUB layout. */
    private fun setNativeMode(enabled: Boolean) {
        if (nativeMode == enabled || publication == null || nativeRestoring) return
        if (!enabled) {
            speech.stop()
            pendingSpeechStart = false
            advanceSpeech = false

            nativeSave?.cancel()
            saveNativePosition(visibleNativeOffset())
        }
        nativeMode = enabled
        readiumNavigationArmed = false
        readiumMoved = false
        pendingSave?.cancel()
        if (!enabled) lastNativeReadiumKey = null
        else nativeReadiumRefresh?.cancel()
        preferences.edit().putBoolean("native_selection", enabled).apply()
        if (enabled) {
            val pub = publication ?: return
            val index = pub.readingOrder.indexOfFirst {
                latest?.href?.toString() == it.url().toString()
            }
            // The same place of the chapter, as closely as its proportion tells.
            if (index >= 0) showNativeChapter(index, restoreFraction = latest?.locations?.progression)
            else showNativeChapter(nativeIndex, visibleNativeOffset())
        } else {
            nativeLoading?.cancel()
            nativeExtending?.cancel()
            nativeTurning?.cancel()
            showReadingSurface()
            activityCapture.stateChanged()
            navigator?.let { refreshNativeReadiumMarks(it) }
            val chapter = nativeChapter
            if (chapter != null) {
                // Navigate to the same chapter, not a false CFI derived from
                // TextView offsets (the DOM is different after sanitization).
                val link = publication?.readingOrder?.getOrNull(nativeIndex)
                if (link != null) {
                    invalidateReadingViewport()
                    val fraction = visibleNativeOffset().toDouble() / chapter.text.length.coerceAtLeast(1)
                    val place = publication?.locatorFromLink(link)?.copyWithLocations(progression = fraction)
                    if (place != null) goInReadium(place) else goInReadium(link)
                }
            }
        }
    }

    private fun toggleSpeech() {
        if (speech.active()) { speech.stop(); return }
        if (publication == null) { toast("El libro todavía se está preparando."); return }
        if (!nativeMode) {
            // The native text is read aloud; avoid pretending the Readium DOM
            // can provide an exact spoken passage without extraction.
            pendingSpeechStart = true
            setNativeMode(true)
            return
        }
        val chapter = nativeChapter
        if (chapter == null) {
            pendingSpeechStart = true
            showNativeChapter(nativeIndex)
            return
        }
        // From the first line on screen, not from the start of the chapter.
        speak(chapter, visibleNativeOffset())
    }

    private fun speak(chapter: NativeEpubText.Chapter, from: Int) {
        speakingSection = nativeSection
        spoken.follow(nativeText)
        speech.toggle(this, chapter.text, from, publication?.metadata?.languages?.firstOrNull(), speechListener)
    }

    /** The voice runs into the next chapter like the page does; the text is usually there already. */
    private fun speakNextChapter() {
        val from = (speakingSection?.index ?: nativeIndex) + 1
        if (!nativeMode || publication == null) { speech.stop(); return }
        nativeTurning?.cancel()
        nativeTurning = lifecycleScope.launch {
            val next = nativeNeighbour(from, 1, startsOnly = false)
            if (!speech.active()) return@launch
            if (next == null) { speech.stop(); return@launch }
            val section = column.sections.firstOrNull { it.index == next }
            val chapter = section?.chapter
            if (section != null && chapter != null && !nativeRestoring) {
                speakingSection = section
                spoken.follow(section.text)
                speech.continueWith(chapter.text)
            } else {
                advanceSpeech = true
                showNativeChapter(next)
            }
        }
    }

    private fun currentPoint(): ReadingPoint? = when {
        publication == null || nativeRestoring -> null
        nativeMode -> nativeChapter?.let { ReadingPoint(true, nativeIndex, visibleNativeOffset(), null) }
        else -> latest?.let { ReadingPoint(false, 0, 0, it) }
    }

    private fun goTo(point: ReadingPoint) {
        if (point.native) {
            if (!nativeMode) setNativeMode(true)
            showNativeChapter(point.chapter, point.offset)
        } else {
            if (nativeMode) setNativeMode(false)
            setControlsHidden(true)
            readiumNavigationArmed = true
            invalidateReadingViewport()
            point.locator?.let { goInReadium(it) }
        }
    }

    /** Volume keys turn the page when the reader has asked for it; never while a voice is speaking. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val direction = volumeTurn(keyCode) ?: return super.onKeyDown(keyCode, event)
        if (!controlsHidden) setControlsHidden(true)
        else if (nativeMode) turnNativePage(direction)
        else {
            readiumNavigationArmed = true
            returnChip.turned()
            if (readiumFlow.usable()) readiumFlow.turnPage(direction)
            else if (direction > 0) navigator?.goForward() else navigator?.goBackward()
        }
        return true
    }

    /** The release belongs to the same key press: otherwise the phone still shows its volume bar. */
    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent?): Boolean =
        volumeTurn(keyCode) != null || super.onKeyUp(keyCode, event)

    private fun volumeTurn(keyCode: Int): Int? = when {
        !look.volumeKeys || publication == null || speech.active() -> null
        keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> 1
        keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP -> -1
        else -> null
    }

    /**
     * Paint only verified native notes in the CURRENT XHTML resource, without
     * fabricating a Readium CFI from a TextView position. Unique DOM matches
     * can be highlighted by CSS; ambiguous ones remain in "Notas".
     */
    private fun refreshNativeReadiumMarks(fragment: EpubNavigatorFragment) {
        if (nativeMode) return
        val href = latest?.href?.toString() ?: return
        val notes = ReadiumNativeNoteBridge.notesForHref(annotations, href)
        val key = href + "|" + notes.joinToString("|") { it.id + ":" + it.updatedAt }
        if (key == lastNativeReadiumKey) return
        lastNativeReadiumKey = key
        nativeReadiumRefresh?.cancel()
        nativeReadiumRefresh = lifecycleScope.launch {
            delay(180)
            if (!nativeMode && latest?.href?.toString() == href &&
                !isFinishing && !isDestroyed) {
                runCatching {
                    fragment.evaluateJavascript(ReadiumNativeNoteBridge.decorateScript(notes))
                }
            }
        }
    }

    /**
     * One screen forwards or backwards, running from one chapter into the next. Only when the
     * neighbour is not prepared yet is it opened, the previous one at its last screen.
     */
    private fun turnNativePage(direction: Int) {
        if (nativeChapter == null || nativeRestoring || direction == 0) return
        returnChip.turned()
        if (nativeScroll.pageBy(direction)) return
        if (direction < 0) openNativeNeighbour(column.first.index - 1, -1, startsOnly = false, fraction = 1.0)
        else openNativeNeighbour(column.last.index + 1, 1, startsOnly = false)
    }

    /** A sideways swipe: the start of the next or of the previous chapter, from any point of this one. */
    private fun turnNativeChapter(direction: Int) {
        val chapter = nativeChapter
        if (chapter == null || nativeRestoring || direction == 0) return
        // Leaving a chapter half read may be an accident: offer the way back. At its edge it is reading on.
        val atEdge = if (direction > 0) column.textBottom(nativeSection) <= nativeScroll.scrollY + nativeScroll.height
            else nativeScroll.scrollY <= column.textTop(nativeSection)
        if (atEdge) returnChip.turned() else returnChip.jumped()
        // Some books keep several chapters in one file: its own contents entries come first.
        val starts = chapterStarts(nativeSection.entries)
        // Above its first line, on the separator, the reader is already in the chapter that begins.
        val current = starts.indexOfLast { it == 0 || column.lineTop(nativeSection, it) <= nativeScroll.scrollY }
        val inside = starts.getOrNull(current + direction)
        if (inside != null) showNativeChapter(nativeIndex, inside)
        else openNativeNeighbour(nativeIndex + direction, direction, startsOnly = true)
    }

    /** Where the chapters of a file start: its contents entries of the highest level there. */
    private fun chapterStarts(entries: List<ContentsPlace>): List<Int> {
        val level = entries.minOfOrNull { it.depth } ?: return emptyList()
        return entries.filter { it.depth == level }
            .map { if (it.offset <= ChapterBreak.LEADING) 0 else it.offset }.distinct()
    }

    private fun openNativeNeighbour(from: Int, direction: Int, startsOnly: Boolean, fraction: Double? = null) {
        nativeTurning?.cancel()
        nativeTurning = lifecycleScope.launch {
            val target = nativeNeighbour(from, direction, startsOnly) ?: return@launch
            if (!nativeMode || nativeRestoring) return@launch
            // In a file with several chapters: forwards its first one, backwards its last one.
            val chapter = chapterAt(target)
            val entries = chapter.takeIf { startsOnly }?.let(::sectionsOf).orEmpty()
            val offset = when {
                direction < 0 -> chapterStarts(entries).lastOrNull()
                chapterTitle(target, chapter, entries) != null -> 0
                else -> chapterStarts(entries).firstOrNull()
            } ?: 0
            showNativeChapter(target, offset, restoreFraction = fraction)
        }
    }

    /**
     * The nearest file with text from [from] on, in that direction. With [startsOnly], the nearest
     * one where a chapter begins: a chapter split into several files is a single step.
     */
    private suspend fun nativeNeighbour(from: Int, direction: Int, startsOnly: Boolean): Int? {
        val size = publication?.readingOrder?.size ?: return null
        var nearest: Int? = null
        var at = from
        repeat(MAX_NEIGHBOUR_FILES) {
            if (at !in 0 until size) return nearest
            val chapter = chapterAt(at)
            if (chapter != null) {
                val entries = sectionsOf(chapter)
                if (!startsOnly || at == 0 || entries.isNotEmpty() || chapterTitle(at, chapter, entries) != null) return at
                if (nearest == null) nearest = at
            }
            at += direction
        }
        return nearest
    }

    /** The text of that file, or null when it has none to show here. */
    private suspend fun chapterAt(index: Int): NativeEpubText.Chapter? {
        if (index in textless) return null
        val pub = publication ?: return null
        val link = pub.readingOrder.getOrNull(index) ?: return null
        return try { NativeEpubText.load(pub, link) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { textless += index; null }
    }

    private fun chapterTitle(index: Int, chapter: NativeEpubText.Chapter?, entries: List<ContentsPlace>): String? =
        ChapterBreak.title(entries.map { it.offset to it.title }, contentsEntries.isNotEmpty(),
            chapter?.headings?.firstOrNull()?.let { it.start to chapter.text.substring(it.start, it.end) }, index)

    /** Everything that depends on the chapter, not on where it is in the column. */
    private fun fill(section: NativeSection, index: Int, chapter: NativeEpubText.Chapter?) {
        section.index = index
        section.chapter = chapter
        section.entries = if (chapter != null) sectionsOf(chapter) else {
            val resource = publication?.readingOrder?.getOrNull(index)?.url()?.toString()?.substringBefore('#')
            contentsEntries.filter { it.href.substringBefore('#') == resource }
                .map { ContentsPlace(0, it.title, it.depth) }
        }
        section.separator.show(if (index == 0) null
            // Without text there is nothing to call «Parte n» after: only its own contents entry.
            else if (chapter == null) section.entries.firstOrNull()?.title
            else chapterTitle(index, chapter, section.entries))
        if (chapter == null) section.text.setText(R.string.reader_plate) else paintNativeMarks(section)
        styleNative(section)
    }

    /** A chapter ready to join the column. */
    private suspend fun prepareSection(index: Int): NativeSection {
        val chapter = chapterAt(index)
        val section = NativeSection(TextView(this))
        if (chapter != null) attachNativeSelection(section)
        fill(section, index, chapter)
        return section
    }

    private fun join(section: NativeSection, below: Boolean) {
        if (below) column.append(section) else column.prepend(section)
        // The padding of a chapter depends on whether the next file goes on with it.
        column.sections.forEach(::styleNative)
    }

    /**
     * Keeps a couple of screens ready below and above the reader, one file at a time, and lets go
     * of what is far behind. What goes above waits until nothing moves.
     */
    private fun extendNativeColumn() {
        val size = publication?.readingOrder?.size ?: return
        if (!nativeMode || nativeRestoring || nativeChapter == null || nativeExtending?.isActive == true ||
            !column.laidOut) return
        fun mayGrowAbove() = nativeScroll.still && !nativeSelectionActive
        val below = column.last.index + 1 < size && column.shortBelow()
        val above = column.first.index > 0 && column.shortAbove() && mayGrowAbove()
        if (!below && !above) {
            if (mayGrowAbove() && !speech.active()) column.trim(nativeSection)
            return
        }
        val generation = nativeGeneration
        nativeExtending = lifecycleScope.launch {
            val section = prepareSection(if (below) column.last.index + 1 else column.first.index - 1)
            if (generation != nativeGeneration || !nativeMode || nativeRestoring) return@launch
            // Reading went on meanwhile: the chapter is remembered and joins at the next pause.
            if (!below && !mayGrowAbove()) return@launch
            nativeScroll.clearCursors()
            join(section, below)
            nativeScroll.settleSoon()
        }
    }

    private fun showReadingSurface() {
        webFrame.visibility = if (nativeMode) View.GONE else View.VISIBLE
        nativeScroll.visibility = if (nativeMode) View.VISIBLE else View.GONE
        chapterSeek.visibility = if (nativeMode) View.VISIBLE else View.GONE
    }

    private fun showNativeChapter(index: Int, requestedOffset: Int = 0, found: Locator? = null,
                                  anchor: String? = null, restoreFraction: Double? = null, recordPosition: Boolean = true) {
        val pub = publication ?: return
        val link = pub.readingOrder.getOrNull(index) ?: return
        invalidateReadingViewport()
        if (speech.active() && !advanceSpeech) speech.stop()
        nativeLoading?.cancel()
        nativeExtending?.cancel()
        nativeSave?.cancel()
        val generation = ++nativeGeneration
        // A chapter always opens on the full screen, its first lines uncovered.
        setControlsHidden(true)
        nativeFontReflowOffset = null
        val visible = nativeMode && !nativeRestoring && nativeScroll.isShown && loading.visibility != View.VISIBLE
        nativeRestoring = true
        nativeMoved = false

        fun offsetIn(chapter: NativeEpubText.Chapter, match: Int?) =
            (match ?: anchor?.let(chapter::anchorOffset) ?: restoreFraction?.takeIf { it.isFinite() }?.let {
                (it.coerceIn(0.0, 1.0) * chapter.text.length).toInt()
            } ?: requestedOffset).coerceIn(0, chapter.text.length)
        fun matchIn(chapter: NativeEpubText.Chapter) = found?.text?.let {
            EpubSearchMatch.offset(chapter.text, it.highlight.orEmpty(), it.before, it.after)
        }
        fun scrollFor(section: NativeSection, offset: Int, match: Int?): Int {
            val line = column.lineTop(section, offset)
            return when {
                // A search result needs the lines before it to be understood.
                match != null -> line - nativeScroll.height / 4
                // The end of a chapter is its last screen, not its last line.
                (restoreFraction ?: 0.0) >= 1.0 -> minOf(line, maxOf(column.textTop(section),
                    nativeScroll.topInContent(section.text) + section.text.height - nativeScroll.height))
                else -> line
            }.coerceAtLeast(0)
        }
        fun reveal(section: NativeSection, chapter: NativeEpubText.Chapter, offset: Int, match: Int?) {
            nativeScroll.clearCursors()
            nativeScroll.scrollTo(0, scrollFor(section, offset, match))
            activate(section)
            // The first visible frame already contains the target line.
            showReadingSurface()
            loading.visibility = View.GONE
            nativeRestoring = false
            nativeRestoreTarget = null
            clearNativeTopBar()
            activityCapture.stateChanged()
            nativeMoved = recordPosition
            updateNativeProgress()
            if (match != null) flashMatch(match, found?.text?.highlight.orEmpty().length)
            if (recordPosition) scheduleNativeSave()
            if (advanceSpeech) {
                advanceSpeech = false
                speakingSection = section
                spoken.follow(section.text)
                speech.continueWith(chapter.text)
            } else if (pendingSpeechStart) {
                pendingSpeechStart = false
                speak(chapter, offset)
            }
            nativeScroll.settleSoon()
        }

        // Already in the column, a jump is only a scroll; unless its end would leave it half way.
        val present = column.sections.firstOrNull { it.index == index }.takeIf { visible && column.laidOut }
        present?.chapter?.let { chapter ->
            val match = matchIn(chapter)
            val offset = offsetIn(chapter, match)
            if (scrollFor(present, offset, match) <= nativeScroll.maxScroll) {
                reveal(present, chapter, offset, match)
                return
            }
        }
        // INVISIBLE retains measurement/layout; GONE would prevent positioning.
        // The opaque loading surface stays above both engines until layout is ready.
        nativeScroll.visibility = View.INVISIBLE
        webFrame.visibility = View.INVISIBLE
        loading.visibility = View.VISIBLE
        loading.text = "Preparando el texto adaptable…"
        activityCapture.stateChanged()
        nativeLoading = lifecycleScope.launch {
            try {
                val chapter = NativeEpubText.load(pub, link)
                if (!isActive || generation != nativeGeneration || !nativeMode) return@launch
                val section = nativeSection
                column.keepOnly(section)
                nativeSelectionActive = false
                fill(section, index, chapter)
                activate(section)
                val match = matchIn(chapter)
                val offset = offsetIn(chapter, match)
                awaitNativeLayout()
                // Near the end of a chapter the rest of the screen belongs to the next one: without
                // it the line could not reach the top, and a short chapter would open half way.
                var next = index + 1
                while (generation == nativeGeneration && next < pub.readingOrder.size &&
                    next - index <= MAX_FILES_TO_FILL && scrollFor(section, offset, match) > nativeScroll.maxScroll) {
                    join(prepareSection(next++), below = true)
                    awaitNativeLayout()
                }
                if (generation != nativeGeneration || !nativeMode || isDestroyed) return@launch
                reveal(section, chapter, offset, match)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation != nativeGeneration) return@launch
                nativeRestoring = false
                advanceSpeech = false
                pendingSpeechStart = false
                speech.stop()
                // A chapter consisting only of images/complex content must
                // remain viewable in Readium without mutating the EPUB.
                nativeMode = false
                preferences.edit().putBoolean("native_selection", false).apply()
                showReadingSurface()
                loading.visibility = View.GONE
                activityCapture.stateChanged()
                invalidateReadingViewport()
                goInReadium(link)
                toast("Este capítulo solo se puede ver con su diseño original.")
            }
        }
    }

    /** Waits for the layout of what the column holds NOW, while the loading surface covers it. */
    private suspend fun awaitNativeLayout() = suspendCancellableCoroutine<Unit> { waiting ->
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (waiting.isActive && !column.laidOut) {
                    // Still waiting: the visible loading surface keeps frames coming.
                    loading.postInvalidateOnAnimation()
                    return true
                }
                nativeScroll.viewTreeObserver.removeOnPreDrawListener(this)
                if (waiting.isActive) waiting.resume(Unit)
                return true
            }
        }
        nativeScroll.viewTreeObserver.addOnPreDrawListener(listener)
        // A chapter as tall as the previous one needs no new layout, and a
        // TextView invalidated under the INVISIBLE scroll cannot schedule a
        // frame (nor can the scroll itself): without this the listener was
        // never called and the loading surface stayed forever.
        nativeText.requestLayout()
        loading.invalidate()
    }

    /** Contents entries, in order, with their own title; empty when the book has none. */
    private val contentsEntries by lazy {
        val entries = mutableListOf<ContentsEntry>()
        fun add(links: List<Link>, depth: Int) {
            if (depth > 20) return
            for (link in links) {
                if (entries.size >= 2000) return
                link.title?.trim()?.takeIf(String::isNotEmpty)
                    ?.let { entries += ContentsEntry(link.url().toString(), it, depth) }
                add(link.children, depth + 1)
            }
        }
        publication?.tableOfContents?.let { add(it, 0) }
        entries.toList()
    }

    private fun sectionsOf(chapter: NativeEpubText.Chapter): List<ContentsPlace> {
        val resource = chapter.href.substringBefore('#')
        return contentsEntries.filter { it.href.substringBefore('#') == resource }
            .map { ContentsPlace(chapter.anchorOffset(it.href) ?: 0, it.title, it.depth) }.sortedBy { it.offset }
    }

    /** The found words stay marked for a few seconds: on a full page they were hard to spot. */
    private fun flashMatch(start: Int, length: Int) {
        val shown = nativeText.text as? android.text.Spannable ?: return
        if (length <= 0 || start + length > shown.length) return
        val mark = BackgroundColorSpan(ReaderPalette.at(themeIndex).accent and 0x00ffffff or 0x80000000.toInt())
        shown.setSpan(mark, start, start + length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        nativeText.postDelayed({ shown.removeSpan(mark) }, MATCH_SHOWN_MS)
    }

    private fun flashReadiumMatch(match: Locator) {
        val fragment = navigator ?: return
        lifecycleScope.launch {
            fragment.applyDecorations(listOf(Decoration("search-match", match,
                Decoration.Style.Highlight(tint = ReaderPalette.at(themeIndex).accent))), "search")
            delay(MATCH_SHOWN_MS)
            fragment.applyDecorations(emptyList(), "search")
        }
    }

    private fun nativeProgress(offset: Int, section: NativeSection = nativeSection): Double {
        val size = publication?.readingOrder?.size ?: return 0.0
        if (size == 0) return 0.0
        val length = section.chapter?.text?.length ?: 0
        return ((section.index + if (length > 0) offset.coerceIn(0, length).toDouble() / length
            else 0.0) / size).coerceIn(0.0, 1.0)
    }

    private fun nativeLocator(offset: Int, quote: String, section: NativeSection = nativeSection): String? {
        val chapter = section.chapter ?: return null
        if (offset !in 0..chapter.text.length ||
            offset + quote.length > chapter.text.length ||
            (quote.isNotEmpty() && !chapter.text.regionMatches(offset, quote, 0, quote.length))
        ) return null
        return NativeEpubAnchors.locator(chapter.href, chapter.title,
            offset, chapter.text.length, nativeProgress(offset, section), quote)
    }

    private fun visibleNativeOffset(): Int {
        val chapter = nativeChapter ?: return 0
        return column.offsetAtTop(nativeSection).coerceIn(0, chapter.text.length)
    }

    private fun updateNativeProgress() {
        val chapter = nativeChapter ?: return
        val indexLabel = "${nativeIndex + 1}/${publication?.readingOrder?.size ?: 1}"
        val at = visibleNativeOffset()
        val percent = (nativeProgress(at) * 100).toInt()
        sectionLabel.text = (nativeSection.entries.lastOrNull { it.offset <= at }?.title ?: chapter.title).take(120)
        sectionLabel.visibility = View.VISIBLE
        positionLabel.text = "$percent % · $indexLabel · quedan ${ReadingTimeLeft.label(chapter.text.length - at)}"
        positionLabel.contentDescription = "$percent % del libro, capítulo $indexLabel, " +
            "quedan ${ReadingTimeLeft.label(chapter.text.length - at)} de este capítulo"
        if (!seeking) {
            val range = nativeScrollRange()
            val inside = nativeScroll.scrollY - nativeScroll.topInContent(nativeText)
            chapterSeek.progress = if (range > 0) (inside * 1000L / range).toInt().coerceIn(0, 1000) else 0
        }
    }

    private fun nativeScrollRange(): Int =
        (nativeText.height - (nativeScroll.height - nativeScroll.paddingTop - nativeScroll.paddingBottom))
            .coerceAtLeast(0)

    /** The bar moves inside the current chapter, always landing on the top of a line. */
    private fun seekNativeChapter(fraction: Float) {
        if (!nativeMode || nativeChapter == null || nativeRestoring || nativeScrollRange() == 0) return
        val layout = nativeText.layout ?: return
        val padTop = nativeText.totalPaddingTop
        val wanted = (fraction.coerceIn(0f, 1f) * nativeScrollRange()).toInt()
        val line = layout.getLineForVertical((wanted - padTop).coerceAtLeast(0))
        // As in a page turn: a cursor left by an earlier tap would be scrolled back into view.
        (nativeText.text as? android.text.Spannable)?.let(android.text.Selection::removeSelection)
        nativeScroll.scrollTo(0, nativeScroll.topInContent(nativeText) +
            if (wanted <= padTop) minOf(padTop, nativeScrollRange()) else layout.getLineTop(line) + padTop)
    }

    private fun scheduleNativeSave() {
        nativeSave?.cancel()
        nativeSave = lifecycleScope.launch {
            delay(850)
            if (!nativeRestoring) saveNativePosition(visibleNativeOffset())
        }
    }

    private fun saveNativePosition(offset: Int, publishExit: Boolean = false) {
        val locator = nativeLocator(offset, "") ?: return
        val progress = nativeProgress(offset).toFloat()
        val id = bookId
        val changed = lastQueuedLocator != locator
        if (changed) lastQueuedLocator = locator
        val revision = if (changed) ++positionWriteRevision else positionWriteRevision
        saves.launch {
            try {
                saveMutex.withLock {
                    if (changed && revision == positionWriteRevision) repository.savePosition(id, locator, progress)
                }
            }
            catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (revision == positionWriteRevision) lastQueuedLocator = null
                    toast("No se pudo guardar la posición.")
                }
            }
        }
    }

    private fun nativeMarkRange(
        note: AnnotationEntity, chapter: NativeEpubText.Chapter
    ): IntRange? = NativeEpubAnchors.validatedRange(
        note.locator, note.quote, chapter.href, chapter.text
    ) ?: NativeEpubAnchors.uniqueLegacyReadiumRange(
        note.locator, note.quote, chapter.href, chapter.text
    )

    private fun paintNativeMarks() = column.sections.forEach(::paintNativeMarks)

    private fun paintNativeMarks(section: NativeSection) {
        val chapter = section.chapter ?: return
        val text = SpannableString(chapter.text)
        // Titles look like titles. Spans only: the characters and their offsets do not change,
        // so marks, saved positions and search results fall exactly where they did.
        for (heading in chapter.headings) {
            if (heading.start < 0 || heading.end > text.length || heading.start >= heading.end) continue
            text.setSpan(android.text.style.RelativeSizeSpan(if (heading.level <= 2) 1.3f else 1.15f),
                heading.start, heading.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(android.text.style.StyleSpan(Typeface.BOLD),
                heading.start, heading.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (note in annotations) {
            val range = nativeMarkRange(note, chapter) ?: continue
            if (note.kind == "HIGHLIGHT") {
                // The thin line alone was almost invisible: a soft wash, lighter than a note's.
                text.setSpan(BackgroundColorSpan(ReaderPalette.at(themeIndex).highlight), range.first,
                    range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(UnderlineSpan(), range.first, range.last + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (note.kind == "NOTE") {
                text.setSpan(BackgroundColorSpan(0x66B59B62), range.first,
                    range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(UnderlineSpan(), range.first, range.last + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else continue
            // Same precise validated range as the visible underline.
            text.setSpan(AnnotationHitSpan(note.id), range.first,
                range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        section.text.setText(text, TextView.BufferType.SPANNABLE)
        // setText leaves the cursor at offset 0 and TextView's next pre-draw scrolls it into
        // view: saving an underline sent the reader back to the start of the chapter.
        (section.text.text as? android.text.Spannable)?.let(android.text.Selection::removeSelection)
    }

    private fun showSavedTextMark(note: AnnotationEntity) {
        // Readium reports one activated decoration. Include other notes on
        // the exact same DOM locator so a second annotation is not hidden.
        // Avoid searching by quote alone: the same words can occur elsewhere.
        val overlapping = annotations.filter {
            it.kind in setOf("NOTE", "HIGHLIGHT") &&
                it.locator == note.locator && it.quote == note.quote
        }
        SavedAnnotationSheet.show(this, repository, overlapping.ifEmpty { listOf(note) })
    }

    private fun saveBookmark(locator: String) {
        lifecycleScope.launch {
            val saved = try {
                com.javierrb35.bibliotecaia.data.ReadingRepository(this@EpubReaderActivity)
                    .addAnnotation(bookId, locator, "", "", "BOOKMARK")
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { false }
            android.widget.Toast.makeText(this@EpubReaderActivity,
                if (saved) "Marcador guardado. Está en «Notas»." else "No se pudo guardar el marcador.",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun button(label: String, action: () -> Unit) = MaterialButton(this, null,
        com.google.android.material.R.attr.borderlessButtonStyle).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        minWidth = 40.dp
        minimumWidth = 40.dp
        minHeight = 48.dp
        insetTop = 0
        insetBottom = 0
        setPadding(12.dp, 0, 12.dp, 0)
        cornerRadius = 12.dp
        backgroundTintList = ColorStateList.valueOf(getColor(R.color.bia_surface_high))
        setTextColor(getColor(R.color.bia_accent))
        strokeWidth = 1.dp
        strokeColor = ColorStateList.valueOf(getColor(R.color.bia_outline))
        setOnClickListener { action() }
    }

    /**
     * The controls float over a reading surface that always fills the screen, so showing or
     * hiding them never re-lays out the text, scrolls it or changes the saved position.
     */
    private fun setControlsHidden(hidden: Boolean) {
        if (!::footer.isInitialized) return
        controlsHidden = hidden
        val visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        controls.visibility = visibility
        footer.visibility = visibility
        chapterSeek.visibility = if (nativeMode) View.VISIBLE else View.GONE
        returnChip.controlsShown(!hidden, footer.height)
        clearNativeTopBar()
    }

    private fun toggleReadingControls() = setControlsHidden(!controlsHidden)

    /** The first few times, say how to bring the controls back. */
    private fun hintFullScreen() {
        val shown = preferences.getInt("fullscreen_hint", 0)
        if (shown >= 3) return
        preferences.edit().putInt("fullscreen_hint", shown + 1).apply()
        toast("Toca el centro de la pantalla para mostrar u ocultar los controles.")
    }

    private val readiumFlowHost = object : ReadiumFlow.Host {
        // Pages drawn by the publisher as pictures have nothing to run into each other.
        private val fixed by lazy { publication?.metadata?.presentation?.layout == EpubLayout.FIXED }
        override val active get() = !nativeMode && scroll && navigator != null && !fixed
        override val selecting get() = readiumSelectionActive
        override fun publicationView(): View? = navigator?.view?.let { navigator?.publicationView }
        override fun title(index: Int) = readiumTitle(index)
        override fun settled(top: Int) = learnReadiumTitles(top)
    }

    /** What the separator before each file says, once its text has been looked at. */
    private val readiumTitles = HashMap<Int, String?>()
    private var readiumTitling: Job? = null

    private fun contentsOf(index: Int): List<ContentsEntry> {
        val resource = publication?.readingOrder?.getOrNull(index)?.url()?.toString()?.substringBefore('#')
        return contentsEntries.filter { it.href.substringBefore('#') == resource }
    }

    private fun readiumTitle(index: Int): String? = when (index) {
        0 -> null
        in readiumTitles -> readiumTitles[index]
        // Until then, the contents of the book tell it nearly always.
        else -> contentsOf(index).firstOrNull()?.title?.trim()?.ifEmpty { null }
    }

    private suspend fun learnReadiumTitle(index: Int) {
        if (index in readiumTitles || index !in 1 until (publication?.readingOrder?.size ?: 0)) return
        val chapter = chapterAt(index)
        readiumTitles[index] = if (chapter != null) chapterTitle(index, chapter, sectionsOf(chapter))
            else contentsOf(index).firstOrNull()?.title
    }

    private fun learnReadiumTitles(top: Int) {
        readiumTitling?.cancel()
        readiumTitling = lifecycleScope.launch {
            for (index in intArrayOf(top + 1, top, top + 2, top - 1)) learnReadiumTitle(index)
            readiumFlow.titlesChanged()
        }
    }

    /** Every jump leaves a single chapter on screen first. */
    private fun goInReadium(place: Locator) {
        readiumFlow.reset()
        navigator?.go(place)
    }

    private fun goInReadium(place: Link) {
        readiumFlow.reset()
        navigator?.go(place)
    }

    /** A sideways swipe: the next or the previous chapter, passing over the files that go on with this one. */
    private fun navigateByHorizontalSwipe(direction: Int) {
        if (direction !in -1..1 || direction == 0 || nativeMode || !scroll) return
        val pub = publication ?: return
        val usable = readiumFlow.usable()
        val here = if (usable) readiumFlow.top
            else EpubChapterNavigation.chapterIndex(pub.readingOrder.map { it.url().toString() },
                latest?.href?.toString()) ?: return
        val nearest = (here + direction).takeIf { it in pub.readingOrder.indices } ?: return
        if (if (direction > 0) readiumFlow.atEnd else readiumFlow.atStart) returnChip.turned() else returnChip.jumped()
        nativeTurning?.cancel()
        nativeTurning = lifecycleScope.launch {
            var target = nearest
            repeat(MAX_NEIGHBOUR_FILES) {
                learnReadiumTitle(target)
                if (target == 0 || readiumTitle(target) != null) return@repeat
                val next = target + direction
                if (next in pub.readingOrder.indices) target = next
            }
            if (target != 0 && readiumTitle(target) == null) target = nearest
            if (nativeMode) return@launch
            invalidateReadingViewport()
            readiumNavigationArmed = true
            goInReadium(pub.readingOrder[target])
        }
    }

    /**
     * Dispatch-level observation sees WebView gestures without consuming native text selection.
     * In vertical scrolling the axis is locked: up and down moves the whole book through
     * [ReadiumFlow], sideways changes chapter. Taps, long presses and selections stay in the page.
     */
    private inner class ReadiumTouchFrame(context: Context) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val horizontal = HorizontalSwipeGesture(
            slop, maxOf(72f * resources.displayMetrics.density, resources.displayMetrics.widthPixels * .17f)
        )
        private val detector = GestureDetector(context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onLongPress(e: MotionEvent) {
                    held = true
                    if (!nativeMode) showReadiumMarkedLongPress(e.x, e.y)
                }
            })
        /** A sideways swipe. */
        private var captured = false
        /** Up and down, moved by [readiumFlow]. */
        private var dragging = false
        /** The page has not been told about this touch: it stopped a movement or fell on a separator. */
        private var kept = false
        private var separatorTap = false
        /** After a long press the finger is choosing text. */
        private var held = false
        private var firstDownX = 0f
        private var firstDownY = 0f

        private fun takeFromPage(event: MotionEvent) {
            if (kept) return
            kept = true
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            try {
                detector.onTouchEvent(cancel)
                super.dispatchTouchEvent(cancel)
            } finally { cancel.recycle() }
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (nativeMode || readiumSelectionActive) {
                activityCapture.navigationGesture(false)
                horizontal.cancel()
                readiumFlow.release()
                dragging = false
                captured = false
                kept = false
                return super.dispatchTouchEvent(event)
            }
            if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1 &&
                (kotlin.math.abs(event.x - firstDownX) > slop || kotlin.math.abs(event.y - firstDownY) > slop)) {
                readiumNavigationArmed = true
                activityCapture.movement()
            }
            if (dragging) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_UP -> { readiumFlow.endDrag(event, false); dragging = false; horizontal.cancel() }
                    MotionEvent.ACTION_CANCEL -> { readiumFlow.endDrag(event, true); dragging = false; horizontal.cancel() }
                    else -> readiumFlow.drag(event)
                }
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activityCapture.navigationGesture(false)
                    horizontal.down(event.x, event.y)
                    firstDownX = event.x
                    firstDownY = event.y
                    captured = false
                    held = false
                    val stopped = readiumFlow.down()
                    separatorTap = !stopped && readiumFlow.onSeparator(event.y)
                    kept = stopped || separatorTap
                    if (!kept) readiumFlow.touchedAt(event.y)
                }
                MotionEvent.ACTION_MOVE -> if (scroll) {
                    if (captured || !held && horizontal.move(event.x, event.y, event.pointerCount)) {
                        if (!captured) {
                            captured = true
                            activityCapture.navigationGesture(true)
                            takeFromPage(event)
                        }
                        return true
                    }
                    if (!held && horizontal.isVerticalLocked() && readiumFlow.usable()) {
                        takeFromPage(event)
                        dragging = true
                        readiumFlow.startDrag(event)
                        return true
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                    activityCapture.navigationGesture(false)
                    horizontal.cancel()
                }
                MotionEvent.ACTION_CANCEL -> {
                    activityCapture.navigationGesture(false)
                    horizontal.cancel()
                    readiumFlow.release()
                }
                MotionEvent.ACTION_UP -> {
                    readiumFlow.release()
                    if (scroll && captured) {
                        val turn = horizontal.up(event.x, event.y, event.pointerCount)
                        captured = false
                        activityCapture.navigationGesture(false)
                        if (turn != 0) navigateByHorizontalSwipe(turn)
                        return true
                    }
                    if (separatorTap) toggleReadingControls()
                }
            }
            if (kept) return true
            detector.onTouchEvent(event)
            // Readium 3.0.3 lacks disablePageTurnsWhileScrolling: never let a diagonal scroll
            // masquerade as a horizontal chapter swipe in the inner WebView.
            if (scroll && horizontal.isVerticalLocked() &&
                event.actionMasked in setOf(MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                val vertical = MotionEvent.obtain(event)
                vertical.offsetLocation(firstDownX - event.x, 0f)
                return try { super.dispatchTouchEvent(vertical) }
                    finally { vertical.recycle() }
            }
            return super.dispatchTouchEvent(event)
        }
    }

    private fun showReadiumMarkedLongPress(x: Float, y: Float) {
        val fragment = navigator ?: return
        val marked = annotations.filter {
            it.deletedAt == null && it.kind in setOf("NOTE", "HIGHLIGHT")
        }
        if (marked.isEmpty()) return // Unmarked text keeps WebView selection.
        val origin = IntArray(2)
        val target = IntArray(2)
        webFrame.getLocationOnScreen(origin)
        (readiumFlow.touchedAt(y) ?: fragment.publicationView).getLocationOnScreen(target)
        val hitX = x + origin[0] - target[0]
        val hitY = y + origin[1] - target[1]
        showReadiumMarkedAt(hitX, hitY, toggleIfMiss = false)
    }

    private var readiumHitRequest = 0L
    private fun showReadiumMarkedAt(hitX: Float, hitY: Float, toggleIfMiss: Boolean) {
        val fragment = navigator ?: return
        val marked = annotations.filter {
            it.deletedAt == null && it.kind in setOf("NOTE", "HIGHLIGHT")
        }
        if (marked.isEmpty()) {
            if (toggleIfMiss && !nativeMode && !readiumSelectionActive) toggleReadingControls()
            return
        }
        val request = ++readiumHitRequest
        val href = latest?.href?.toString()
        lifecycleScope.launch {
            val candidates = marked.map { it.id }.toSet()
            val actualId = runCatching {
                ReadiumMarkedTap.verifiedId(
                    fragment.evaluateJavascript(ReadiumMarkedTap.hitTestScript(hitX, hitY)),
                    candidates
                )
            }.getOrNull()
            val nativeNotes = ReadiumNativeNoteBridge.notesForHref(
                marked, latest?.href?.toString())
            val nativeId = if (actualId == null && nativeNotes.isNotEmpty())
                runCatching {
                    ReadiumMarkedTap.verifiedId(
                        fragment.evaluateJavascript(
                            ReadiumNativeNoteBridge.hitTestScript(hitX, hitY, nativeNotes)),
                        nativeNotes.map { it.id }.toSet()
                    )
                }.getOrNull() else null
            if (request != readiumHitRequest || nativeMode || isFinishing ||
                latest?.href?.toString() != href) return@launch
            val matched = annotations.firstOrNull { it.id == (actualId ?: nativeId) && it.deletedAt == null }
            if (matched != null) showSavedTextMark(matched)
            else if (toggleIfMiss && !readiumSelectionActive) toggleReadingControls()
        }
    }

    private fun palette(): Pair<Int, Int> = ReaderPalette.at(themeIndex).let { it.background to it.foreground }

    private fun readerPreferences(): EpubPreferences {
        val (background, text) = palette()
        return EpubPreferences(backgroundColor = ReaderColor(background), textColor = ReaderColor(text),
            theme = if (themeIndex <= 1) Theme.DARK else if (themeIndex == 2) Theme.SEPIA else Theme.LIGHT,
            fontSize = fontScale.toDouble(), fontFamily = FontFamily(if (look.serif) "Literata" else "sans-serif"),
            publisherStyles = false, lineHeight = look.lineHeight, pageMargins = look.pageMargins, scroll = scroll)
    }

    private fun applyTheme() {
        val (background, text) = palette()
        root.setBackgroundColor(background); loading.setBackgroundColor(background)
        loading.setTextColor(text)
        nativeScroll.setBackgroundColor(background)
        column.sections.forEach(::styleNative)
        val palette = ReaderPalette.at(themeIndex)
        palette.applyChrome(controls)
        palette.applyChrome(footer)
        chapterSeek.progressTintList = ColorStateList.valueOf(palette.accent)
        chapterSeek.thumbTintList = ColorStateList.valueOf(palette.accent)
        actionControls.forEach { it.paint(palette) }
        speechBar.paint(palette)
        returnChip.paint(palette)
        positionLabel.setTextColor(palette.secondary)
        look.applyBrightness(window)
        palette.applySystemBars(window)
        invalidateReadingViewport()
        // Another size or margins: every chapter changes its length.
        readiumFlow.paint(palette)
        readiumFlow.reset()
        navigator?.submitPreferences(readerPreferences())
    }

    /** The page of one chapter. Every setter only asks for layout if it changes something. */
    private fun styleNative(section: NativeSection) {
        val sections = column.sections
        val next = sections.getOrNull(sections.indexOf(section) + 1).takeIf { section in sections }
        // A chapter kept in several files reads as one text: no page margins between them.
        look.applyTo(section.text, topDp = if (section.continues && section.index > 0) 8 else 36,
            bottomDp = if (next != null && next.continues) 0 else 40)
        section.text.setBackgroundColor(palette().first)
        section.text.textSize = 20f * fontScale
        val palette = ReaderPalette.at(themeIndex)
        section.separator.paint(palette)
        if (section.chapter == null && section !== nativeSection) {
            section.text.textSize = 16f
            section.text.gravity = Gravity.CENTER
            section.text.setTextColor(palette.secondary)
        }
    }

    private fun settings() {
        // The first line on screen when the panel opens is the one every change comes back to.
        val anchor = if (nativeMode && !nativeRestoring) visibleNativeOffset() else null
        val layout = if (nativeMode) ReaderSettingsPanel.Action(getString(R.string.reader_layout_original),
                getString(R.string.reader_layout_original_detail)) { setNativeMode(false) }
            else ReaderSettingsPanel.Action(getString(R.string.reader_layout_adaptable),
                getString(R.string.reader_layout_adaptable_detail)) { setNativeMode(true) }
        // Only «Diseño original» has two layouts; the adaptable text always turns by screens.
        val pages = if (nativeMode) null else ReaderSettingsPanel.Action(
            getString(if (scroll) R.string.reader_pages else R.string.reader_scroll),
            getString(if (scroll) R.string.reader_pages_detail else R.string.reader_scroll_detail)) {
            scroll = !scroll
            preferences.edit().putBoolean("scroll", scroll).apply()
            applyTheme()
        }
        ReaderSettingsPanel.show(this, object : ReaderSettingsPanel.Host {
            override fun fontPercent() = kotlin.math.round(fontScale * 100).toInt()
            override fun stepFont(larger: Boolean) {
                val next = (fontScale + if (larger) .1f else -.1f).coerceIn(.75f, 2f)
                if (next == fontScale) return
                holdNativePoint(anchor)
                fontScale = next
                preferences.edit().putFloat("font", fontScale).apply()
                applyTheme()
            }
            override fun lookChanged(relayout: Boolean) {
                val old = look
                look = ReaderLook.read(this@EpubReaderActivity)
                if (look == old) return
                if (look.copy(brightness = old.brightness, volumeKeys = old.volumeKeys) == old) {
                    look.applyBrightness(window)
                    return
                }
                if (relayout) holdNativePoint(anchor)
                applyTheme()
                // The wash of the underlined passages belongs to the theme.
                if (look.theme != old.theme && nativeMode && nativeChapter != null && !nativeRestoring) {
                    holdNativePoint(anchor)
                    paintNativeMarks()
                }
            }
        }, listOfNotNull(layout, pages))
    }

    /** Reflow the native text at the same character, not at the old pixel offset. */
    private fun holdNativePoint(anchor: Int?) {
        if (anchor == null || !nativeMode || nativeRestoring) return
        nativeRestoring = true
        activityCapture.stateChanged()
        nativeFontReflowOffset = anchor
        nativeRestoreTarget = nativeLocator(anchor, "")
        nativeSave?.cancel()
        val generation = nativeGeneration
        val section = nativeSection
        nativeScroll.clearCursors()
        nativeScroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (generation != nativeGeneration || !nativeMode || isDestroyed) {
                    nativeScroll.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
                if (!column.laidOut) return true
                nativeScroll.viewTreeObserver.removeOnPreDrawListener(this)
                nativeScroll.scrollTo(0, column.lineTop(section, anchor))
                nativeRestoring = false
                nativeFontReflowOffset = null
                nativeRestoreTarget = null
                clearNativeTopBar()
                nativeScroll.settleSoon()
                activityCapture.stateChanged()
                updateNativeProgress()
                if (nativeMoved) scheduleNativeSave()
                return true
            }
        })
        nativeScroll.invalidate()
    }

    private fun showContents() {
        val pub = publication ?: return
        val links = mutableListOf<Pair<Link, String>>()
        fun add(items: List<Link>, depth: Int = 0) {
            if (depth > 20 || links.size >= 2000) return
            items.take(2000 - links.size).forEach { link ->
                links += link to ("  ".repeat(depth) + (link.title ?: "Capítulo ${links.size + 1}"))
                add(link.children, depth + 1)
            }
        }
        add(pub.tableOfContents.ifEmpty { pub.readingOrder })
        // The index says where the reader is, and opens on that entry.
        val hrefs = links.map { it.first.url().toString() }
        val chapterHere = nativeChapter.takeIf { nativeMode }
        val here = EpubChapterNavigation.currentTocIndex(hrefs, pub.readingOrder.map { it.url().toString() },
            if (nativeMode) chapterHere?.href else latest?.href?.toString(),
            chapterHere?.let { chapter -> { href: String -> chapter.anchorOffset(href) } }, visibleNativeOffset())
        val labels = links.mapIndexed { index, entry ->
            if (index != here) entry.second as CharSequence
            else SpannableString(entry.second + "  ·  estás aquí").apply {
                setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val contents = ReaderDialogs.builder(this).setTitle(R.string.epub_contents).setItems(labels.toTypedArray()) {
            _, index ->
            val selected = links[index].first
            val selectedHref = selected.url().toString().substringBefore('#')
            val chapter = pub.readingOrder.indexOfFirst {
                it.url().toString().substringBefore('#') == selectedHref
            }
            returnChip.jumped()
            if (nativeMode && chapter >= 0) showNativeChapter(chapter, anchor = selected.url().toString())
            else {
                setControlsHidden(true)
                readiumNavigationArmed = true
                invalidateReadingViewport()
                goInReadium(selected)
            }
        }.setNegativeButton("Cerrar", null).show()
        if (here != null) contents.listView?.setSelection((here - 2).coerceAtLeast(0))
    }

    private fun showAnnotations() {
        if (annotations.isEmpty()) { toast("Aún no tienes notas ni marcadores en este libro."); return }
        ReaderDialogs.builder(this).setTitle("Mis subrayados y anotaciones")
            .setItems(annotations.map { note ->
                ReaderDialogs.annotationLabel(note.kind, note.quote, note.body)
            }.toTypedArray()) { _, index ->
                val note = annotations[index]
                val hasTextMark = note.kind in setOf("NOTE", "HIGHLIGHT")
                val choices = when (note.kind) {
                    "HIGHLIGHT" -> arrayOf("Leer anotación", "Ir al texto", "Quitar subrayado")
                    "NOTE" -> arrayOf("Leer anotación", "Ir al texto", "Editar nota", "Eliminar anotación")
                    else -> arrayOf("Ir al texto", "Editar nota", "Eliminar anotación")
                }
                ReaderDialogs.builder(this).setTitle(note.quote.ifBlank { "Anotación" })
                    .setItems(choices) { _, selected ->
                        // The notebook itself MUST provide an unbreakable
                        // read-only entry point independent of the TouchView
                        // implementation or Samsung's selection menu.
                        if (hasTextMark && selected == 0) {
                            SavedAnnotationSheet.show(this, repository, listOf(note))
                        } else when (if (hasTextMark) selected - 1 else selected) {
                            0 -> {
                                // Ir al texto es una VISITA, no un cambio de
                                // posición de lectura: nunca regraba el punto
                                // del usuario (defecto: el marcador "se perdía"
                                // al sobrescribir la posición con la marca).
                                returnChip.jumped()
                                val point = NativeEpubAnchors.point(note.locator)
                                val pub = publication
                                val chapterIndex = pub?.readingOrder?.indexOfFirst {
                                    it.url().toString() == point?.href
                                } ?: -1
                                if (point != null && chapterIndex >= 0) {
                                    // Native offsets cannot be turned into a
                                    // fake Readium CFI. Navigate to the exact
                                    // native anchor even from Maquetación.
                                    if (!nativeMode) setNativeMode(true)
                                    showNativeChapter(chapterIndex, point.offset,
                                        recordPosition = false)
                                } else parseLocator(note.locator)?.let {
                                    readiumVisitedLocator = it
                                    invalidateReadingViewport()
                                    goInReadium(it)
                                }
                            }
                            1 -> if (note.kind == "HIGHLIGHT") {
                                lifecycleScope.launch {
                                    try { repository.setDeleted(note.id, true) }
                                    catch (_: Exception) { toast("No se pudo quitar el subrayado.") }
                                }
                            } else AnnotationEditor.edit(this, note)
                            2 -> ReaderDialogs.builder(this)
                                .setTitle("Eliminar anotación")
                                .setMessage("¿Quieres eliminar esta anotación? El libro original no cambiará.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Eliminar") { _, _ ->
                                    lifecycleScope.launch {
                                        try { repository.setDeleted(note.id, true) }
                                        catch (_: Exception) { toast("No se pudo eliminar la anotación.") }
                                    }
                                }.show()
                        }
                    }.setNegativeButton("Cerrar", null).show()
            }.setNegativeButton("Cerrar", null).show()
    }

    /** Revisión UX 1.0: the words around a match, and its chapter, tell the results apart. */
    private fun searchResultLabel(locator: Locator): CharSequence {
        fun clean(text: String?) = text.orEmpty().replace(Regex("\\s+"), " ")
        val before = clean(locator.text.before).takeLast(45)
        val after = clean(locator.text.after).take(45)
        val match = clean(locator.text.highlight).take(60).ifBlank { "Coincidencia" }
        val phrase = (if (before.isNotEmpty()) "…$before" else "") + "«" + match + "»" +
            (if (after.isNotEmpty()) "$after…" else "")
        val chapter = locator.title?.trim().orEmpty().take(50)
        if (chapter.isEmpty()) return phrase
        // The chapter reads as a caption of its phrase, not as one more line of it.
        return android.text.SpannableString("$phrase\n$chapter").apply {
            setSpan(android.text.style.RelativeSizeSpan(0.82f), phrase.length + 1, length, 0)
            setSpan(android.text.style.ForegroundColorSpan(ReaderPalette.at(themeIndex).secondary), phrase.length + 1, length, 0)
        }
    }

    private fun search() {
        val pub = publication ?: return
        val input = EditText(this).apply { hint = "Palabra o frase"; maxLines = 2 }
        ReaderDialogs.builder(this).setTitle("Buscar en el libro").setView(ReaderDialogs.field(input))
            .setPositiveButton("Buscar") { _, _ ->
                val query = input.text.toString().trim().take(200)
                if (query.isEmpty()) return@setPositiveButton
                searchJob?.cancel()
                val progress = ReaderDialogs.builder(this).setMessage("Buscando…")
                    .setNegativeButton("Cancelar") { _, _ -> searchJob?.cancel() }.create()
                progress.setOnCancelListener { searchJob?.cancel() }; progress.show()
                searchJob = lifecycleScope.launch {
                    try {
                        val results = withContext(Dispatchers.Default) {
                            val iterator = pub.search(query) ?: error("Este libro no permite búsquedas.")
                            val found = mutableListOf<Locator>()
                            try {
                                while (found.size < 100) {
                                    ensureActive()
                                    val page = iterator.next().getOrElse { error("No se ha podido completar la búsqueda.") } ?: break
                                    found += page.locators.take(100 - found.size)
                                }
                            } finally { iterator.close() }
                            found
                        }
                        progress.dismiss()
                        if (results.isEmpty()) toast("No se han encontrado coincidencias.")
                        else ReaderDialogs.builder(this@EpubReaderActivity)
                            .setTitle(if (results.size >= 100) "Primeros 100 resultados"
                                else resources.getQuantityString(R.plurals.reader_search_results, results.size, results.size))
                            .setAdapter(object : android.widget.ArrayAdapter<CharSequence>(this@EpubReaderActivity,
                                android.R.layout.simple_list_item_1, results.map { searchResultLabel(it) }) {
                                override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View =
                                    (super.getView(position, convertView, parent) as TextView).apply {
                                        // Room between results: they ran together as one paragraph.
                                        val v = (10 * resources.displayMetrics.density).toInt()
                                        setPadding(paddingLeft, v, paddingRight, v)
                                        textSize = 15f
                                    }
                            }) { _, i ->
                                val result = results[i]
                                val chapter = pub.readingOrder.indexOfFirst {
                                    it.url().toString().substringBefore('#') ==
                                        result.href.toString().substringBefore('#')
                                }
                                returnChip.jumped()
                                if (nativeMode && chapter >= 0) showNativeChapter(chapter, found = result,
                                    restoreFraction = result.locations.progression)
                                else {
                                    setControlsHidden(true)
                                    readiumNavigationArmed = true
                                    invalidateReadingViewport()
                                    goInReadium(result)
                                    flashReadiumMatch(result)
                                }
                            }.setNegativeButton("Cerrar", null).show()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { toast(com.javierrb35.bibliotecaia.ui.UserMessage.of(error, "La búsqueda no se ha podido completar.")) }
                    finally { progress.dismiss() }
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun aiConfigured() = AiKeyStore.providers().any { AiKeyStore.getKey(this, it) != null }

    private fun definitionDelegate(locator: String): DefinitionUi.Delegate =
        object : DefinitionUi.Delegate {
            override fun openExternal(url: String) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: Exception) {
                    toast("No se pudo abrir la fuente externa.")
                }
            }

            override fun explainWithGemini(word: String) {
                AiChatActivity.start(this@EpubReaderActivity, bookId, word, locator)
            }

            override fun showError(message: String) = toast(message)
        }

    /** Keep the annotation action alongside the native selection controls. */
    private fun addSavedTextAction(menu: Menu?) {
        if (menu == null || menu.findItem(VIEW_SAVED_TEXT_ID) != null) return
        if (annotations.none { it.deletedAt == null && it.kind in setOf("NOTE", "HIGHLIGHT") }) return
        menu.add(Menu.NONE, VIEW_SAVED_TEXT_ID, Menu.CATEGORY_SECONDARY, "Ver anotación")
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
    }

    /** Readium WebView selection: native Copy/Share/Select All plus study actions. */
    private val selectionCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            readiumSelectionActive = true
            activityCapture.stateChanged()
            DefinitionUi.populateSelectionMenu(menu)
            addSavedTextAction(menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            DefinitionUi.populateSelectionMenu(menu)
            addSavedTextAction(menu)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean {
            if (item == null) return false

            // Readium replaces Android's WebView ActionMode callback. Returning
            // false would NOT copy/share/select here: handle the native IDs.
            if (item.itemId == android.R.id.copy || item.itemId == android.R.id.shareText) {
                lifecycleScope.launch {
                    try {
                        val quote = navigator?.currentSelection()?.locator?.text?.highlight.orEmpty()
                        if (quote.isBlank()) {
                            toast("No hay texto seleccionado.")
                        } else if (item.itemId == android.R.id.copy) {
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            clipboard.setPrimaryClip(
                                android.content.ClipData.newPlainText("Texto seleccionado", quote)
                            )
                        } else {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, quote)
                            }
                            startActivity(Intent.createChooser(share, "Compartir fragmento"))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        toast("No se pudo copiar o compartir el fragmento.")
                    } finally {
                        mode?.finish()
                    }
                }
                return true
            }
            if (item.itemId == android.R.id.selectAll) {
                lifecycleScope.launch {
                    try {
                        // Scope is the currently visible EPUB resource, not the
                        // whole library. Keep the ActionMode open for Copy/Share.
                        val selected = navigator?.evaluateJavascript(
                            "(function(){var s=window.getSelection();" +
                                "if(!s||!document.body)return false;" +
                                "var r=document.createRange();" +
                                "r.selectNodeContents(document.body);" +
                                "s.removeAllRanges();s.addRange(r);return true;})()"
                        )
                        if (selected != "true") toast("No se pudo seleccionar todo el texto.")
                        else mode?.invalidate()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        toast("No se pudo seleccionar todo el texto.")
                    }
                }
                return true
            }
            if (item.itemId == VIEW_SAVED_TEXT_ID) {
                lifecycleScope.launch {
                    try {
                        // A Readium selection has a DOM locator; native notes have
                        // offsets in normalized chapter text. Only link the two
                        // when the selected text has ONE verifiable occurrence.
                        val selected = navigator?.currentSelection()?.locator
                        val excerpt = selected?.text?.highlight.orEmpty()
                        val pub = publication
                        val link = pub?.readingOrder?.firstOrNull {
                            it.url().toString() == selected?.href?.toString()
                        }
                        if (excerpt.isBlank() || pub == null || link == null) {
                            toast("Selecciona un fragmento marcado para consultar su nota.")
                            return@launch
                        }
                        val chapter = NativeEpubText.load(pub, link)
                        val matching = EpubSelectionNotes.overlapping(chapter, excerpt, annotations)
                        if (matching.isEmpty()) {
                            toast("No hay una anotación verificada en esta selección.")
                        } else {
                            SavedAnnotationSheet.show(this@EpubReaderActivity, repository, matching)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        toast("No se pudo consultar la anotación seleccionada.")
                    } finally {
                        mode?.finish()
                    }
                }
                return true
            }
            if (!DefinitionUi.isStudyAction(item.itemId)) return false
            lifecycleScope.launch {
                try {
                    // Capture the Readium selection BEFORE closing its ActionMode.
                    val selection = navigator?.currentSelection()
                    val quote = selection?.locator?.text?.highlight.orEmpty()
                    val locator = selection?.locator?.toJSON()?.toString()
                    if (locator == null || quote.isBlank()) {
                        toast("Selecciona un fragmento válido.")
                        return@launch
                    }
                    when {
                        DefinitionUi.isDefinition(item.itemId) -> {
                            if (WordMeaning.searchPhrase(quote) == null) {
                                toast("Selecciona una palabra o expresión breve para consultar su significado.")
                            } else {
                                val location = selection?.locator
                                var passage = com.javierrb35.bibliotecaia.study.ContextualDefinition.fromParts(
                                    location?.text?.before.orEmpty(), quote, location?.text?.after.orEmpty())
                                // Older Readium/WebView versions may omit before/after.
                                // Only use a unique exact match in the CURRENT resource.
                                if (!passage.hasContext) {
                                    val pub = publication
                                    val link = pub?.readingOrder?.firstOrNull {
                                        it.url().toString() == location?.href?.toString()
                                    }
                                    if (pub != null && link != null) {
                                        val chapter = withContext(Dispatchers.IO) {
                                            NativeEpubText.load(pub, link)
                                        }
                                        passage = com.javierrb35.bibliotecaia.study.ContextualDefinition
                                            .fromUniqueOccurrence(chapter.text, quote)
                                    }
                                }
                                mode?.finish()
                                DefinitionUi.show(this@EpubReaderActivity, quote,
                                    aiConfigured(), definitionDelegate(locator), passage,
                                    com.javierrb35.bibliotecaia.study.DefinitionAnnotation.Target(bookId, locator, quote))
                            }
                        }
                        DefinitionUi.isAnnotate(item.itemId) ->
                            AnnotationEditor.show(this@EpubReaderActivity, bookId, locator,
                                quote, "NOTE")
                        DefinitionUi.isUnderline(item.itemId) -> {
                            repository.addAnnotation(bookId, locator, quote, "", "HIGHLIGHT")
                            toast("Texto subrayado.")
                        }
                        DefinitionUi.isExplain(item.itemId) -> {
                            if (quote.length > 1200) toast("Selecciona un máximo de 1.200 caracteres.")
                            else AiChatActivity.start(this@EpubReaderActivity, bookId, quote, locator)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    toast("No se pudo completar la acción sobre el texto.")
                } finally {
                    mode?.finish()
                }
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode?) {
            readiumSelectionActive = false
            activityCapture.stateChanged()
        }
    }

    override fun onExternalLinkActivated(url: AbsoluteUrl) { toast("Los enlaces externos están desactivados durante la lectura.") }
    override fun onSaveInstanceState(outState: Bundle) {
        val locator = if (nativeMode) {
            if (nativeRestoring) nativeRestoreTarget ?: lastQueuedLocator
            else nativeLocator(visibleNativeOffset(), "")
        } else if (readiumMoved) latest?.toJSON()?.toString() else lastQueuedLocator
        locator?.let { outState.putString(LOCATION, it) }
        super.onSaveInstanceState(outState)
    }
    override fun onStop() {
        speech.stop()
        pendingSpeechStart = false
        advanceSpeech = false
        pendingSave?.cancel()
        nativeSave?.cancel()
        if (nativeMode) {
            val reflowOffset = nativeFontReflowOffset
            if (nativeMoved && (!nativeRestoring || reflowOffset != null))
                saveNativePosition(reflowOffset ?: visibleNativeOffset(), publishExit = true)
            else saves.launch {
                saveMutex.withLock { }
            }
            nativeMoved = false
            super.onStop()
            return
        }
        val locator = latest
        if (locator != null && readiumMoved) {
            val repo = repository; val id = bookId; val json = locator.toJSON().toString()
            val progression = (locator.locations.totalProgression ?: 0.0).toFloat()
            val app = applicationContext
            val changed = lastQueuedLocator != json
            if (changed) lastQueuedLocator = json
            val revision = if (changed) ++positionWriteRevision else positionWriteRevision
            saves.launch {
                try {
                    saveMutex.withLock {
                        if (changed && revision == positionWriteRevision) repo.savePosition(id, json, progression)
                    }
                }
                catch (_: Exception) { withContext(Dispatchers.Main) {
                    if (revision == positionWriteRevision) lastQueuedLocator = null
                    Toast.makeText(app, "No se pudo guardar la posición de lectura.", Toast.LENGTH_LONG).show()
                } }
            }
        } else saves.launch {
            saveMutex.withLock { }
        }
        readiumMoved = false
        readiumNavigationArmed = false
        super.onStop()
    }
    private suspend fun persist(locator: Locator) {
        val json = locator.toJSON().toString()
        if (lastQueuedLocator == json) return
        val revision = ++positionWriteRevision
        saveMutex.withLock {
            if (revision == positionWriteRevision) {
                repository.savePosition(bookId, json, (locator.locations.totalProgression ?: 0.0).toFloat())
                if (revision == positionWriteRevision) lastQueuedLocator = json
            }
        }
    }
    override fun onDestroy() {
        activityCapture.pause()
        speech.shutdown()
        nativeLoading?.cancel()
        nativeExtending?.cancel()
        nativeTurning?.cancel()
        nativeSave?.cancel()
        super.onDestroy()
        publication?.close(); publication = null
        // El lector ya no usa la copia temporal; la limpieza puede retirarla.
        tempPinnedHash?.let(TempReadingCache::unpin)
        tempPinnedHash = null
    }
    private fun parseLocator(json: String?): Locator? = json?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
