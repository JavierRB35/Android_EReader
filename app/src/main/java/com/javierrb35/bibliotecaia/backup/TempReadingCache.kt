package com.javierrb35.bibliotecaia.backup

import android.content.Context
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Copia local de lectura temporal (lectura bajo demanda). Un original recuperado
 * de la carpeta de la biblioteca se materializa en cacheDir con su SHA-256 ya
 * verificado por la propia recuperación y un renombrado atómico: el nombre
 * final sólo existe completo. La copia nunca se registra en Room, no altera
 * `localPath` y por tanto nunca aparece como descargada; la identidad lógica
 * del libro (id y contentHash) permanece exactamente la de su original.
 *
 * La caché sólo contiene bytes desechables: posiciones, notas, subrayados y
 * demás datos de lectura viven en Room y se sincronizan con los mecanismos
 * existentes, por lo que limpiarla nunca pierde información.
 */
object TempReadingCache {
    internal const val DIR_NAME = "reading-cache"
    private const val FILE_PREFIX = "bia-temp-"
    private const val FILE_SUFFIX = ".bin"
    private const val PART_SUFFIX = ".part"
    // Razonable para docenas de libros; cacheDir es privado de la aplicación.
    internal const val LIMIT_BYTES = 512L * 1024 * 1024
    // Ventana durante la cual una copia recién publicada nunca se expulsa:
    // cubre el intervalo entre la recuperación y el pineo del lector.
    private const val GRACE_MS = 60_000L

    // Pines de proceso: lectores activos protegen su copia de la limpieza.
    private val pins = ConcurrentHashMap<String, Int>()
    // Vuelo único por hash: una segunda petición concurrente reutiliza la primera.
    private val flights = ConcurrentHashMap<String, Mutex>()
    // Partials en curso en este proceso; los huérfanos de cierres previos se barren.
    private val activeParts = ConcurrentHashMap.newKeySet<String>()

    fun directory(cacheDir: File): File = File(cacheDir, DIR_NAME)

    fun fileFor(cacheDir: File, contentHash: String): File =
        File(directory(cacheDir), FILE_PREFIX + contentHash + FILE_SUFFIX)

    /** Una copia publicada superó la verificación SHA-256 de su recuperación
     * antes del renombrado atómico; con la identidad por hash basta revalidar
     * la longitud, sin releer el archivo completo en cada apertura. */
    fun valid(cacheDir: File, contentHash: String, sizeBytes: Long): Boolean {
        val file = fileFor(cacheDir, contentHash)
        return file.isFile && file.length() == sizeBytes
    }

    /** Marca una copia temporal como usada por un lector activo. */
    fun pin(contentHash: String) {
        pins.merge(contentHash, 1, Int::plus)
    }

    /** Libera el pin del último uso; la limpieza podrá retirarla después. */
    fun unpin(contentHash: String) {
        pins.compute(contentHash) { _, count -> if (count == null || count <= 1) null else count - 1 }
    }

    internal fun pinned(contentHash: String): Boolean = pins.containsKey(contentHash)

    /** Un original temporal que no se puede abrir (dañado en reposo) se
     * descarta para que el próximo «Leer» lo recupere de nuevo. */
    fun invalidate(context: Context, contentHash: String) {
        fileFor(context.applicationContext.cacheDir, contentHash).delete()
    }

    /** Copia temporal válida de un libro, o null si no existe. */
    fun cached(cacheDir: File, book: BookEntity): File? =
        fileFor(cacheDir, book.contentHash).takeIf { valid(cacheDir, book.contentHash, book.sizeBytes) }

    /**
     * Publica una copia temporal verificada: escribe en un partial único,
     * comprueba la longitud esperada y renombra atómicamente al nombre final.
     * Una cancelación o interrupción elimina el partial y jamás deja un
     * archivo final incompleto. [write] debe volcar y verificar (SHA-256) el
     * original en el archivo recibido.
     */
    internal fun publish(cacheDir: File, contentHash: String, sizeBytes: Long,
                         write: (File) -> Unit): File {
        val dir = directory(cacheDir)
        check(dir.isDirectory || dir.mkdirs()) { "No se puede preparar la caché de lectura." }
        val target = fileFor(cacheDir, contentHash)
        val part = File(dir, target.name + "-" + UUID.randomUUID() + PART_SUFFIX)
        check(activeParts.add(part.name)) { "Ya hay una recuperación temporal en curso." }
        try {
            write(part)
            require(part.isFile && part.length() == sizeBytes) {
                "El original recuperado está incompleto."
            }
            // El nombre final nunca existió sin verificar: sustituye sólo un
            // resto defendivo de una versión anterior del mismo hash.
            if (target.exists()) target.delete()
            require(part.renameTo(target)) { "No se puede guardar la copia temporal." }
        } finally {
            activeParts.remove(part.name)
            part.delete()
        }
        return target
    }

