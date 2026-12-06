package com.javierrb35.bibliotecaia.catalog

import android.content.Context
import android.util.AtomicFile
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.javierrb35.bibliotecaia.ai.AiClients
import com.javierrb35.bibliotecaia.ai.AiFallbackRouter
import com.javierrb35.bibliotecaia.ai.BookCatalog
import com.javierrb35.bibliotecaia.backup.CentralCatalogue
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookClassificationEntity
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Cola persistente de catalogación automática (Issue #142). Igual que la cola
 * de operaciones de biblioteca: la selección inmutable vive en almacenamiento
 * privado (el Data de WorkManager está limitado a 10 KB) y una única cadena
 * serializa las peticiones, sobrevive a reinicios y se reanuda sola.
 */
internal object AutoCatalogQueue {
    const val TAG = "auto-catalog-v1"
    const val TOTAL = "auto-catalog-total:"
    const val ORDER = "auto-catalog-order:"
    const val LABEL = "Catalogación automática"
    fun explicitTag(bookId: String) = "auto-catalog-book:$bookId"
    private val submissionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enqueueMutex = Mutex()

    /** Cancelling a screen awaiting this Deferred never cancels the submission. */
    fun submitExplicit(context: Context, bookId: String): Deferred<UUID> {
        val app = context.applicationContext
        return submissionScope.async { enqueue(app, all = false, ids = listOf(bookId), explicit = true) }
    }

    data class Request(val all: Boolean, val ids: List<String>, val explicit: Boolean = false) {
        fun encode(): String = JSONObject()
            .put("all", all)
            .put("explicit", explicit)
            .put("ids", JSONArray(ids))
            .toString()

        companion object {
            fun decode(raw: String): Request {
                val json = JSONObject(raw)
                val ids = json.getJSONArray("ids")
                return Request(json.getBoolean("all"), (0 until ids.length()).map { ids.getString(it) },
                    json.optBoolean("explicit", false))
            }
        }
    }

    private fun folder(context: Context) = File(context.filesDir, "auto-catalog").apply {
        if (!isDirectory) mkdirs()
        check(isDirectory) { "No se pudo preparar la cola de catalogación." }
    }
    private fun requestFile(context: Context, id: UUID) = File(folder(context), "$id.json")
    private fun stopFile(context: Context, id: UUID) = File(folder(context), "$id.stop")
    fun stopped(context: Context, id: UUID) = stopFile(context, id).exists()
    fun stop(context: Context, id: UUID) { stopFile(context, id).createNewFile() }
    fun read(context: Context, id: UUID): Request = Request.decode(
        AtomicFile(requestFile(context, id)).readFully().toString(Charsets.UTF_8))
    fun clean(context: Context, id: UUID) {
        AtomicFile(requestFile(context, id)).delete()
        stopFile(context, id).delete()
        clearVisited(context, id)
    }

    suspend fun enqueue(context: Context, all: Boolean, ids: List<String>, explicit: Boolean = false): UUID =
        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            enqueueMutex.withLock {
                val app = context.applicationContext
                require(all || ids.isNotEmpty()) { "No hay libros seleccionados." }
                require(!explicit || (!all && ids.distinct().size == 1)) { "La clasificación explícita requiere un libro." }
                val manager = WorkManager.getInstance(app)
                val singleTag = if (explicit) explicitTag(ids.distinct().single()) else null
                if (singleTag != null) {
                    manager.getWorkInfosByTag(singleTag).get().firstOrNull { !it.state.isFinished }
                        ?.let { return@withLock it.id }
                }
                val work = OneTimeWorkRequestBuilder<AutoCatalogWorker>()
                    .addTag(TAG)
                    .apply { if (singleTag != null) addTag(singleTag) }
                    .addTag(TOTAL + (if (all) -1 else ids.size))
                    .addTag(ORDER + System.currentTimeMillis())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
                    .keepResultsForAtLeast(1, TimeUnit.DAYS)
                    .build()
                val file = AtomicFile(requestFile(app, work.id))
                val stream = file.startWrite()
                try {
                    stream.write(Request(all, ids.distinct(), explicit).encode().toByteArray(Charsets.UTF_8))
                    file.finishWrite(stream)
                } catch (e: Exception) {
                    file.failWrite(stream)
                    throw e
                }
                manager.enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, work)
                    .result.get()
                work.id
            }
        }

    // Persist the IDs visited by this specific request, including pending and failed
    // attempts. A later explicit request may retry them; a WorkManager continuation
    // must advance past them even if the engine did not mark them CLASSIFIED.
    private fun checkpoint(context: Context) =
        context.getSharedPreferences("auto_catalog_checkpoints", Context.MODE_PRIVATE)

    internal fun visited(context: Context, id: UUID): Set<String> =
        checkpoint(context).getStringSet(id.toString(), emptySet()).orEmpty().toSet()

    internal fun markVisited(context: Context, id: UUID, bookId: String) {
        val next = visited(context, id) + bookId
        check(checkpoint(context).edit().putStringSet(id.toString(), next).commit()) {
            "No se pudo guardar el avance de catalogación."
        }
    }

    internal fun clearVisited(context: Context, id: UUID) {
        checkpoint(context).edit().remove(id.toString()).apply()
    }

    fun order(info: androidx.work.WorkInfo): Long =
        info.tags.firstOrNull { it.startsWith(ORDER) }?.removePrefix(ORDER)?.toLongOrNull() ?: 0L

    fun total(info: androidx.work.WorkInfo): Int =
        info.tags.firstOrNull { it.startsWith(TOTAL) }?.removePrefix(TOTAL)?.toIntOrNull() ?: 0
}

