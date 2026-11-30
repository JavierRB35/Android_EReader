package com.javierrb35.bibliotecaia.sync

import com.javierrb35.bibliotecaia.backup.ReadingHistoryBlocks
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** The catalogue never embeds an unbounded history. Blocks are immutable,
 * batched, isolated in the existing technical folder and never removed by
 * legacy catalogue compaction. A retry publishes only events not verified remotely.
 */
internal object SharedReadingHistory {
    suspend fun reconcile(store: SharedStore, db: AppDatabase,
                          listing: List<SharedDocumentStore.Item>): Boolean {
        require(store.namedOriginals)
        val dao = db.readingActivityDao()
        val verified = mutableMapOf<String, ReadingActivityEntity>()
        var success = true
        for (item in listing.filter { !it.directory && ReadingHistoryBlocks.isName(it.name) }) {
            coroutineContext.ensureActive()
            try {
                require(item.size <= ReadingHistoryBlocks.MAX_BYTES)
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
                require(events.all { verified[it.id] == null || verified[it.id] == it })
                dao.record(events)
                events.forEach { verified[it.id] = it }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { success = false }
        }
        val missing = dao.all().filter { verified[it.id] != it }
        if (missing.isEmpty()) return success
        // Do not overwrite a damaged or ambiguous same-name document; keep local data.
        val occupied = listing.map { it.name }.toMutableSet()
        try {
            for (block in ReadingHistoryBlocks.partition(missing)) {
                coroutineContext.ensureActive()
                if (!occupied.add(block.name)) { success = false; continue }
                try {
                    val hash = SharedDocumentStore.hash(block.bytes)
                    val item = store.create(block.name, "application/json", block.bytes.inputStream(),
                        hash, block.bytes.size.toLong())
                    require(store.verify(item, hash, block.bytes.size.toLong()))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { success = false }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { success = false }
        return success
    }
}
