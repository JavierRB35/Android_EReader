package com.javierrb35.bibliotecaia.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.ChipGroup
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.BuildConfig
import com.javierrb35.bibliotecaia.backup.BackupRoutine
import com.javierrb35.bibliotecaia.backup.CentralCatalogue
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.importer.BookImporter
import com.javierrb35.bibliotecaia.importer.BatchImport
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import com.javierrb35.bibliotecaia.sync.SharedWriteAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/**
 * Library home: reading-first navigation without sacrificing search, import or organization.
 * Book detail, readers and storage remain owned by their respective agents.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class MainActivity : AppCompatActivity() {
    private val db by lazy { AppDatabase.get(this) }
    private lateinit var adapter: BookAdapter
    private lateinit var recycler: RecyclerView
    private lateinit var emptyState: View
    private val selection = LibrarySelection()
    private var visibleBooks = emptyList<com.javierrb35.bibliotecaia.data.BookEntity>()
    private var editions = emptyMap<String, List<com.javierrb35.bibliotecaia.data.BookEntity>>()
    private var selectionBack: androidx.activity.OnBackPressedCallback? = null
    private var batchRunning = false
    private var queueSubmitting = false
    private var queuedBatch: androidx.work.WorkInfo? = null
    private var dismissedBatch: String? = null
    private var batchHistory = emptyList<androidx.work.WorkInfo>()
    private val pendingRemovalCopies = MutableStateFlow<Set<LibraryBatchQueue.PendingCopy>?>(null)
    private var pendingRemovalRead: kotlinx.coroutines.Job? = null
    private var recentCopy: LibraryBatchQueue.PendingCopy? = null
    private var catalogSubmitting = false
    private var queuedCatalog: androidx.work.WorkInfo? = null
    private var dismissedCatalog: String? = null
    private var catalogHistory = emptyList<androidx.work.WorkInfo>()
    @Volatile private var cancelBatch = false
    private var batchJob: kotlinx.coroutines.Job? = null
    private var batchAction: LibraryBatchAction? = null
    private var importing = false
    private var pendingImportCentral = false
    private var pickerOpen = false

    private val advancedFilters = MutableStateFlow(LibrarySearch.Filters())
    private var indexedBooks = emptyList<LibrarySearch.Entry>()
    private var suggestions = emptyList<LibrarySearch.Suggestion>()
    private data class SearchRequest(val query: String, val status: String, val favorite: Boolean,
        val collection: String, val mode: Pair<Boolean, Set<String>?>, val filters: LibrarySearch.Filters)
    private fun currentSearch() = SearchRequest(queryFlow.value, statusFlow.value, favoriteOnlyFlow.value,
        collectionFlow.value, centralFlow.value, advancedFilters.value)
    private var displayedSearch: SearchRequest? = null
    private val queryFlow = MutableStateFlow("")
    private val statusFlow = MutableStateFlow("ALL")
    private val favoriteOnlyFlow = MutableStateFlow(false)
    private val collectionFlow = MutableStateFlow("")
    private val centralFlow = MutableStateFlow(false to null as Set<String>?)
    private val detailLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == BookDetailActivity.RESULT_LOCAL_REMOVED) {
            // A successful removal always returns to the downloaded-only shelf.
            setCentralMode(false)
            findViewById<View>(R.id.recentBookCard).visibility = View.GONE
        }
    }
    /** The welcome already offers «Conectar mi biblioteca» as its main action. */
    private var welcomeShown = false
    /** Whether the library folder was connected when this screen was last left. */
    private var connectedOnPause: Boolean? = null
    override fun onPause() {
        connectedOnPause = SharedLibrary.configured(applicationContext)
        super.onPause()
    }
    private fun renderStorageLink() {
        findViewById<View>(R.id.btnStorageSetup).visibility =
            if (!welcomeShown && StorageSetupWizard.pending(applicationContext)) View.VISIBLE else View.GONE
    }
    private fun openDetail(id: String) = detailLauncher.launch(
        Intent(this, BookDetailActivity::class.java).putExtra("book_id", id))
    private fun openEdition(id: String) {
        val alternatives = editions[id].orEmpty()
        if (alternatives.size < 2) { openDetail(id); return }
        val labels = alternatives.map { book ->
            book.format.name + " · " +
                (if (CentralCatalogue.local(book)) "En dispositivo" else "En biblioteca") +
                " · " + android.text.format.Formatter.formatShortFileSize(this, book.sizeBytes)
        }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(alternatives.first().title)
            .setItems(labels) { _, index -> openDetail(alternatives[index].id) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
    private val centralPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                BackupRoutine.connectCentral(applicationContext, db, BuildConfig.VERSION_NAME, uri)
                setCentralMode(true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Toast.makeText(this@MainActivity, com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo abrir la carpeta de la biblioteca."), Toast.LENGTH_LONG).show() }
        }
    }

    private fun setCentralMode(central: Boolean) {
        if (central != centralFlow.value.first) {
            viewAskedAt = com.javierrb35.bibliotecaia.analytics.PerfLog.now()
            selection.clear()
            visibleBooks = emptyList()
            editions = emptyMap()
            if (::adapter.isInitialized) {
                adapter.submit(emptyList())
                renderSelection()
            }
        }
        // The catalogue hashes are only read by the complete view, and reading them
        // (152.604 rows) on the main thread froze the first frame of the device view.
        val kept = centralFlow.value.second.takeIf { central && centralFlow.value.first }
        centralFlow.value = central to kept
        hashesLoad?.cancel()
        hashesLoad = if (!central) null else lifecycleScope.launch {
            // Large-library mode lists by SQL windows and never reads the hash set:
            // loading 152.604 hashes kept ~25 MB alive and reloaded the list twice.
            val hashes = withContext(Dispatchers.IO) {
                if (LibraryIndex.isLarge(db)) null
                else BackupRoutine.browseHashes(applicationContext)
            }
            if (hashes != null && centralFlow.value.first) centralFlow.value = true to hashes
        }
        // The checked tab says where you are; the title no longer repeats it.
        findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.libraryScope)
            .check(if (central) R.id.btnCentralLibrary else R.id.btnDeviceLibrary)
        findViewById<TextView>(R.id.txtTitle).text =
            intent.getStringExtra(EXTRA_COLLECTION_NAME)?.takeIf { !central }?.let {
                getString(R.string.collection_view_title, it)
            } ?: getString(R.string.library_title)
    }

    // When the current view was asked for, for the measured times in Ajustes.
    private var viewAskedAt = com.javierrb35.bibliotecaia.analytics.PerfLog.now()
    private var hashesLoad: kotlinx.coroutines.Job? = null

    /**
     * Most recent book for «Continuar leyendo», downloaded or read on demand,
     * without loading the catalogue.
     */
    private suspend fun recentBook() = RecentReading.latest(applicationContext) {
        LibraryBatchQueue.PendingCopy.of(it) in pendingRemovalCopies.value.orEmpty()
    }

    private fun openCentral() {
        if (centralFlow.value.first) return
        if (BackupRoutine.centralUri(applicationContext) == null) {
            // Nothing to show yet: the «En mi dispositivo» tab stays checked.
            findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.libraryScope)
                .check(R.id.btnDeviceLibrary)
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Toda la biblioteca")
                .setMessage("Conecta la carpeta de la biblioteca en Drive para ver todos sus libros y leer o descargar el que quieras. Tus notas y posiciones se quedan en este móvil. Si solo quieres consultar una copia de seguridad antigua, puedes abrirla sin modificarla.")
                .setPositiveButton("Configurar biblioteca") { _, _ ->
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
                .setNeutralButton("Abrir copia antigua") { _, _ ->
                    centralPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                }
                .setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        setCentralMode(true)
        refreshCentralCatalogue()
    }

    private var catalogueRefresh: kotlinx.coroutines.Job? = null
    private fun refreshCentralCatalogue() {
        if (catalogueRefresh?.isActive == true) return
        catalogueRefresh = lifecycleScope.launch {
            try {
                BackupRoutine.refreshCentral(applicationContext, db, BuildConfig.VERSION_NAME)
                if (centralFlow.value.first) setCentralMode(true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (centralFlow.value.first) Toast.makeText(this@MainActivity,
                    "Catálogo guardado. " + (com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "Actualización no disponible.")),
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        pickerOpen = false
        if (uris.isNotEmpty()) importBooks(uris, pendingImportCentral)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        pendingImportCentral = savedInstanceState?.getBoolean("pending_import_central") == true
        pickerOpen = savedInstanceState?.getBoolean("import_picker_open") == true

        collectionFlow.value = intent.getStringExtra(EXTRA_COLLECTION_ID).orEmpty()
        intent.getStringExtra(EXTRA_COLLECTION_NAME)?.let { name ->
            findViewById<TextView>(R.id.txtTitle).text =
                getString(R.string.collection_view_title, name)
        }

        recycler = findViewById(R.id.recyclerBooks)
        emptyState = findViewById(R.id.txtEmpty)
        adapter = BookAdapter(onLongClick = { book ->
            if (displayedSearch == currentSearch() && !batchRunning && !importing && visibleBooks.any { it.id == book.id }) {
                selection.toggle(book.id)
                renderSelection()
            }
        }, onDownload = { book ->
            // One tap downloads this book, through the same queue and progress panel as a selection.
            if (displayedSearch != currentSearch()) return@BookAdapter
            if (selection.active) {
                selection.toggle(book.id)
                renderSelection()
            } else startBookBatch(LibraryBatchAction.DOWNLOAD, listOf(book))
        }) { book ->
            if (displayedSearch != currentSearch()) return@BookAdapter
            if (selection.active) {
                selection.toggle(book.id)
                renderSelection()
            } else openEdition(book.id)
        }
        applyViewMode(loadViewMode())
        recycler.adapter = adapter
        findViewById<View>(R.id.btnLibraryControls).setOnClickListener {
            setLibraryControlsCollapsed(!controlsCollapsed)
        }
        // A vertical gesture in either direction expands the catalogue BEFORE
        // RecyclerView consumes scroll distance. Rebase the same gesture after layout.
        (recycler as LibraryGestureRecyclerView).onVerticalDragStart = {
            // While searching the field stays; the results already have the room.
            if (controlsCollapsed || selection.active || searchCompact) false
            else {
                setLibraryControlsCollapsed(true)
                true
            }
        }
        findViewById<View>(R.id.btnSelectAllBooks).setOnClickListener {
            if (displayedSearch != currentSearch()) return@setOnClickListener
            selection.toggleAll(visibleBooks.map { it.id })
            renderSelection()
        }
        findViewById<View>(R.id.btnClearBookSelection).setOnClickListener {
            selection.clear()
            renderSelection()
        }
        findViewById<View>(R.id.btnBatchPrimary).setOnClickListener {
            startBookBatch(if (centralFlow.value.first) LibraryBatchAction.DOWNLOAD else LibraryBatchAction.SAVE)
        }
        findViewById<View>(R.id.btnBatchSecondary).setOnClickListener {
            if (centralFlow.value.first) confirmBatchDeletion() else confirmBatchRemoval()
        }
        findViewById<View>(R.id.btnBatchCatalog).setOnClickListener {
            val books = selectedBooks()
            if (books.isNotEmpty()) promptAutoCatalog(books)
        }
        findViewById<View>(R.id.txtAutoCatalogProgress).setOnClickListener {
            val current = queuedCatalog
            if (catalogHistory.isNotEmpty() || current != null) {
                val history = catalogHistory.takeLast(10).asReversed().map { work ->
                    com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.LABEL + "\n" +
                        (work.outputData.getString("summary")
                            ?: "Catalogación interrumpida; vuelve a lanzarla para reanudar.")
                }
                val active = if (current != null && !current.state.isFinished)
                    listOf(findViewById<TextView>(R.id.txtAutoCatalogProgress).text.toString()) else emptyList()
                val details = (active + history).joinToString("\n\n")
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.catalog_auto_history_title).setMessage(details)
                    .setPositiveButton("Cerrar", null).show()
            }
        }
        findViewById<View>(R.id.btnCancelAutoCatalog).setOnClickListener {
            val work = queuedCatalog ?: return@setOnClickListener
            if (work.state.isFinished) {
                dismissedCatalog = work.id.toString()
                getSharedPreferences("auto_catalog_ui", MODE_PRIVATE).edit()
                    .putString("dismissed", dismissedCatalog).apply()
                findViewById<View>(R.id.autoCatalogProgress).visibility = View.GONE
            } else {
                findViewById<View>(R.id.btnCancelAutoCatalog).isEnabled = false
                findViewById<TextView>(R.id.txtAutoCatalogProgress).text =
                    getString(R.string.catalog_auto_stopping)
                lifecycleScope.launch {
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.stop(applicationContext, work.id)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        findViewById<View>(R.id.btnCancelAutoCatalog).isEnabled = true
                        Toast.makeText(this@MainActivity, R.string.catalog_auto_stop_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        findViewById<View>(R.id.txtBookBatchProgress).setOnClickListener {
            if (!batchRunning && batchHistory.isNotEmpty()) {
                val details = batchHistory.takeLast(10).asReversed().joinToString("\n\n") { work ->
                    LibraryBatchQueue.label(work) + "\n" + (work.outputData.getString("summary")
                        ?: "Operación interrumpida; comprueba los libros y reintenta.")
                }
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                    .setTitle("Resultados de operaciones").setMessage(details)
                    .setPositiveButton("Cerrar", null).show()
            }
        }
        findViewById<View>(R.id.btnCancelBookBatch).setOnClickListener {
            if (!batchRunning) {
                val work = queuedBatch ?: return@setOnClickListener
                if (work.state.isFinished) {
                    dismissedBatch = work.id.toString()
                    getSharedPreferences("batch_ui", MODE_PRIVATE).edit().putString("dismissed", dismissedBatch).apply()
                    findViewById<View>(R.id.bookBatchProgress).visibility = View.GONE
                } else {
                    findViewById<View>(R.id.btnCancelBookBatch).isEnabled = false
                    findViewById<TextView>(R.id.txtBookBatchProgress).text = "Deteniendo operación…"
                    lifecycleScope.launch {
                        try {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                LibraryBatchQueue.stop(applicationContext, work.id)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            findViewById<View>(R.id.btnCancelBookBatch).isEnabled = true
                            Toast.makeText(this@MainActivity, "No se pudo solicitar la detención. Reintenta.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                return@setOnClickListener
            }
            cancelBatch = true
            findViewById<View>(R.id.btnCancelBookBatch).isEnabled = false
            if (batchAction == LibraryBatchAction.DOWNLOAD) {
                findViewById<TextView>(R.id.txtBookBatchProgress).text =
                    "Cancelando descarga… Puedes seguir navegando."
                batchJob?.cancel()
            }
        }
        // Registered before the selection callback, so an active selection is closed first.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = leaveSearch(clearQuery = true)
        }.also { searchBack = it })
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                selection.clear()
                renderSelection()
            }
        }.also { selectionBack = it })

        val search = findViewById<EditText>(R.id.txtSearch)
        savedInstanceState?.getStringArray("advanced_search")?.takeIf { it.size >= 7 }?.let {
            advancedFilters.value = LibrarySearch.Filters(it[0],it[1],it[2],it[3],it[4],it[5]=="true",it[6], it.getOrElse(7) { "" })
        }
        findViewById<View>(R.id.btnSearchFilters).setOnClickListener { showSearchFilters() }
        search.setOnFocusChangeListener { _, focused ->
            setSearchCompact(focused || !search.text.isNullOrBlank())
            renderSearchSuggestions()
        }
        search.setText(savedInstanceState?.getString(STATE_QUERY).orEmpty())
        queryFlow.value = search.text?.toString()?.trim().orEmpty()
        setSearchCompact(!search.text.isNullOrBlank())
        search.doOnTextChanged { text, _, _, _ ->
            selection.clear()
            renderSelection()
            queryFlow.value = text?.toString()?.trim().orEmpty()
            setSearchCompact(search.hasFocus() || !text.isNullOrBlank())
            suggestions = emptyList()
            renderSearchSuggestions()
        }
        // Closing the keyboard on an empty search means the search is over: the tabs,
        // «Continuar leyendo» and the reading states come back. While the keyboard is
        // open the bottom bar steps aside instead of covering the results.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, insets ->
            val visible = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
            if (visible != keyboardVisible) {
                keyboardVisible = visible
                if (!visible && search.hasFocus() && search.text.isNullOrBlank()) leaveSearch(clearQuery = false)
                renderNavigationForKeyboard()
            }
            androidx.core.view.ViewCompat.onApplyWindowInsets(view, insets)
        }

        val shelves = findViewById<ChipGroup>(R.id.chipShelves)
        val restoredShelf = savedInstanceState?.getInt(STATE_SHELF, R.id.chipAll) ?: R.id.chipAll
        shelves.check(restoredShelf)
        updateShelfFilter(shelves.checkedChipId)
        shelves.setOnCheckedStateChangeListener { group, _ ->
            selection.clear()
            renderSelection()
            updateShelfFilter(group.checkedChipId)
        }

        findViewById<View>(R.id.chipArrivals).setOnClickListener {
            startActivity(Intent(this, LibraryArrivalsActivity::class.java))
        }

        findViewById<View>(R.id.btnClearFilters).setOnClickListener {
            leaveSearch(clearQuery = true)
            advancedFilters.value = LibrarySearch.Filters()
            selection.clear()
            renderSelection()
            shelves.check(R.id.chipAll)
            findViewById<HorizontalScrollView>(R.id.scrollShelves).smoothScrollTo(0, 0)
        }
        findViewById<ImageButton>(R.id.btnViewMode).setOnClickListener { toggleViewMode() }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        val connectLibrary = View.OnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(StorageSetupWizard.EXTRA_OPEN, true))
        }
        findViewById<View>(R.id.btnStorageSetup).setOnClickListener(connectLibrary)
        // Revisión UX 1.0: an empty library says what to do first.
        findViewById<View>(R.id.btnEmptyConnect).setOnClickListener(connectLibrary)
        findViewById<View>(R.id.btnEmptyImport).setOnClickListener { openImportPicker() }
        PremiumBottomBar.bind(this, findViewById(R.id.mainNavigation), R.id.navLibrary) {
            openImportPicker()
        }
        findViewById<View>(R.id.btnCentralLibrary).setOnClickListener { openCentral() }
        findViewById<View>(R.id.btnDeviceLibrary).setOnClickListener {
            if (centralFlow.value.first) setCentralMode(false)
        }
        // UX mejora 5: active filters shown under the count, each removable.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                advancedFilters.collect { renderActiveFilters(it) }
            }
        }
        setCentralMode(savedInstanceState?.getBoolean("central_mode") == true)
        observeCatalog()
        observeBatchQueue()
        observeAutoCatalogQueue()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                com.javierrb35.bibliotecaia.sync.SharedLibrary.changes.collect {
                    if (com.javierrb35.bibliotecaia.sync.SharedLibrary.configured(applicationContext))
                        setCentralMode(centralFlow.value.first)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                SharedLibrary.coverChanges.collect { adapter.refreshCovers() }
            }
        }
        consumeImportIntent(intent)
        consumeShortcut(intent)
    }

    // Notification returns to this Activity without leaving the application.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeImportIntent(intent)
        consumeShortcut(intent)
    }

    /** Library actions started from Ajustes (LibraryShortcuts); they report here. */
    private fun consumeShortcut(intent: Intent) {
        val action = intent.getStringExtra(LibraryShortcuts.EXTRA_ACTION) ?: return
        intent.removeExtra(LibraryShortcuts.EXTRA_ACTION)
        window.decorView.post {
            when (action) {
                LibraryShortcuts.MISSING_ORIGINALS -> showMissingOriginals()
                LibraryShortcuts.CATALOG_ALL -> promptAutoCatalogAll()
            }
        }
    }

    private fun consumeImportIntent(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_OPEN_IMPORT, false)) return
        intent.removeExtra(EXTRA_OPEN_IMPORT)
        findViewById<View>(R.id.btnImport).post { openImportPicker() }
    }

    private fun openImportPicker() {
        if (importing || pickerOpen || batchRunning) return
        // ADR-010: with a library connected, every book added joins it automatically.
        pendingImportCentral = centralFlow.value.first || SharedLibrary.configured(applicationContext)
        if (pendingImportCentral && !checkSharedImportAccess()) return
        pickerOpen = true
        try { importLauncher.launch(IMPORT_MIME_TYPES) }
        catch (e: Exception) {
            pickerOpen = false
            Toast.makeText(this, "No se pudo abrir el selector de libros.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        // ADR-010: read the library catalogue (throttled; first time at once).
        com.javierrb35.bibliotecaia.sync.PcCatalogue.refreshAsync(applicationContext,
            force = com.javierrb35.bibliotecaia.sync.PcCatalogue.pointer(applicationContext) == null)
        renderStorageLink()
        // Just connected (from the welcome or from Ajustes): show where the books are,
        // not an empty «En mi dispositivo».
        val justConnected = connectedOnPause == false && SharedLibrary.configured(applicationContext)
        connectedOnPause = null
        setCentralMode(centralFlow.value.first || (justConnected && collectionFlow.value.isEmpty()))
        // «Mi lectura»: stars on rated cards; only REVIEW rows, read off the main thread.
        lifecycleScope.launch {
            val ratings = withContext(Dispatchers.IO) {
                com.javierrb35.bibliotecaia.data.LibraryRatings.load(db.readingAnalyticsEditDao())
            }
            adapter.showRatings(ratings)
        }
        lifecycleScope.launch {
            if (centralFlow.value.first && BackupRoutine.centralUri(applicationContext) != null &&
                !SharedLibrary.namedFolderMode(applicationContext)) refreshCentralCatalogue()
        }
        // ADR-010: devices are independent. The automatic backup refresh runs
        // only without a library folder (as before step 3); a manual backup is in Settings.
        if (!SharedLibrary.configured(applicationContext))
            BackupRoutine.refreshOnLibraryOpen(applicationContext, BuildConfig.VERSION_NAME)
        refreshRecentCard()
    }

    /**
     * «Continuar leyendo». Also refreshed when a download or an import ends: the
     * card kept saying «sin descargar» for a book that was already on the device.
     */
    private fun refreshRecentCard() {
        // Retomar lectura is local UI; it must not await a remote pull.
        lifecycleScope.launch {
            val recent = recentBook()
            val latest = recent?.book
            val card = findViewById<View>(R.id.recentBookCard)
            recentCopy = recent?.takeIf { it.downloaded }?.let { LibraryBatchQueue.PendingCopy.of(it.book) }
            // Collection pages stay focused on their own content.
            if (latest == null || collectionFlow.value.isNotEmpty()) {
                card.visibility = View.GONE
                card.setOnClickListener(null)
            } else {
                findViewById<TextView>(R.id.txtRecentBook).text = latest.title
                // Rounded like the book cards, so the same book never shows two percentages.
                val percent = Math.round(latest.progress.coerceIn(0f, 1f) * 100)
                val progressText = getString(R.string.bia_progress, percent)
                findViewById<TextView>(R.id.txtRecentProgress).text = progressText
                findViewById<View>(R.id.txtRecentRemote).visibility =
                    if (recent.downloaded) View.GONE else View.VISIBLE
                findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(
                    R.id.recentProgress).setProgressCompat(percent, false)
                // Without a cover, the initial (the title is already beside it at a readable size).
                findViewById<TextView>(R.id.txtRecentCoverFallback).text =
                    latest.title.trim().take(1).uppercase()
                findViewById<View>(R.id.txtRecentCoverFallback).background =
                    CoverArt.binding(this@MainActivity, latest, framed = false)
                val coverView = findViewById<ImageView>(R.id.imgRecentCover)
                coverView.setImageDrawable(null)
                card.contentDescription = getString(
                    if (recent.downloaded) R.string.bia_ux_continue_a11y else R.string.bia_ux_continue_remote_a11y,
                    latest.title)
                card.setOnClickListener { ReaderRouter.open(this@MainActivity, latest.id) }
                card.visibility = View.VISIBLE
                val bitmap = try {
                    BookCoverLoader.load(applicationContext, latest)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A missing/corrupt original cannot crash the home screen.
                    null
                }
                if (bitmap != null && !isDestroyed) {
                    coverView.setImageBitmap(bitmap)
                    findViewById<View>(R.id.txtRecentCoverFallback).background = null
                    findViewById<TextView>(R.id.txtRecentCoverFallback).text = ""
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("central_mode", centralFlow.value.first)
        outState.putBoolean("pending_import_central", pendingImportCentral)
        outState.putBoolean("import_picker_open", pickerOpen)
        val filters = advancedFilters.value
        outState.putStringArray("advanced_search", arrayOf(filters.category, filters.tag, filters.collection,
            filters.format, filters.availability, filters.favorite.toString(), filters.sort, filters.decade))
        outState.putString(STATE_QUERY, findViewById<EditText>(R.id.txtSearch).text?.toString())
        outState.putInt(STATE_SHELF, findViewById<ChipGroup>(R.id.chipShelves).checkedChipId)
        super.onSaveInstanceState(outState)
    }

    private fun updateShelfFilter(checked: Int) {
        statusFlow.value = when (checked) {
            R.id.chipPending -> "PENDING"
            R.id.chipWantToRead -> "WANT_TO_READ"
            R.id.chipReading -> "READING"
            R.id.chipFinished -> "FINISHED"
            R.id.chipAbandoned -> "ABANDONED"
            else -> "ALL"
        }
        favoriteOnlyFlow.value = checked == R.id.chipFavorites
    }

    // #193 large-library mode (> LibraryIndex.LARGE_LIBRARY books, complete view):
    // bounded SQL windows instead of materialising and indexing every book.
    private var largeMode = false
    private var largeRequest: SearchRequest? = null
    private var largeDocs = emptyList<com.javierrb35.bibliotecaia.data.CatalogSearchDocument>()
    private var largeTotal = 0
    private var largeLoading = false
    private var largeNames: LibraryIndex.Names? = null

    private data class CatalogResult(val docs: List<LibrarySearch.Entry>, val req: SearchRequest,
                                     val found: LibrarySearch.Results, val total: Int, val large: Boolean,
                                     val raw: List<com.javierrb35.bibliotecaia.data.CatalogSearchDocument> = emptyList())

    private fun indexRequest(req: SearchRequest) =
        LibraryIndex.Request(req.query, req.status, req.favorite, req.collection, req.filters)

    /** Any change to the tables the library screen shows, conflated. */
    private fun catalogChanges() = RoomChanges.of(db, "books", "book_synopses",
        "book_tags", "book_categories", "collection_books", "tags", "categories", "collections")

    private suspend fun loadCatalog(req: SearchRequest, pending: Set<LibraryBatchQueue.PendingCopy>): CatalogResult =
        withContext(Dispatchers.IO) {
            val started = com.javierrb35.bibliotecaia.analytics.PerfLog.now()
            loadCatalogTimed(req, pending).also {
                com.javierrb35.bibliotecaia.analytics.PerfLog.slow(
                    (if (req.query.isEmpty()) "Lista" else "Búsqueda de ${req.query.length} letras") +
                        " (${it.total} libros)", started)
            }
        }

    private suspend fun loadCatalogTimed(req: SearchRequest, pending: Set<LibraryBatchQueue.PendingCopy>): CatalogResult =
        withContext(Dispatchers.IO) {
            val large = LibraryIndex.isLarge(db)
            if (large && req.mode.first) {
                // Keep already loaded windows on refresh so the scroll position survives.
                val keep = if (largeRequest == req) largeDocs.size.coerceAtLeast(LibraryIndex.WINDOW) else LibraryIndex.WINDOW
                val request = indexRequest(req)
                val docs = LibraryIndex.window(db, request, 0, keep.coerceAtMost(1000)).let { first ->
                    if (keep <= 1000) first else first + (1000 until keep step 1000).flatMap {
                        LibraryIndex.window(db, request, it, minOf(1000, keep - it)) }
                }
                val count = LibraryIndex.count(db, request)
                // Browsing needs no in-memory search index: SQL filters and orders, and
                // normalising 300 synopses held back the first list.
                val entries = if (req.query.isBlank()) emptyList()
                    else docs.map { LibrarySearch.index(it, CentralCatalogue.local(it.book)) }
                // Suggestions from the loaded window only; ordering is the SQL order.
                val suggestions = LibrarySearch.search(entries, req.query, "ALL", false, "", false, null,
                    LibrarySearch.Filters()).suggestions
                CatalogResult(entries, req, LibrarySearch.Results(docs.map { it.book }, suggestions), count, true, docs)
            } else {
                val rows = if (large) LibraryIndex.localDocuments(db) else db.bookDao().searchDocuments().first()
                val all = rows.map { LibrarySearch.index(it, CentralCatalogue.local(it.book)) }
                val docs = LibraryBatchQueue.visibleEntries(all, req.mode.first, pending)
                val found = withContext(Dispatchers.Default) {
                    LibrarySearch.search(docs, req.query, req.status, req.favorite, req.collection,
                        req.mode.first, req.mode.second, req.filters)
                }
                CatalogResult(docs, req, found, found.books.size, false)
            }
        }

    /** Append the next window when the user nears the end of a large list. */
    private fun loadMoreIfNeeded() {
        val req = largeRequest ?: return
        if (!largeMode || largeLoading || largeDocs.size >= largeTotal || req != displayedSearch) return
        val manager = recycler.layoutManager as? LinearLayoutManager ?: return
        if (manager.findLastVisibleItemPosition() < visibleBooks.size - 60) return
        largeLoading = true
        lifecycleScope.launch {
            try {
                val loaded = largeDocs
                // Query and regrouping off the main thread: both grow with what is already
                // loaded and used to stutter at every 300-book boundary. The appended
                // windows are not indexed for search: large mode searches in SQL.
                val (docs, groups) = withContext(Dispatchers.IO) {
                    val all = loaded + LibraryIndex.window(db, indexRequest(req), loaded.size)
                    all to BibliographicEditions.group(all.map { it.book })
                }
                if (req != largeRequest || req != currentSearch() || loaded !== largeDocs) return@launch
                largeDocs = docs
                visibleBooks = groups.map { it.first() }
                editions = groups.associateBy { it.first().id }
                adapter.submit(visibleBooks, editions)
            } finally {
                largeLoading = false
                recycler.post { loadMoreIfNeeded() }
            }
        }
    }

    private val indexRepairs = MutableStateFlow(0)
    private var indexCheck: kotlinx.coroutines.Job? = null

    /** Once a day, well after the list is on screen: compare the search index with the books. */
    private fun verifyIndexLater() {
        if (indexCheck != null) return
        indexCheck = lifecycleScope.launch {
            kotlinx.coroutines.delay(INDEX_CHECK_DELAY_MS)
            val prefs = getSharedPreferences("library_index", MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (now - prefs.getLong("verified_at", 0L) in 0 until INDEX_CHECK_INTERVAL_MS) return@launch
            try {
                val repaired = withContext(Dispatchers.IO) { LibraryIndex.verify(db) }
                prefs.edit().putLong("verified_at", now).apply()
                if (repaired) indexRepairs.value += 1
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("LibraryIndex", "Index check postponed", e) }
        }
    }

    private fun observeCatalog() {
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) { loadMoreIfNeeded() }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // One query per pause in typing, not per key: a one-letter search over
                // 152.604 books takes seconds and SQLite queries cannot be cancelled.
                val typed = queryFlow.debounce { if (it.isEmpty()) 0L else SEARCH_DEBOUNCE_MS }
                val request = combine(typed, statusFlow, favoriteOnlyFlow, collectionFlow, centralFlow) { q, st, f, c, m ->
                    SearchRequest(q, st, f, c, m, LibrarySearch.Filters())
                }
                // Start reading before WorkManager says which copies are being removed (almost
                // always none): waiting for it, or reading again after it, doubled the first load.
                val removing = pendingRemovalCopies.map { it.orEmpty() }.distinctUntilChanged()
                combine(catalogChanges(), request, advancedFilters, removing, indexRepairs) { _, req, filters, pending, _ ->
                    req.copy(filters = filters) to pending
                }.mapLatest { (req, pending) ->
                    loadCatalog(req, pending) to pending
                }.collect { (result, pending) ->
                    val (docs, req, found, total, large) = result
                    // Never show a copy that is being removed: the list waits here, already read.
                    pendingRemovalCopies.first { it != null }
                    if (pending != pendingRemovalCopies.value || req != currentSearch()) return@collect
                    largeMode = large
                    largeDocs = result.raw
                    largeTotal = total
                    largeRequest = if (large) req else null
                    if (large) largeNames = null
                    indexedBooks = docs
                    displayedSearch = req
                    suggestions = found.suggestions
                    val books = found.books
                    val groups = if (req.mode.first) BibliographicEditions.group(books)
                        else books.map { listOf(it) }
                    visibleBooks = groups.map { it.first() }
                    editions = groups.associateBy { it.first().id }
                    selection.retain(visibleBooks.map { it.id })
                    adapter.submit(visibleBooks, editions)
                    if (large) recycler.post { loadMoreIfNeeded() }
                    renderSelection()
                    val shown = if (large) total else visibleBooks.size
                    findViewById<TextView>(R.id.txtBookCount).text =
                        resources.getQuantityString(R.plurals.bia_ux_book_count, shown, shown)
                    val filters = req.query.isNotEmpty() || req.status != "ALL" || req.favorite || req.filters.count > 0
                    val collection = collectionFlow.value.isNotEmpty()
                    val onlyFavorites = req.favorite && req.query.isEmpty() && req.status == "ALL" &&
                        req.filters.count == 0
                    val welcome = !filters && !collection
                    val emptyTitle = when {
                        onlyFavorites -> R.string.bia_ux_no_favorites_title
                        filters -> R.string.bia_ux_no_matches_title
                        collection -> R.string.bia_ux_empty_collection_title
                        else -> R.string.bia_empty
                    }
                    val emptyDetail = when {
                        onlyFavorites -> R.string.bia_ux_no_favorites
                        filters -> R.string.bia_no_results
                        collection -> R.string.bia_ux_empty_collection
                        // Connected, nothing downloaded yet: the books are one tab away.
                        !req.mode.first && SharedLibrary.configured(applicationContext) -> R.string.bia_empty_device_detail
                        else -> R.string.bia_empty_detail
                    }
                    findViewById<TextView>(R.id.txtEmptyHeading).setText(emptyTitle)
                    findViewById<TextView>(R.id.txtEmptyDetail).setText(emptyDetail)
                    findViewById<View>(R.id.btnClearFilters).visibility =
                        if (filters) View.VISIBLE else View.GONE
                    findViewById<View>(R.id.btnEmptyConnect).visibility =
                        if (welcome && StorageSetupWizard.pending(applicationContext)) View.VISIBLE else View.GONE
                    welcomeShown = welcome && books.isEmpty()
                    renderStorageLink()
                    // Nothing to filter yet: the room goes to the two welcome buttons (small screens, large fonts).
                    renderShelves()
                    findViewById<View>(R.id.btnEmptyImport).visibility =
                        if (welcome) View.VISIBLE else View.GONE
                    emptyState.visibility = if (books.isEmpty()) View.VISIBLE else View.GONE
                    recycler.visibility = if (books.isEmpty()) View.GONE else View.VISIBLE
                    renderSearchSuggestions()
                    findViewById<TextView>(R.id.btnSearchFilters).text =
                        if (req.filters.count == 0) "Filtros" else "Filtros (${req.filters.count})"
                    com.javierrb35.bibliotecaia.analytics.PerfLog.firstList(
                        if (req.mode.first) "biblioteca completa" else "dispositivo", shown, viewAskedAt)
                    if (large) verifyIndexLater()
                }
            }
        }
    }

    private fun renderSearchSuggestions() {
        val scroll = findViewById<View>(R.id.searchSuggestions)
        val items = findViewById<android.widget.LinearLayout>(R.id.searchSuggestionItems)
        val search = findViewById<EditText>(R.id.txtSearch)
        items.removeAllViews()
        val show = search.hasFocus() && !selection.active && suggestions.isNotEmpty()
        scroll.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        for (suggestion in suggestions) {
            val button = com.google.android.material.button.MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = suggestion.label
                isAllCaps = false
                maxLines = 1
                setOnClickListener {
                    search.setText(suggestion.value)
                    search.setSelection(search.length())
                    search.clearFocus()
                    (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .hideSoftInputFromWindow(search.windowToken, 0)
                }
            }
            items.addView(button)
        }
    }

    private fun renderActiveFilters(filters: LibrarySearch.Filters) {
        val group = findViewById<ChipGroup>(R.id.activeFilters)
        group.removeAllViews()
        val active = filters.active()
        findViewById<View>(R.id.activeFiltersScroll).visibility = if (active.isEmpty()) View.GONE else View.VISIBLE
        fun chip(label: String, onClose: () -> Unit) = com.google.android.material.chip.Chip(this).apply {
            text = label
            isCloseIconVisible = true
            closeIconContentDescription = getString(R.string.library_filter_remove, label)
            setOnCloseIconClickListener { onClose() }
            setOnClickListener { onClose() }
        }
        fun apply(next: LibrarySearch.Filters) {
            selection.clear()
            advancedFilters.value = next
            renderSelection()
        }
        for ((key, label) in active) group.addView(chip(label) { apply(advancedFilters.value.without(key)) })
        if (active.size > 1) group.addView(chip(getString(R.string.library_filters_clear_all)) {
            apply(LibrarySearch.Filters())
        })
    }

    private var filterNamesLoad: kotlinx.coroutines.Job? = null
    private fun showSearchFilters() {
        // Large complete view: the options are read from the database off the main
        // thread first (Tab A9+, 152.604 books: reading them here closed the app).
        if (largeMode && centralFlow.value.first && largeNames == null) {
            if (filterNamesLoad?.isActive == true) return
            filterNamesLoad = lifecycleScope.launch {
                val names = withContext(Dispatchers.IO) { LibraryIndex.names(db) }
                largeNames = names
                if (!isFinishing && !isDestroyed) showSearchFilters()
            }
            return
        }
        val old = advancedFilters.value
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad/2, pad, pad/2)
        }
        val scope = indexedBooks.filter {
            if (centralFlow.value.first) it.book.contentHash in centralFlow.value.second.orEmpty() else it.local
        }
        // Large complete view: options come from the database, not a loaded window.
        val sqlNames = if (largeMode && centralFlow.value.first)
            largeNames else null
        fun choice(title: String, values: List<Pair<String,String>>, selected: String): () -> String {
            container.addView(TextView(this).apply { text = title; setPadding(0,12,0,4) })
            val choices = if (values.none { it.first == selected }) values + (selected to selected) else values
            val spinner = android.widget.Spinner(this)
            spinner.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, choices.map { it.second })
            spinner.setSelection(choices.indexOfFirst { it.first == selected }.coerceAtLeast(0))
            container.addView(spinner)
            return { choices[spinner.selectedItemPosition.coerceAtLeast(0)].first }
        }
        fun names(values: List<String>) = listOf("" to "Todas") +
            OrganizationSearch(values.distinct()) { it }.matching().map { it to it }
        fun searchableChoice(title: String, values: List<Pair<String, String>>, selected: String): () -> String {
            var current = selected
            val choices = if (values.none { it.first == selected }) values + (selected to selected) else values
            container.addView(TextView(this).apply { text = title; setPadding(0,12,0,4) })
            val button = com.google.android.material.button.MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = choices.first { it.first == current }.second
                isAllCaps = false
                contentDescription = "$title: $text"
                setOnClickListener {
                    SearchableOrganizationChoice.show(this@MainActivity, title, choices, current) { value ->
                        current = value
                        text = choices.first { it.first == current }.second
                        contentDescription = "$title: $text"
                    }
                }
            }
            container.addView(button, android.widget.LinearLayout.LayoutParams(-1, -2))
            return { current }
        }
        val category = searchableChoice("Género o categoría", names(sqlNames?.categories ?: scope.flatMap { it.categories }),old.category)
        val tag = searchableChoice("Etiqueta", names(sqlNames?.tags ?: scope.flatMap { it.tags }),old.tag)
        val collection = choice("Colección", names(sqlNames?.collections ?: scope.flatMap { it.collections }),old.collection)
        val format = choice("Formato",listOf("" to "Todos","EPUB" to "EPUB","MOBI" to "MOBI"),old.format)
        val decade = choice("Época", listOf("" to "Todas") + LibrarySearch.periods(
            sqlNames?.years ?: scope.mapNotNull { LibrarySearch.year(it.book) }), old.decade)
        val availability = choice("Disponibilidad",listOf("" to "Todos","local" to "Descargados","remote" to "No descargados"),old.availability)
        // «Relevancia» only means something while searching.
        val sortLabels = LibrarySearch.SORT_LABELS.toList().map { (key, label) ->
            key to if (key == "relevance" && currentSearch().query.isEmpty()) "Por defecto" else label }
        val sort = choice("Ordenar por", sortLabels, old.sort)
        val favorite = android.widget.CheckBox(this).apply { text = "Solo favoritos"; isChecked = old.favorite }
        container.addView(favorite)
        val scroll = android.widget.ScrollView(this).apply { addView(container) }
        fun apply(filters: LibrarySearch.Filters) {
            selection.clear()
            advancedFilters.value = filters
            renderSelection()
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Filtros y ordenación").setView(scroll)
            .setNegativeButton(R.string.dialog_cancel,null)
            .setNeutralButton("Restablecer") { _, _ -> apply(LibrarySearch.Filters()) }
            .setPositiveButton("Aplicar") { _, _ ->
                apply(LibrarySearch.Filters(category(),tag(),collection(),format(),availability(),favorite.isChecked,sort(),decade()))
            }.show()
    }

    private fun renderSelection() {
        adapter.showSelection(selection.ids)
        renderSearchSuggestions()
        selectionBack?.isEnabled = selection.active
        renderSelectionChrome(selection.ids.size, visibleBooks.size, selection.active && !batchRunning)
        renderBatchActions(centralFlow.value.first, SharedLibrary.namedFolderMode(applicationContext),
            selection.ids.any { editions[it].orEmpty().size > 1 })
    }

    internal fun renderBatchActions(central: Boolean, canDelete: Boolean, preferredFormat: Boolean) {
        val primary = findViewById<TextView>(R.id.btnBatchPrimary)
        primary.text = if (central) "Descargar" else "Guardar en biblioteca"
        primary.contentDescription = if (!central) "Guardar en biblioteca"
            else if (preferredFormat) "Descargar formato preferido al dispositivo" else "Descargar al dispositivo"
        val secondary = findViewById<TextView>(R.id.btnBatchSecondary)
        secondary.text = if (central) BookRemovalText.SHORT_ACTION else "Retirar del dispositivo"
        secondary.contentDescription = if (central) BookRemovalText.ACTION_DESCRIPTION
            else "Retirar del dispositivo"
        if (central) secondary.setTextColor(com.google.android.material.color.MaterialColors.getColor(
            secondary, com.google.android.material.R.attr.colorError))
        else secondary.setTextColor(primary.textColors)
        secondary.visibility = if (!central || canDelete) View.VISIBLE else View.GONE
    }

    // Hide parent groups, not individual asynchronously updated views. This
    // preserves recent-book/setup/missing visibility when selection ends.
    /** While books are selected the shelves stay: they filter what the selection acts on. */
    private var selectionChrome = false
    private fun renderShelves() {
        findViewById<View>(R.id.scrollShelves).visibility =
            if ((welcomeShown && !selectionChrome) || searchCompact) View.GONE else View.VISIBLE
    }

    internal fun renderSelectionChrome(count: Int, visibleCount: Int, active: Boolean) {
        selectionChrome = active
        renderShelves()
        val normal = if (active) View.GONE else View.VISIBLE
        val contextual = if (active) View.VISIBLE else View.GONE
        findViewById<View>(R.id.libraryNormalHeader).visibility = normal
        if (active) {
            controlsCollapsed = false
            findViewById<View>(R.id.librarySearchControls).visibility = View.VISIBLE
            findViewById<ImageButton>(R.id.btnLibraryControls).apply {
                rotation = 0f
                contentDescription = getString(R.string.library_controls_hide)
            }
        }
        findViewById<View>(R.id.libraryQuickActions).visibility =
            if (controlsCollapsed || searchCompact) View.GONE else normal
        findViewById<View>(R.id.btnLibraryControls).visibility = normal
        findViewById<View>(R.id.mainNavigation).visibility =
            if (!active && keyboardVisible) View.GONE else normal
        findViewById<View>(R.id.bookSelectionBar).visibility = contextual
        findViewById<View>(R.id.bookBatchActions).visibility = contextual
        findViewById<TextView>(R.id.txtSelectedBooks).text =
            if (count == 1) "1 seleccionado" else "$count seleccionados"
        val allSelected = visibleCount > 0 && count == visibleCount
        findViewById<TextView>(R.id.btnSelectAllBooks).apply {
            text = if (allSelected) "Ninguno" else "Todos"
            contentDescription = if (allSelected) "Deseleccionar todos los resultados"
                else "Seleccionar todos los resultados"
        }
    }

    private fun observeBatchQueue() {
        dismissedBatch = getSharedPreferences("batch_ui", MODE_PRIVATE).getString("dismissed", null)
        androidx.work.WorkManager.getInstance(applicationContext)
            .getWorkInfosByTagLiveData(LibraryBatchQueue.TAG).observe(this) { all ->
                val jobs = all.sortedWith(compareBy<androidx.work.WorkInfo> { LibraryBatchQueue.order(it) }
                    .thenBy { it.id.toString() })
                // WorkManager owns execution independently of this Activity.
                batchHistory = jobs.filter { it.state.isFinished }
                val active = jobs.filterNot { it.state.isFinished }
                val work = active.firstOrNull { it.state == androidx.work.WorkInfo.State.RUNNING }
                    ?: active.firstOrNull() ?: jobs.lastOrNull()
                queuedBatch = work
                val app = applicationContext
                pendingRemovalRead?.cancel()
                pendingRemovalRead = lifecycleScope.launch {
                    val pending = withContext(Dispatchers.IO) {
                        LibraryBatchQueue.pendingRemovals(app, active)
                    }
                    pendingRemovalCopies.value = pending
                    if (recentCopy?.let { it in pending } == true)
                        findViewById<View>(R.id.recentBookCard).visibility = View.GONE
                    withContext(Dispatchers.IO) {
                        jobs.filter { it.state.isFinished }.forEach { LibraryBatchQueue.clean(app, it.id) }
                    }
                }
                if (batchRunning) return@observe
                val panel = findViewById<View>(R.id.bookBatchProgress)
                if (work == null || (work.state.isFinished && work.id.toString() == dismissedBatch)) {
                    panel.visibility = View.GONE
                    return@observe
                }
                val status = findViewById<TextView>(R.id.txtBookBatchProgress)
                val button = findViewById<TextView>(R.id.btnCancelBookBatch)
                panel.visibility = View.VISIBLE
                val label = LibraryBatchQueue.label(work)
                val total = LibraryBatchQueue.total(work)
                if (work.state.isFinished) {
                    status.text = "$label · " + (work.outputData.getString("summary")
                        ?: "Operación interrumpida; comprueba los libros y reintenta.")
                    status.append(if (batchHistory.size > 1) "\nToca para ver los resultados anteriores." else "")
                    button.text = "Cerrar"
                    button.isEnabled = true
                    if ((work.tags.contains(LibraryBatchQueue.ACTION + LibraryBatchAction.REMOVE.name) ||
                        work.tags.contains(LibraryBatchQueue.ACTION + LibraryBatchAction.DELETE.name)) &&
                        work.outputData.getInt("done", 0) > 0)
                        findViewById<View>(R.id.recentBookCard).visibility = View.GONE
                } else {
                    val done = work.progress.getInt("done", 0)
                    val phase = work.progress.getString("phase") ?: when {
                        work.runAttemptCount > 0 && work.tags.contains(LibraryBatchQueue.ACTION + LibraryBatchAction.REMOVE.name) ->
                            "Guardado pendiente; reintento en Drive"
                        work.runAttemptCount > 0 && work.tags.contains(LibraryBatchQueue.ACTION + LibraryBatchAction.DELETE.name) ->
                            "Baja pendiente; reintento en Drive"
                        work.state == androidx.work.WorkInfo.State.RUNNING -> "Preparando operación…"
                        else -> "En cola"
                    }
                    status.text = "$label: $done/$total · $phase" +
                        if (active.size > 1) " · ${active.size - 1} en cola" else ""
                    button.text = if (work.tags.contains(LibraryBatchQueue.ACTION + LibraryBatchAction.DELETE.name))
                        "Detener restantes" else "Detener"
                    button.isEnabled = true
                }
            }
    }

    // ---- Catalogación automática (#142): encolar, observar y reanudar ----

    /** Toda la biblioteca desde la acción rápida de Biblioteca completa. */
    private fun promptAutoCatalogAll() {
        if (catalogSubmitting) return
        lifecycleScope.launch {
            val count = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                db.bookDao().count()
            }
            if (count == 0) {
                Toast.makeText(this@MainActivity, R.string.catalog_auto_empty, Toast.LENGTH_SHORT).show()
                return@launch
            }
            confirmAutoCatalog(all = true, label = getString(R.string.catalog_auto_all))
        }
    }

    private fun promptAutoCatalog(books: List<com.javierrb35.bibliotecaia.data.BookEntity>) {
        if (books.isEmpty() || catalogSubmitting) return
        confirmAutoCatalog(all = false,
            label = getString(R.string.catalog_auto_selection, books.size), books = books)
    }

    private fun confirmAutoCatalog(
        all: Boolean,
        label: String,
        books: List<com.javierrb35.bibliotecaia.data.BookEntity> = emptyList(),
    ) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.catalog_auto_title)
            .setMessage(getString(R.string.catalog_auto_message))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(label) { _, _ -> startAutoCatalog(all, books) }
            .show()
    }

    private fun startAutoCatalog(
        all: Boolean,
        books: List<com.javierrb35.bibliotecaia.data.BookEntity>,
    ) {
        if (catalogSubmitting) return
        val app = applicationContext
        catalogSubmitting = true
        selection.clear()
        renderSelection()
        lifecycleScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.enqueue(
                        app, all = all, ids = books.map { it.id })
                }
                if (!isDestroyed) Toast.makeText(this@MainActivity,
                    R.string.catalog_auto_queued, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!isDestroyed) Toast.makeText(this@MainActivity,
                    com.javierrb35.bibliotecaia.ui.UserMessage.of(e, getString(R.string.catalog_auto_enqueue_failed)), Toast.LENGTH_LONG).show()
            } finally { catalogSubmitting = false }
        }
    }

    /** Progreso persistente de la catalogación: igual patrón que la cola de lotes. */
    private fun observeAutoCatalogQueue() {
        dismissedCatalog = getSharedPreferences("auto_catalog_ui", MODE_PRIVATE).getString("dismissed", null)
        androidx.work.WorkManager.getInstance(applicationContext)
            .getWorkInfosByTagLiveData(com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.TAG)
            .observe(this) { all ->
                val queue = com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue
                val jobs = all.sortedWith(compareBy<androidx.work.WorkInfo> { queue.order(it) }
                    .thenBy { it.id.toString() })
                catalogHistory = jobs.filter { it.state.isFinished }
                val active = jobs.filterNot { it.state.isFinished }
                val work = active.firstOrNull { it.state == androidx.work.WorkInfo.State.RUNNING }
                    ?: active.firstOrNull() ?: jobs.lastOrNull()
                queuedCatalog = work
                val app = applicationContext
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    jobs.filter { it.state.isFinished }.forEach { queue.clean(app, it.id) }
                }
                val panel = findViewById<View>(R.id.autoCatalogProgress)
                if (work == null || (work.state.isFinished && work.id.toString() == dismissedCatalog)) {
                    panel.visibility = View.GONE
                    return@observe
                }
                val status = findViewById<TextView>(R.id.txtAutoCatalogProgress)
                val button = findViewById<TextView>(R.id.btnCancelAutoCatalog)
                panel.visibility = View.VISIBLE
                if (work.state.isFinished) {
                    status.text = queue.LABEL + " · " + (work.outputData.getString("summary")
                        ?: "Catalogación interrumpida; vuelve a lanzarla para reanudar.")
                    status.append(if (catalogHistory.size > 1) "\nToca para ver resultados anteriores." else "")
                    button.text = "Cerrar"
                    button.isEnabled = true
                } else {
                    val done = work.progress.getInt("done", 0)
                    val total = work.progress.getInt("total", queue.total(work)).takeIf { it > 0 }
                    val phase = work.progress.getString("phase") ?: "En cola"
                    status.text = queue.LABEL + ": " +
                        (if (total != null) "$done/$total" else "$done") + " · " + phase +
                        if (active.size > 1) " · ${active.size - 1} en cola" else ""
                    button.text = "Detener"
                    button.isEnabled = true
                }
            }
    }

    private fun selectedBooks() = if (displayedSearch == currentSearch()) visibleBooks.filter { it.id in selection.ids } else emptyList()

    private fun confirmBatchDeletion() {
        val books = selectedBooks()
        if (books.isEmpty() || batchRunning || queueSubmitting) return
        if (!SharedLibrary.namedFolderMode(applicationContext)) return
        val details = books.take(8).joinToString("\n") { "• " + it.title.take(100) + " (" + it.format.name + ")" }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(BookRemovalText.batchTitle(books.size))
            .setMessage(BookRemovalText.batchMessage(details + (if (books.size > 8) "\n… y ${books.size - 8} más." else "")))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(BookRemovalText.CONFIRM) { _, _ -> startBookBatch(LibraryBatchAction.DELETE, books) }
            .show()
    }

    private fun confirmBatchRemoval() {
        val books = selectedBooks()
        if (books.isEmpty() || batchRunning) return
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Retirar ${books.size} libros del dispositivo")
            .setMessage("Desaparecerán de la vista del dispositivo. Se conservarán las notas y posiciones; los originales locales permanecerán protegidos hasta confirmar su copia en Drive. El guardado pendiente se reintentará automáticamente.")
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton("Guardar y retirar") { _, _ -> startBookBatch(LibraryBatchAction.REMOVE, books) }
            .show()
    }

    private fun startBookBatch(action: LibraryBatchAction,
        books: List<com.javierrb35.bibliotecaia.data.BookEntity> = selectedBooks()) {
        if (books.isEmpty() || batchRunning || queueSubmitting || importing || pickerOpen) return
        val app = applicationContext
        if (action != LibraryBatchAction.DOWNLOAD &&
            !(action == LibraryBatchAction.REMOVE && SharedLibrary.namedFolderMode(app)) &&
            !checkSharedImportAccess()) return
        val destination = SharedLibrary.uri(app)
        val centralUri = BackupRoutine.centralUri(app)
        if (action == LibraryBatchAction.DELETE && !SharedLibrary.namedFolderMode(app)) return
        if (SharedLibrary.namedFolderMode(app) && destination != null) {
            queueSubmitting = true
            selection.clear()
            renderSelection()
            lifecycleScope.launch {
                try {
                    LibraryBatchQueue.enqueue(app, action, destination, books)
                    if (!isDestroyed) Toast.makeText(this@MainActivity,
                        if (action == LibraryBatchAction.REMOVE)
                            "Retirada solicitada. Guardando copias protegidas en segundo plano."
                        else "Operación en cola. Puedes seguir navegando.", Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (!isDestroyed) Toast.makeText(this@MainActivity,
                        com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo guardar la operación. Reintenta."), Toast.LENGTH_LONG).show()
                } finally { queueSubmitting = false }
            }
            return
        }
        batchRunning = true
        batchAction = action
        cancelBatch = false
        selection.clear()
        renderSelection()
        val status = findViewById<TextView>(R.id.txtBookBatchProgress)
        val progress = findViewById<View>(R.id.bookBatchProgress)
        val cancel = findViewById<View>(R.id.btnCancelBookBatch)
        val importButton = findViewById<View>(R.id.btnImport)
        val centralButton = findViewById<View>(R.id.btnCentralLibrary)
        progress.visibility = View.VISIBLE
        cancel.isEnabled = true
        (cancel as TextView).text = "Detener"
        importButton.isEnabled = false
        // Downloads do not modify the central originals or connection. Browsing
        // the local shelf remains possible even if a provider blocks an I/O call.
        centralButton.isEnabled = action != LibraryBatchAction.REMOVE
        status.text = "${action.label}: 0/${books.size} · conectando…"
        batchJob = lifecycleScope.launch {
            try {
                // A save publishes the normal shared catalogue just once. Report
                // only the requested books, and never claim success on a failed sync.
                var savedHashes: Set<String>? = null
                var saveError: Exception? = null
                val result = if (action == LibraryBatchAction.DOWNLOAD && SharedLibrary.configured(app)) {
                    require(SharedLibrary.uri(app) == destination) { "La biblioteca ha cambiado." }
                    val downloaded = SharedLibrary.downloadBatch(app, db, books.map { it.contentHash }) { done, total, title ->
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            status.text = if (title.isBlank()) "${action.label}: $done/$total"
                                else "${action.label}: $done/$total · ${title.take(60)}"
                        }
                    }
                    LibraryBatch.Result(downloaded.completed, downloaded.failures, 0)
                } else if (action == LibraryBatchAction.REMOVE && SharedLibrary.namedFolderMode(app)) {
                    status.text = "Comprobando los ${books.size} originales seleccionados…"
                    val removed = SharedLibrary.evictSelection(app, db, requireNotNull(destination), books) { cancelBatch }
                    LibraryBatch.Result(removed, emptyList(), books.size - removed)
                } else LibraryBatch.run(books, { cancelBatch }, { done, total ->
                    status.text = "${action.label}: $done/$total"
                }, describe = { it.title }) { book ->
                    require(SharedLibrary.uri(app) == destination &&
                        BackupRoutine.centralUri(app) == centralUri) { "La biblioteca ha cambiado." }
                    val latest = db.bookDao().findById(book.id)
                    require(latest != null && latest.contentHash == book.contentHash) { "El libro ha cambiado." }
                    when (action) {
                        LibraryBatchAction.DOWNLOAD -> {
                            status.text = "Descargando: ${book.title.take(80)}"
                            BackupRoutine.downloadBook(app, db, BuildConfig.VERSION_NAME, book.contentHash)
                            require(db.bookDao().findById(book.id)?.let(CentralCatalogue::local) == true) {
                                "No se confirmó la copia local."
                            }
                        }
                        LibraryBatchAction.SAVE -> {
                            if (savedHashes == null && saveError == null) {
                                try {
                                    val sync = SharedLibrary.publishImports(app, db, requireNotNull(destination),
                                        books.map { it.contentHash }.toSet())
                                    require(sync.errors.isEmpty()) { sync.errors.joinToString(" · ") }
                                    savedHashes = SharedLibrary.libraryHashes(app)
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) { saveError = e }
                            }
                            saveError?.let { throw it }
                            require(book.contentHash in savedHashes.orEmpty()) { "Original compartido no verificado." }
                        }
                        LibraryBatchAction.DELETE -> error("La baja definitiva requiere la carpeta de la biblioteca.")
                        LibraryBatchAction.REMOVE -> BackupRoutine.evictBook(app, db, BuildConfig.VERSION_NAME, book.id)
                    }
                }
                setCentralMode(centralFlow.value.first)
                if (action == LibraryBatchAction.REMOVE) {
                    findViewById<View>(R.id.recentBookCard).visibility = View.GONE
                }
                if (action == LibraryBatchAction.DOWNLOAD && result.completed > 0 &&
                    com.javierrb35.bibliotecaia.catalog.AutoCatalogSettings.newBooksEnabled(app)) {
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.enqueue(
                                app, all = false, ids = books.map { it.id })
                        }
                    } catch (_: Exception) { /* la descarga ya es correcta */ }
                }
                val summary = buildString {
                    append(result.completed).append(" de ").append(books.size).append(" libros completados.")
                    if (result.pending > 0) append("\n").append(result.pending).append(" pendientes; puedes reintentarlos.")
                    for (failure in result.failures.take(8)) append("\n").append(failure)
                    if (result.failures.size > 8) append("\n… y ").append(result.failures.size - 8).append(" errores más.")
                }
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(action.label).setMessage(summary)
                    .setPositiveButton("Aceptar", null).show()
            } catch (e: CancellationException) {
                if (cancelBatch && action == LibraryBatchAction.DOWNLOAD && !isDestroyed)
                    Toast.makeText(this@MainActivity, "Descarga detenida. Se conservan las copias completadas.", Toast.LENGTH_LONG).show()
                throw e
            } catch (e: Exception) {
                if (!isDestroyed) com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(action.label)
                    .setMessage(com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo completar la operación. Puedes reintentar."))
                    .setPositiveButton("Aceptar", null).show()
            } finally {
                batchRunning = false
                refreshRecentCard()
                batchJob = null
                batchAction = null
                progress.visibility = View.GONE
                importButton.isEnabled = true
                centralButton.isEnabled = true
                renderSelection()
            }
        }
    }

    private fun showMissingOriginals() {
        lifecycleScope.launch {
            val missing = LibraryIndex.missing(db, { BackupRoutine.browseHashes(applicationContext) })
            if (missing.isEmpty()) {
                Toast.makeText(this@MainActivity, R.string.central_missing_none, Toast.LENGTH_LONG).show()
                return@launch
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(R.string.central_missing_title)
                .setItems(missing.map { it.title }.toTypedArray()) { _, index ->
                    openDetail(missing[index].id)
                }
                .setNegativeButton(R.string.dialog_cancel, null).show()
        }
    }

    private var searchBack: androidx.activity.OnBackPressedCallback? = null
    private var keyboardVisible = false

    /** Ends the search mode; the focus moves to the screen so the field does not reopen the keyboard. */
    private fun leaveSearch(clearQuery: Boolean) {
        val search = findViewById<EditText>(R.id.txtSearch)
        if (clearQuery) search.text?.clear()
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
        findViewById<View>(R.id.libraryRoot).requestFocus()
        setSearchCompact(search.hasFocus() || !search.text.isNullOrBlank())
    }

    private fun renderNavigationForKeyboard() {
        if (selection.active) return
        findViewById<View>(R.id.mainNavigation).visibility = if (keyboardVisible) View.GONE else View.VISIBLE
    }

    private var controlsCollapsed = false

    /**
     * UX mejora 3: while searching, «Continuar leyendo», the tabs and the reading
     * states step aside so the keyboard leaves room for the results.
     */
    private var searchCompact = false
    private fun setSearchCompact(compact: Boolean) {
        searchBack?.isEnabled = compact
        if (searchCompact == compact) return
        searchCompact = compact
        if (compact) controlsCollapsed = false
        renderTopControls()
    }

    private fun renderTopControls() {
        fun show(visible: Boolean) = if (visible) View.VISIBLE else View.GONE
        findViewById<View>(R.id.libraryQuickActions).visibility = show(!controlsCollapsed && !searchCompact)
        findViewById<View>(R.id.librarySearchControls).visibility = show(!controlsCollapsed)
        findViewById<View>(R.id.scrollShelves).visibility = show(!searchCompact)
    }

    private fun setLibraryControlsCollapsed(collapsed: Boolean) {
        if (selection.active || controlsCollapsed == collapsed) return
        controlsCollapsed = collapsed
        renderTopControls()
        findViewById<ImageButton>(R.id.btnLibraryControls).apply {
            rotation = if (collapsed) 180f else 0f
            contentDescription = getString(if (collapsed) R.string.library_controls_show else R.string.library_controls_hide)
        }
    }

    private fun loadViewMode(): LibraryViewMode {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        return LibraryViewMode.restore(prefs.getString(KEY_VIEW_MODE, null), prefs.getBoolean(KEY_GRID, true))
    }

    private fun applyViewMode(mode: LibraryViewMode) {
        // Large Android font scales need wider book cards instead of clipped 2-column text.
        val minimumWidth = (164f * resources.configuration.fontScale.coerceAtLeast(1f)).toInt()
        val columns = ((resources.configuration.screenWidthDp - 32).coerceAtLeast(1) /
            minimumWidth.coerceAtLeast(1)).coerceIn(1, 6)
        recycler.layoutManager =
            if (mode == LibraryViewMode.GRID) GridLayoutManager(this, columns) else LinearLayoutManager(this)
        adapter.mode = mode
        findViewById<ImageButton>(R.id.btnViewMode).apply {
            setImageResource(when (mode) {
                LibraryViewMode.GRID -> R.drawable.ic_ux_list
                LibraryViewMode.CARDS -> R.drawable.ic_ux_compact
                LibraryViewMode.COMPACT -> R.drawable.ic_ux_grid
            })
            contentDescription = getString(when (mode) {
                LibraryViewMode.GRID -> R.string.action_list
                LibraryViewMode.CARDS -> R.string.library_view_compact
                LibraryViewMode.COMPACT -> R.string.action_grid
            })
        }
    }

    private fun toggleViewMode() {
        val position = (recycler.layoutManager as? LinearLayoutManager)
            ?.findFirstVisibleItemPosition()?.coerceAtLeast(0) ?: 0
        val mode = loadViewMode().next()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_VIEW_MODE, mode.name).apply()
        applyViewMode(mode)
        recycler.scrollToPosition(position)
    }

    private fun checkSharedImportAccess(): Boolean {
        val access = SharedLibrary.writeAccess(applicationContext)
        if (access == SharedWriteAccess.READY) return true
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Biblioteca compartida no disponible")
            .setMessage(access.message)
            .setPositiveButton("Configurar") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java)) }
            .setNegativeButton(android.R.string.cancel, null).show()
        return false
    }

    private fun importBooks(uris: List<Uri>, central: Boolean) {
        if (importing) return
        val app = applicationContext
        if (central && !checkSharedImportAccess()) return
        val destination = if (central) SharedLibrary.uri(app) ?: return else null
        importing = true
        val button = findViewById<View>(R.id.btnImport)
        val label = findViewById<TextView>(R.id.txtImportLabel)
        button.isEnabled = false
        // Keep shelf navigation available during publication.
        label.setText(R.string.bia_importing)
        findViewById<View>(R.id.importProgress).visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val importer = BookImporter(app, db.bookDao())
                val result = BatchImport.run(
                    uris.distinct(), central,
                    importOne = { importer.import(it) },
                    progress = { done, total -> label.text = "$done/$total" },
                    publishVerified = { books ->
                        val target = requireNotNull(destination)
                        label.text = "Guardando originales nuevos en Drive…"
                        val synced = SharedLibrary.publishImports(app, db, target, books.map { it.contentHash }.toSet())
                        require(synced.errors.isEmpty()) { synced.errors.joinToString(" · ") }
                        require(books.all { it.contentHash in SharedLibrary.libraryHashes(app) }) {
                            "No se han confirmado todos los originales en la biblioteca."
                        }
                    },
                    // ADR-010: the device keeps its copy of a book it has just added to read it.
                    removeStaging = { }
                )
                if (result.imported.isNotEmpty()) {
                    if (!SharedLibrary.configured(app))
                        BackupRoutine.refreshOnLibraryOpen(app, BuildConfig.VERSION_NAME)
                    // Catalogar automáticamente los libros nuevos si el usuario lo pidió (#142).
                    if (com.javierrb35.bibliotecaia.catalog.AutoCatalogSettings.newBooksEnabled(app)) {
                        try {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.javierrb35.bibliotecaia.catalog.AutoCatalogQueue.enqueue(
                                    app, all = false, ids = result.imported.map { it.id })
                            }
                        } catch (_: Exception) { /* la importación ya es correcta */ }
                    }
                }
                val text = buildString {
                    append(result.imported.size).append(" de ").append(uris.distinct().size).append(" libros importados")
                    if (central && result.centralError == null && result.imported.isNotEmpty())
                        append(" en la carpeta de la biblioteca; originales verificados.")
                    else if (!central) append(" en el dispositivo.")
                    if (result.centralError != null)
                        append("\nPublicación pendiente o incompleta. Los libros siguen en este dispositivo y se subirán a la biblioteca más adelante: ").append(result.centralError)
                    if (result.failures.isNotEmpty())
                        append("\n").append(result.failures.size).append(" no importados: ").append(result.failures.take(4).joinToString(" · "))
                }
                if (result.centralError != null || result.failures.isNotEmpty())
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Resultado de la importación").setMessage(text)
                        .setPositiveButton("Aceptar", null).show()
                else Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
                setCentralMode(centralFlow.value.first)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Toast.makeText(this@MainActivity, com.javierrb35.bibliotecaia.ui.UserMessage.of(e, getString(R.string.import_error_generic)), Toast.LENGTH_LONG).show()
            } finally {
                importing = false
                refreshRecentCard()
                button.isEnabled = true
                findViewById<View>(R.id.btnCentralLibrary).isEnabled = true
                label.setText(R.string.premium_import)
                findViewById<View>(R.id.importProgress).visibility = View.GONE
            }
        }
    }

    private companion object {
        const val PREFS = "biblioteca_prefs"
        const val KEY_GRID = "view_mode_grid"
        const val KEY_VIEW_MODE = "view_mode_v2"
        const val EXTRA_OPEN_IMPORT = "bibliotecaia.premium_open_import"
        const val STATE_QUERY = "ux_library_query"
        const val SEARCH_DEBOUNCE_MS = 250L
        const val STATE_SHELF = "ux_library_shelf"
        private const val INDEX_CHECK_DELAY_MS = 30_000L
        private const val INDEX_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
        const val EXTRA_COLLECTION_ID = "collection_id"
        const val EXTRA_COLLECTION_NAME = "collection_name"
        val IMPORT_MIME_TYPES = arrayOf(
            "application/epub+zip",
            "application/x-mobipocket-ebook",
            "application/vnd.amazon.ebook"
        )
    }
}