/** Error de configuración IA que no merece más intentos en esta ejecución. */
private class AiConfigurationError(cause: Throwable) : Exception(cause.message, cause)

/** Avance de una invocación del worker. */
private data class Batch(
    val processed: Int, val skipped: Int, val failures: List<String>,
    val stopped: Boolean, val remaining: Boolean,
)

/**
 * Cataloga por lotes sin bloquear la aplicación: reutiliza la sesión de
 * lectura del almacén compartido, llama a la IA con el enrutado de proveedores BYOK
 * existente y escribe solo huecos (contrato #142). Cancelable mediante
 * marcador, reanudable (las fichas ya clasificadas se omiten) e idempotente.
 */
class AutoCatalogWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    companion object {
        /** Tiempo máximo por invocación antes de reanudar en un reintento. */
        private const val DEADLINE_MS = 240_000L
        /** Máximo de fichas por invocación. */
        private const val BATCH_LIMIT = 24
        /** Fallos IA transitorios consecutivos tras los que se aplaza la IA. */
        private const val MAX_AI_FAILURES = 3
        private const val RETRY_PREFS = "auto_catalog_v1"
        private const val RETRY_BACKOFF_MS = 5 * 60_000L
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val db = AppDatabase.get(app)
        val request = AutoCatalogQueue.read(app, id)
        val books = scope(db, request)
        if (request.explicit && books.isEmpty()) {
            return@withContext Result.success(workDataOf(
                "summary" to "El libro ya no está disponible.", "classification_result" to "FAILED"))
        }
        val total = books.size
        val visited = AutoCatalogQueue.visited(app, id).toMutableSet()
        var processed = 0
        var skipped = 0
        var failures = emptyList<String>()
        var stopped = false
        var remaining = false
        fun stoppedNow() = AutoCatalogQueue.stopped(app, id)

        val ask = buildAsk(app)
        var aiDisabled = ask == null
        var transientAiFailures = 0
        val retry = app.getSharedPreferences(RETRY_PREFS, Context.MODE_PRIVATE)

        val localOnly: suspend (BookEntity, File) -> File? = { book, _ ->
            val file = File(book.localPath)
            if (CentralCatalogue.local(book) && file.isFile) file else null
        }

