package com.javierrb35.bibliotecaia.sync

import com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/** The catalogue never embeds an unbounded history. Blocks are immutable,
 * batched, isolated in the existing technical folder and never removed by
 * legacy catalogue compaction. A retry publishes only events not verified remotely.
 */
internal object SharedReadingHistory {
    // In-process cache tied to the actual Room instance and document identity.
    // Unknown modification dates, changed size/identity or expired audits always
    // require a fresh hash check; never persist trust across process/restores.
    private const val AUDIT_MS = 15L * 60 * 1000
    private const val MAX_CACHED_EVENTS = 100_000
    private data class Verified(val item: SharedDocumentStore.Item, val checkedAt: Long,
                                val rows: List<ReadingActivityEntity>)
    private val caches = java.util.WeakHashMap<AppDatabase, LinkedHashMap<String, Verified>>()
    private val lock = kotlinx.coroutines.sync.Mutex()

    suspend fun reconcile(store: SharedStore, db: AppDatabase,
                          listing: List<SharedDocumentStore.Item>): Boolean = lock.withLock {
        require(store.namedOriginals)
        val cache = caches.getOrPut(db) { linkedMapOf() }
        val visible = listing.map { it.uri.toString() }.toSet()
        cache.keys.retainAll(visible)
        val now = android.os.SystemClock.elapsedRealtime()
        fun remember(item: SharedDocumentStore.Item, rows: List<ReadingActivityEntity>) {
            if (item.modifiedAt == null || item.size < 0) return
            cache[item.uri.toString()] = Verified(item, now, rows)
            while (cache.values.sumOf { it.rows.size } > MAX_CACHED_EVENTS && cache.isNotEmpty())
                cache.remove(cache.keys.first())
        }
        val dao = db.readingActivityDao()
        // record() verifies collisions against immutable Room rows. A set of
        // verified IDs suffices; do not retain a second unbounded copy of events.
        val verified = hashSetOf<String>()
        var success = true
        for (item in listing.filter { !it.directory && ReadingHistoryBlocks.isName(it.name) }) {
            coroutineContext.ensureActive()
            try {
                require(item.size <= ReadingHistoryBlocks.MAX_BYTES)
                val cached = cache[item.uri.toString()]?.takeIf {
                    item.modifiedAt != null && it.item == item && now - it.checkedAt in 0 until AUDIT_MS
                }
                if (cached != null) {
                    cached.rows.forEach { verified.add(it.id) }
                    continue
                }
                cache.remove(item.uri.toString())
                val bytes = store.open(item).use { source ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(16384)
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        require(output.size() <= ReadingHistoryBlocks.MAX_BYTES - n)
                        output.write(buffer, 0, n)
                    }
                    output.toByteArray()
                }
                val events = ReadingHistoryBlocks.decode(item.name, bytes)
                dao.record(events)
                events.forEach { verified.add(it.id) }
                remember(item, events)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { success = false }
        }
        // Do not overwrite a damaged or ambiguous same-name document; keep local data.
        val occupied = listing.map { it.name }.toMutableSet()
        try {
            var after = ""
            while (true) {
                coroutineContext.ensureActive()
                val page = dao.pageAfter(after, ReadingHistoryBlocks.MAX_ROWS)
                if (page.isEmpty()) break
                after = page.last().id
                val missing = page.filter { it.id !in verified }
                for (block in ReadingHistoryBlocks.partition(missing)) {
                coroutineContext.ensureActive()
                if (!occupied.add(block.name)) { success = false; continue }
                try {
                    val hash = SharedDocumentStore.hash(block.bytes)
                    val item = store.create(block.name, "application/json", block.bytes.inputStream(),
                        hash, block.bytes.size.toLong())
                    require(store.verify(item, hash, block.bytes.size.toLong()))
                    remember(item, ReadingHistoryBlocks.decode(block.name, block.bytes))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { success = false }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { success = false }
        success
    }
}