    /**
     * Limpieza segura: retira los partials huérfanos de sesiones interrumpidas
     * y aplica el límite de espacio eliminando primero las copias más antiguas.
     * Nunca toca las copias con lectores activos (pineadas) ni las publicadas
     * hace menos de la ventana de gracia, ni ningún dato de Room o de Drive.
     */
    fun sweep(cacheDir: File, limitBytes: Long = LIMIT_BYTES): Int {
        val dir = directory(cacheDir)
        val files = dir.listFiles().orEmpty().filter { it.isFile }
        var removed = 0
        for (part in files.filter { it.name.endsWith(PART_SUFFIX) }) {
            if (part.name !in activeParts && part.delete()) removed++
        }
        val pinnedFiles = pins.keys.map { FILE_PREFIX + it + FILE_SUFFIX }.toSet()
        val now = System.currentTimeMillis()
        val published = files.filter { it.name.startsWith(FILE_PREFIX) && it.name.endsWith(FILE_SUFFIX) }
            .map { it to it.length() }
            .filterNot { (file, _) -> file.name in pinnedFiles }
            .sortedBy { (file, _) -> file.lastModified() }
        var total = published.sumOf { (_, length) -> length }
        for ((file, length) in published) {
            if (total <= limitBytes) break
            // Una copia recién recuperada aún sin pinear no se expulsa.
            if (now - file.lastModified() < GRACE_MS) continue
            if (file.delete()) {
                total -= length
                removed++
            }
        }
        return removed
    }

    /** La copia temporal es redundante cuando ya existe el original permanente;
     * se retira salvo que un lector activo la esté usando. */
    fun retire(cacheDir: File, contentHashes: Collection<String>) {
        for (hash in contentHashes) {
            if (!pinned(hash)) fileFor(cacheDir, hash).delete()
        }
    }

    /**
     * Resuelve un original legible para [book]: la copia local permanente si
     * existe, y si no una copia temporal válida. Null cuando no hay ninguna
     * de las dos. Refresca el uso de la copia temporal para la limpieza LRU.
     */
    fun resolve(context: Context, book: BookEntity): File? {
        if (book.localPath.isNotBlank()) {
            val local = File(book.localPath)
            if (local.isFile) return local
        }
        val app = context.applicationContext
        if (!valid(app.cacheDir, book.contentHash, book.sizeBytes)) return null
        val temp = fileFor(app.cacheDir, book.contentHash)
        runCatching { temp.setLastModified(System.currentTimeMillis()) }
        return temp
    }

    /**
     * Recuperación bajo demanda: devuelve una copia temporal verificada del
     * original, reutilizando una válida si existe y sin crear jamás una copia
     * permanente. Dos aperturas simultáneas del mismo libro no duplican la
     * transferencia: la segunda espera el vuelo único y reutiliza el resultado.
     */
    suspend fun fetch(context: Context, database: AppDatabase, version: String,
                      book: BookEntity, onPhase: suspend (String) -> Unit = {}): File =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val cacheDir = app.cacheDir
            val target = fileFor(cacheDir, book.contentHash)
            if (valid(cacheDir, book.contentHash, book.sizeBytes)) return@withContext target
            val flight = flights.computeIfAbsent(book.contentHash) { Mutex() }
            flight.withLock {
                if (valid(cacheDir, book.contentHash, book.sizeBytes)) return@withContext target
                if (com.javierrb35.bibliotecaia.sync.SharedLibrary.configured(app)) {
                    com.javierrb35.bibliotecaia.sync.SharedLibrary
                        .fetchTemp(app, database, book, onPhase)
                } else {
                    BackupRoutine.fetchTemp(app, database, version, book, onPhase)
                }
                require(valid(cacheDir, book.contentHash, book.sizeBytes)) {
                    "No se ha podido verificar el original recuperado."
                }
                sweep(cacheDir)
            }
            target
        }
}