        suspend fun runBatch(originalFor: suspend (BookEntity, File) -> File?): Batch {
            val engine = AutoCatalogEngine(db)
            var done = 0
            var attempted = 0
            var skip = 0
            val failed = mutableListOf<String>()
            val deadline = android.os.SystemClock.elapsedRealtime() + DEADLINE_MS
            for (book in books) {
                coroutineContext.ensureActive()
                if (stoppedNow()) return Batch(done, skip, failed, true, true)
                if (book.id in visited) continue
                if (android.os.SystemClock.elapsedRealtime() >= deadline || attempted >= BATCH_LIMIT) {
                    return Batch(done, skip, failed, false, true)
                }
                // Las fichas ya clasificadas no se reprocesan (idempotencia).
                if (!request.explicit && engine.alreadyClassified(book.id)) {
                    skip++
                    continue
                }
                if (!request.explicit && System.currentTimeMillis() < retry.getLong("retry:" + book.contentHash, 0L)) {
                    skip++
                    continue
                }
                setProgress(workDataOf(
                    "done" to visited.size, "total" to books.size,
                    "phase" to book.title.take(180).ifBlank { book.fileName }))
                attempted++
                var temp: File? = null
                try {
                    val hasSynopsis = request.explicit && db.synopsisDao().byBook(book.id)?.text?.isNotBlank() == true
                    val original = if (book.format.name == "PDF" || hasSynopsis) null else {
                        val target = File.createTempFile("catalog-original-", ".tmp", app.cacheDir)
                        temp = target
                        originalFor(book, target)
                    }
                    val outcome = engine.process(book, original, if (aiDisabled) null else ask, explicit = request.explicit)
                    if (outcome == AutoCatalogEngine.Outcome.PROCESSED) {
                        done++
                        retry.edit().remove("retry:" + book.contentHash).apply()
                    } else if (outcome == AutoCatalogEngine.Outcome.SKIPPED) {
                        skip++
                    } else {
                        failed.add(book.title.take(100))
                        retry.edit().putLong("retry:" + book.contentHash,
                            System.currentTimeMillis() + RETRY_BACKOFF_MS).apply()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: AiConfigurationError) {
                    // La clave o el modelo no sirven: seguir sin IA en esta ejecución.
                    aiDisabled = true
                    failed.add(book.title.take(100) + ": IA no disponible (" + (e.message ?: "") + ")")
                } catch (e: Exception) {
                    // Cuota/red caída: aplazar este libro y, si se repite, la IA entera.
                    transientAiFailures++
                    failed.add(book.title.take(100) + ": " + (e.message ?: "No se pudo catalogar."))
                    retry.edit().putLong("retry:" + book.contentHash,
                        System.currentTimeMillis() + RETRY_BACKOFF_MS).apply()
                    if (transientAiFailures >= MAX_AI_FAILURES) aiDisabled = true
                } finally {
                    temp?.delete()
                }
                AutoCatalogQueue.markVisited(app, id, book.id)
                visited.add(book.id)
            }
            return Batch(done, skip, failed, false, false)
        }

        val hasSavedSynopsis = request.explicit && books.singleOrNull()?.let {
            db.synopsisDao().byBook(it.id)?.text?.isNotBlank() == true
        } == true
        val batch = if (hasSavedSynopsis) runBatch(localOnly)
            else SharedLibrary.withStoreSession(app) { originalFor -> runBatch(originalFor) }
                ?: runBatch(localOnly)
        processed = batch.processed
        skipped = batch.skipped
        failures = batch.failures
        stopped = batch.stopped
        remaining = batch.remaining

        // Publicar argumentos, categorías y etiquetas nuevos a los otros
        // dispositivos por el mecanismo de sincronización existente.
        if (processed > 0 && SharedLibrary.configured(app)) {
            runCatching { SharedLibrary.schedule(app, immediate = true) }
        }

        // Cada reintento procesa otro tramo; el tope evita bucles infinitos si
        // un proveedor o el almacén quedaran bloqueados indefinidamente.
        if (remaining && !stopped && runAttemptCount < 60) {
            // Reanudación automática del resto del lote.
            setProgress(workDataOf("done" to visited.size, "total" to total, "phase" to "reanudando…"))
            return@withContext Result.retry()
        }

        val review = rowsIn(db, books, BookClassificationEntity.STATUS_REVIEW)
        val classified = books.count { book ->
            db.classificationDao().byBook(book.id)?.status == BookClassificationEntity.STATUS_CLASSIFIED &&
                AutoCatalogEngine(db).alreadyClassified(book.id)
        }
        val pending = (total - classified - review).coerceAtLeast(0)
        val summary = buildString {
            append(classified).append(" de ").append(total).append(" libros clasificados")
            if (remaining && !stopped) append("; límite de ejecución alcanzado")
            append('.')
            if (stopped) append(" Detenida: vuelve a lanzar la catalogación para reanudar.")
            if (review > 0) append(" ").append(review).append(" pendientes de revisión.")
            if (pending > 0) append(" ").append(pending)
                .append(" pendientes de catalogar (datos insuficientes, IA no disponible o fallo recuperable).")
            if (aiDisabled) append(" IA no disponible; comprueba las claves en Ajustes.")
            failures.take(5).forEach { append("\n").append(it.take(180)) }
        }
        val explicitResult = if (request.explicit) {
            if (stopped || failures.isNotEmpty() || aiDisabled || processed == 0) "FAILED"
            else books.singleOrNull()?.let { db.classificationDao().byBook(it.id)?.status } ?: "FAILED"
        } else ""
        AutoCatalogQueue.clearVisited(app, id)
        Result.success(workDataOf("summary" to summary.take(1800), "done" to classified,
            "classification_result" to explicitResult))
    }

    private suspend fun scope(db: AppDatabase, request: AutoCatalogQueue.Request): List<BookEntity> =
        if (request.all) db.backupDao().booksAll().sortedBy { it.title.lowercase() }
        else request.ids.mapNotNull { db.bookDao().findById(it) }

    private suspend fun rowsIn(db: AppDatabase, books: List<BookEntity>, status: String): Int {
        val ids = books.map { it.id }.toSet()
        return db.classificationDao().all().count { it.bookId in ids && it.status == status }
    }

    /** Adaptador IA con el mismo enrutado y consentimiento que la ficha manual. */
    private fun buildAsk(app: Context):
        (suspend (question: String, fragments: List<String>) -> AiClients.Answer)? {
        if (!AiFallbackRouter.hasConfigured(app)) return null
        return { question, fragments ->
            try {
                AiFallbackRouter.askConfigured(app, question, fragments, emptyList(),
                    systemInstruction = BookCatalog.SYSTEM_INSTRUCTION)
            } catch (e: AiClients.AiException) {
                when (e.kind) {
                    AiClients.AiErrorKind.INVALID_KEY, AiClients.AiErrorKind.PERMISSION,
                    AiClients.AiErrorKind.MODEL, AiClients.AiErrorKind.PARSE,
                    AiClients.AiErrorKind.REQUEST -> throw AiConfigurationError(e)
                    else -> throw e
                }
            }
        }
    }
}
