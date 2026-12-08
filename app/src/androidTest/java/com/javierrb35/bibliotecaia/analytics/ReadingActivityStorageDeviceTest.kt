package com.javierrb35.bibliotecaia.analytics

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReadingActivityStorageDeviceTest {
    private inline fun <T> AppDatabase.withClosed(block: (AppDatabase) -> T): T =
        try { block(this) } finally { close() }

    private val hash = "a".repeat(64)
    private fun event(id: String = "event-1", start: Long = 1000, end: Long = 2000) =
        ReadingActivityEntity(id, "session-1", hash, "device-1", start, end,
            "Europe/Madrid", "VISUAL_ESTIMATED")

    @Test fun v7MigrationPreservesCataloguePositionAndHistorySurvivesReopen() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val name = "analytics-migration-${UUID.randomUUID()}.db"
        val file = app.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            // Recreate the exact committed v7 schema, not a downgraded v8 database.
            val schema = instrumentation.context.assets
                .open("com.javierrb35.bibliotecaia.data.AppDatabase/7.json")
                .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val table = entities.getJSONObject(i)
                    val tableName = table.getString("tableName")
                    sql.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", tableName))
                    val indices = table.getJSONArray("indices")
                    for (j in 0 until indices.length()) {
                        sql.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName))
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) sql.execSQL(setup.getString(i))
                sql.execSQL("INSERT INTO books (id,title,format,fileName,localPath,contentHash,sizeBytes,addedAt,readingStatus,favorite,progress) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any>("book-local-id", "Libro de prueba", "EPUB", "book.epub", "", hash, 1, 1, "READING", 0, 0.5))
                sql.execSQL("INSERT INTO reading_positions (bookId,locator,progress,updatedAt) VALUES (?,?,?,?)",
                    arrayOf<Any>("book-local-id", "locator-original", 0.5, 123))
                sql.version = 7
            }
            fun open() = Room.databaseBuilder(app, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9, AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11).build()
            open().withClosed { db ->
                assertEquals("Libro de prueba", db.bookDao().findById("book-local-id")?.title)
                db.openHelper.readableDatabase.query("SELECT locator FROM reading_positions WHERE bookId='book-local-id'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("locator-original", it.getString(0))
                }
                val dao = db.readingActivityDao()
                assertTrue(dao.forBook(hash).isEmpty())
                dao.record(listOf(event(), event()))
                assertEquals(listOf(event()), dao.forBook(hash))
                // History does not require a live local catalogue UUID.
                dao.record(listOf(event("other").copy(bookHash = "b".repeat(64))))
                assertEquals(1, dao.forBook("b".repeat(64)).size)
            }
            open().withClosed { db ->
                assertEquals(listOf(event()), db.readingActivityDao().forBook(hash))
                assertEquals(11, db.openHelper.readableDatabase.version)
                assertTrue(db.readingAnalyticsEditDao().all().isEmpty())
            }
        } finally {
            app.deleteDatabase(name)
        }
    }

    @Test fun v8ToV10PreservesPublishedReadingStatusAndNewEvidenceAcrossReopen() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val name = "analytics-v9-${UUID.randomUUID()}.db"
        val file = app.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            val schema = instrumentation.context.assets
                .open("com.javierrb35.bibliotecaia.data.AppDatabase/8.json")
                .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val table = entities.getJSONObject(i)
                    val tableName = table.getString("tableName")
                    sql.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", tableName))
                    val indices = table.getJSONArray("indices")
                    for (j in 0 until indices.length())
                        sql.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) sql.execSQL(setup.getString(i))
                sql.execSQL("INSERT INTO books (id,title,format,fileName,localPath,contentHash,sizeBytes,addedAt,readingStatus,favorite,progress,readingStatusUpdatedAt) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any>("published-book", "Libro publicado", "EPUB", "book.epub", "", hash, 1, 1, "WANT_TO_READ", 1, 0.25, 1234L))
                sql.execSQL("INSERT INTO reading_positions (bookId,locator,progress,updatedAt) VALUES (?,?,?,?)",
                    arrayOf<Any>("published-book", "locator-publicado", 0.25, 123L))
                sql.version = 8
            }
            fun open() = Room.databaseBuilder(app, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_8_9, AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11).build()
            val observed = event("observed", 2000, 3000).copy(advance =
                com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence("b".repeat(64), 100, 200).encode())
            open().withClosed { db ->
                val book = requireNotNull(db.bookDao().findById("published-book"))
                assertEquals("WANT_TO_READ", book.readingStatus.name)
                assertEquals(1234L, book.readingStatusUpdatedAt)
                assertTrue(book.favorite)
                assertEquals(0.25f, book.progress, 0.001f)
                db.openHelper.readableDatabase.query("SELECT locator FROM reading_positions WHERE bookId='published-book'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("locator-publicado", it.getString(0))
                }
                db.readingActivityDao().record(listOf(event("legacy"), observed))
            }
            open().withClosed { db ->
                assertEquals(11, db.openHelper.readableDatabase.version)
                assertEquals(event("legacy"), db.readingActivityDao().find("legacy"))
                assertNull(db.readingActivityDao().find("legacy")?.advance)
                assertEquals(1234L, db.bookDao().findById("published-book")?.readingStatusUpdatedAt)
                assertEquals(observed, db.readingActivityDao().find("observed"))
            }
        } finally { app.deleteDatabase(name) }
    }


    @Test fun bothV9SchemasUpgradeToV10WithoutLosingYearsOrAnalytics() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        for (preview in listOf(false, true)) {
            val name = "analytics-v9-union-${UUID.randomUUID()}.db"
            val file = app.getDatabasePath(name)
            file.parentFile?.mkdirs()
            val asset = if (preview) "analytics-preview-v9.json"
                else "com.javierrb35.bibliotecaia.data.AppDatabase/9.json"
            val schema = instrumentation.context.assets.open(asset).bufferedReader()
                .use { JSONObject(it.readText()).getJSONObject("database") }
            try {
                SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
                    val entities = schema.getJSONArray("entities")
                    for (i in 0 until entities.length()) {
                        val entity = entities.getJSONObject(i)
                        val table = entity.getString("tableName")
                        sql.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                        val indices = entity.getJSONArray("indices")
                        for (j in 0 until indices.length())
                            sql.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (i in 0 until setup.length()) sql.execSQL(setup.getString(i))
                    sql.execSQL("INSERT INTO books (id,title,format,fileName,localPath,contentHash,sizeBytes,addedAt,readingStatus,favorite,progress,readingStatusUpdatedAt) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                        arrayOf<Any>("fixture", "Libro", "EPUB", "book.epub", "", hash, 1, 1, "FINISHED", 1, 0.75, 1234L))
                    sql.execSQL("INSERT INTO reading_positions (bookId,locator,progress,updatedAt) VALUES (?,?,?,?)",
                        arrayOf<Any>("fixture", "locator-v9", 0.75, 123L))
                    if (preview) {
                        sql.execSQL("INSERT INTO reading_activity (id,sessionId,bookHash,deviceKey,startMs,endMs,zoneId,modality) VALUES (?,?,?,?,?,?,?,?)",
                            arrayOf<Any>("event-1", "session-1", hash, "device-1", 1000L, 2000L, "Europe/Madrid", "VISUAL_ESTIMATED"))
                        val goal = com.javierrb35.bibliotecaia.data.ReadingGoalSettings(180, java.time.LocalDate.of(2026, 12, 1),
                            java.time.LocalDate.of(2026, 12, 31), 75, emptySet())
                        sql.execSQL("INSERT INTO reading_analytics_edits (id,kind,payload,revision,writer) VALUES (?,?,?,?,?)",
                            arrayOf<Any>("goal", "GOAL", goal.encode(), 1L, "preview"))
                    } else {
                        sql.execSQL("UPDATE books SET originalPublicationYear=1813, publicationYear=2020, publicationYearChecked=1 WHERE id='fixture'")
                    }
                    sql.version = 9
                }
                fun open() = Room.databaseBuilder(app, AppDatabase::class.java, name)
                    .addMigrations(AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11).build()
                repeat(2) {
                    open().withClosed { db ->
                        assertEquals(11, db.openHelper.readableDatabase.version)
                        val book = requireNotNull(db.bookDao().findById("fixture"))
                        assertEquals("FINISHED", book.readingStatus.name)
                        assertTrue(book.favorite)
                        assertEquals(1234L, book.readingStatusUpdatedAt)
                        assertEquals(0.75f, book.progress, 0.001f)
                        db.openHelper.readableDatabase.query("SELECT locator FROM reading_positions WHERE bookId='fixture'").use {
                            assertTrue(it.moveToFirst())
                            assertEquals("locator-v9", it.getString(0))
                        }
                        if (preview) {
                            assertNull(book.originalPublicationYear)
                            assertNull(book.publicationYear)
                            assertFalse(book.publicationYearChecked)
                            assertEquals(event(), db.readingActivityDao().find("event-1"))
                            assertEquals("preview", db.readingAnalyticsEditDao().find("goal")?.writer)
                        } else {
                            assertEquals(1813, book.originalPublicationYear)
                            assertEquals(2020, book.publicationYear)
                            assertTrue(book.publicationYearChecked)
                            assertTrue(db.readingActivityDao().all().isEmpty())
                            assertTrue(db.readingAnalyticsEditDao().all().isEmpty())
                        }
                    }
                }
            } finally { app.deleteDatabase(name) }
        }
    }

    @Test fun traversalCoverageUnionsConcurrentDevicesAndOnlyCountsDisjointRepetition() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val day = java.time.LocalDate.of(2026, 11, 30)
            val zone = java.time.ZoneId.of("UTC")
            val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            fun row(id: String, device: String, session: String, time: Long, lo: Int, hi: Int) =
                event(id, start + time, start + time + 10_000).copy(deviceKey = device,
                    sessionId = session, advance = com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence(
                        "b".repeat(64), lo, hi).encode())
            val rows = listOf(row("a", "A", "A1", 10_000, 0, 100),
                row("b", "B", "B1", 12_000, 0, 100),
                row("c", "A", "A1", 30_000, 50, 150),
                row("d", "B", "B2", 60_000, 125, 175))
            db.readingActivityDao().record(rows + rows)
            val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
                null, ReadingDashboardView.Mode.READING)
            val summary = ReadingSummary.load(app, db, emptyList(), scope, zone, null).current
            assertEquals(175L, summary.advanceUnits)
            assertEquals(75L, summary.repeatedUnits)
            assertNull("Concurrent traversal observations must not invent a rate", summary.advanceRateSampleMs)
            val exclusion = com.javierrb35.bibliotecaia.data.ReadingActivityCorrection(
                com.javierrb35.bibliotecaia.data.ReadingActivityCorrection.Action.EXCLUDE)
            db.readingAnalyticsEditDao().merge(listOf(com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit(
                "event:c", "CORRECTION", exclusion.encode(), 1, "writer")))
            val corrected = ReadingSummary.load(app, db, emptyList(), scope, zone, null).current
            assertEquals(150L, corrected.advanceUnits)
            assertEquals(0L, corrected.repeatedUnits)
            assertEquals(rows[2], db.readingActivityDao().find("c"))
            val empty = ReadingSummary.load(app, db, emptyList(), scope.copy(
                window = ReadingDashboardFacts.Window(day.minusDays(1), day)), zone, null).current
            assertNull(empty.advanceUnits)
        }
    }

    @Test fun traversalRateUsesOnlyCompleteNonOverlappingEvidence(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val day = java.time.LocalDate.of(2026, 11, 30)
            val zone = java.time.ZoneId.of("UTC")
            val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            fun row(id: String, offset: Long, lo: Int, hi: Int) =
                event(id, start + offset, start + offset + 10_000).copy(
                    advance = com.javierrb35.bibliotecaia.data.ReadingAdvanceEvidence(
                        "b".repeat(64), lo, hi).encode())
            val first = row("rate-a", 10_000, 0, 100)
            val second = row("rate-b", 20_000, 100, 150)
            // Other modalities and legacy visual events do not supply a denominator.
            val listen = event("rate-listen", start + 40_000, start + 70_000).copy(modality = "LISTENING")
            val legacy = event("rate-legacy", start + 80_000, start + 100_000)
            db.readingActivityDao().record(listOf(first, second, listen, legacy))
            val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
                null, ReadingDashboardView.Mode.READING)
            val summary = ReadingSummary.load(app, db, emptyList(), scope, zone, null)
            assertEquals(150L, summary.current.advanceUnits)
            assertEquals(20_000L, summary.current.advanceRateSampleMs)
            assertEquals(27_000L, ReadingDiagnostics.metrics(summary.current, summary.insights)
                .single { it.label == ReadingDiagnostics.RATE }.value)
            // A second device overlapping the observed range makes the rate ambiguous.
            val concurrent = row("rate-concurrent", 15_000, 0, 100).copy(deviceKey = "other", sessionId = "other")
            db.readingActivityDao().record(listOf(concurrent))
            val ambiguous = ReadingSummary.load(app, db, emptyList(), scope, zone, null).current
            assertEquals(150L, ambiguous.advanceUnits)
            assertNull(ambiguous.advanceRateSampleMs)
            // Attribution of range at end-of-event must not turn a clipped interval into a rate.
            db.readingActivityDao().record(listOf(row("rate-cross", 3_595_000, 150, 200)))
            val clipped = ReadingSummary.load(app, db, emptyList(), scope.copy(
                dimensions = ReadingDimensions(hours = setOf(1))), zone, null).current
            assertEquals(50L, clipped.advanceUnits)
            assertNull(clipped.advanceRateSampleMs)
        }
    }

    @Test fun filteredExportUsesRoomSnapshotAndPreservesOriginalBoundaries(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val zone = java.time.ZoneId.of("UTC")
            val day = java.time.LocalDate.of(2026, 11, 30)
            val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val selected = event("selected", start + 3_595_000, start + 3_610_000)
            val rows = listOf(selected,
                event("outside-hour", start + 7_200_000, start + 7_210_000),
                event("other-book", start + 3_600_000, start + 3_610_000).copy(bookHash = "b".repeat(64)),
                event("other-mode", start + 3_600_000, start + 3_610_000).copy(modality = "LISTENING"),
                event("prior-day", start - 20_000, start - 10_000))
            db.readingActivityDao().record(rows)
            val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
                selected.bookHash, ReadingDashboardView.Mode.VISUAL, ReadingDimensions(hours = setOf(1)))
            val summary = ReadingSummary.load(app, db, emptyList(), scope, zone, null)
            assertEquals(10_000L, summary.current.totalMs)
            val json = java.io.StringWriter()
            assertEquals(1L, ReadingFilteredExport.write(db, scope, zone, json, true))
            val events = JSONObject(json.toString()).getJSONArray("events")
            assertEquals(1, events.length())
            val entry = events.getJSONObject(0)
            assertEquals(selected.id, entry.getString("id"))
            assertEquals(selected.startMs, entry.getLong("start_utc_ms"))
            assertEquals(selected.endMs, entry.getLong("end_utc_ms"))
            val csv = java.io.StringWriter()
            assertEquals(1L, ReadingFilteredExport.write(db, scope, zone, csv, false))
            assertTrue(csv.toString().contains("selected"))
            assertFalse(csv.toString().contains("other-book"))
            assertFalse(csv.toString().contains("outside-hour"))
            assertEquals(rows.toSet(), db.readingActivityDao().all().toSet())
        }
    }

    @Test fun verifiedHistoryIndexDeduplicatesAcrossBlocksAndRemovesScratch() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = java.io.File(app.cacheDir, "verified-test-" + UUID.randomUUID())
        assertTrue(directory.mkdirs())
        try {
            val rows = (0 until 8193).map { event("verified-" + it) }
            val index = com.javierrb35.bibliotecaia.sync.VerifiedHistoryIndex(directory)
            index.use {
                rows.chunked(4096).forEach { page -> it.add(page); it.add(page.take(2)) }
                assertTrue(it.missing(rows.take(4096)).isEmpty())
                val extra = event("unverified")
                assertEquals(listOf(extra), it.missing(rows.takeLast(4096) + extra))
                assertTrue(it.missing(emptyList()).isEmpty())
            }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun keysetPagesPreserveTiedTimestampsAndEveryEvent() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val dao = db.readingActivityDao()
            val rows = (0 until 19).map { i -> event("event-%03d".format(i), 1000L + i / 5, 2000L + i / 5) }
            dao.record(rows.reversed())
            val byId = mutableListOf<ReadingActivityEntity>()
            var id = ""
            while (true) {
                val page = dao.pageAfter(id, 4)
                if (page.isEmpty()) break
                byId.addAll(page); id = page.last().id
            }
            assertEquals(rows, byId)
            val byRange = mutableListOf<ReadingActivityEntity>()
            var start = -1L
            id = ""
            while (true) {
                val page = dao.rangePage(1500, 2500, start, id, 3)
                if (page.isEmpty()) break
                byRange.addAll(page); start = page.last().startMs; id = page.last().id
            }
            assertEquals(rows, byRange)
            assertEquals(rows, EffectiveReadingHistory.between(db, 1500, 2500))
            val exported = java.io.StringWriter()
            val count = db.withTransaction {
                ReadingHistoryExport.paged(exported, true, pageSize = 3) { startAt, after, limit ->
                    dao.rangePage(1500, 2500, startAt, after, limit)
                }
            }
            val json = JSONObject(exported.toString()).getJSONArray("events")
            assertEquals(rows.size.toLong(), count)
            assertEquals(rows.map { it.id }, (0 until json.length()).map { json.getJSONObject(it).getString("id") })
            assertEquals(rows.map { it.startMs }, (0 until json.length()).map { json.getJSONObject(it).getLong("start_utc_ms") })
        }
    }


    @Test fun correctionExportUsesRealRoomKeysetAndIncludesMovedOriginal() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val raw = listOf(event("a", 5000, 6000), event("b"), event("c"))
            db.readingActivityDao().record(raw)
            val actions = listOf(
                com.javierrb35.bibliotecaia.data.ReadingActivityCorrection(
                    com.javierrb35.bibliotecaia.data.ReadingActivityCorrection.Action.REPLACE, 1000, 2000, "UTC"),
                com.javierrb35.bibliotecaia.data.ReadingActivityCorrection(
                    com.javierrb35.bibliotecaia.data.ReadingActivityCorrection.Action.EXCLUDE),
                com.javierrb35.bibliotecaia.data.ReadingActivityCorrection(
                    com.javierrb35.bibliotecaia.data.ReadingActivityCorrection.Action.RESTORE))
            db.readingAnalyticsEditDao().merge(raw.zip(actions).map { (e, action) ->
                com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit(
                    "event:" + e.id, "CORRECTION", action.encode(), 1, "writer")
            })
            val output = java.io.StringWriter()
            val count = db.withTransaction {
                ReadingCorrectionExport.paged(output, 1000, 2000, pageSize = 1,
                    loadOriginal = { db.readingActivityDao().find(it) }) { after, limit ->
                    db.readingAnalyticsEditDao().correctionPage(after, limit)
                }
            }
            assertEquals(3L, count)
            val records = JSONObject(output.toString()).getJSONArray("corrections")
            assertEquals(listOf("event:a", "event:b", "event:c"),
                (0 until records.length()).map { records.getJSONObject(it).getString("id") })
            assertEquals(5000L, records.getJSONObject(0).getJSONObject("original").getLong("start_utc_ms"))
            assertEquals(raw[0], db.readingActivityDao().find("a"))
        }
    }

    @Test fun replayAndConflictingBatchAreAtomicAndRangeIsHalfOpen() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val dao = db.readingActivityDao()
            val first = event()
            dao.record(listOf(first, first))
            try {
                dao.record(listOf(event("new", 2000, 3000), first.copy(endMs = 2500)))
                fail("Conflicting stable ID must be rejected")
            } catch (_: IllegalStateException) {
                // Entire transaction must roll back.
            }
            assertNull(dao.find("new"))
            assertEquals(first, dao.find(first.id))
            assertEquals(listOf(first), dao.between(1500, 2000))
            assertTrue(dao.between(2000, 3000).isEmpty())
            assertTrue(dao.between(0, 1000).isEmpty())
        }
    }

    @Test fun bulkReplayRejectsConflictAcrossPagesWithoutPartialInsert() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val dao = db.readingActivityDao()
            val original = event("original")
            dao.record(listOf(original))
            val rows = (0 until 521).map { event("batch-" + it) }
            try {
                dao.record(rows + original.copy(endMs = 3000))
                fail("A conflict in the last page must roll back previous pages")
            } catch (_: IllegalStateException) { }
            assertEquals(listOf(original), dao.all())
            dao.record(rows + rows + original)
            assertEquals(rows.size + 1, dao.all().size)
            assertEquals(original, dao.find(original.id))
        }
    }

    @Test fun catalogueProjectionUsesSharedProfileWithoutChangingBookOrSchema() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val book = com.javierrb35.bibliotecaia.data.BookEntity("profile-book", "Libro", null,
                com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "book.epub", "", hash, 1, 1)
            db.bookDao().insert(book)
            assertNull(db.bookDao().searchDocuments().first().single().readingProfile)
            val profile = com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile(hash, "Español", "Siglo XIX")
            val edit = db.readingAnalyticsEditDao().change(profile.id, "BOOK_PROFILE", profile.encode(), "writer", null)
            assertTrue(ReadingDimensions(language = "Español", era = "Siglo XIX")
                .matches(db.bookDao().searchDocuments().first().single()))
            db.readingAnalyticsEditDao().change(profile.id, "BOOK_PROFILE", profile.copy(deleted = true).encode(), "writer", edit)
            assertFalse(ReadingDimensions(language = "Español").matches(db.bookDao().searchDocuments().first().single()))
            assertEquals(book, db.bookDao().findById(book.id))
            assertEquals(11, db.openHelper.readableDatabase.version)
        }
    }

    @Test fun diskSummaryMatchesReferenceAcrossPagesCorrectionsAndDistinctSessions() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val zone = java.time.ZoneId.of("Europe/Madrid")
            val day = java.time.LocalDate.of(2026, 10, 25)
            val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val rows = (0 until 4099).map { i ->
                event("bulk-%05d".format(i), from + 7_200_000 + i * 10L, from + 7_200_000 + i * 10L + 20)
                    .copy(sessionId = "session-" + i, bookHash = (if (i % 2 == 0) "a" else "b").repeat(64))
            } + event("moved-in", from - 86_400_000, from - 86_399_000).copy(sessionId = "moved-session")
            rows.chunked(256).forEach { db.readingActivityDao().record(it) }
            val correction = com.javierrb35.bibliotecaia.data.ReadingActivityCorrection(
                com.javierrb35.bibliotecaia.data.ReadingActivityCorrection.Action.REPLACE, from + 7_200_000, from + 7_201_000, zone.id)
            val edits = listOf(
                com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit("event:moved-in", "CORRECTION", correction.encode(), 1, "writer"),
                com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit("event:bulk-00000", "CORRECTION",
                    com.javierrb35.bibliotecaia.data.ReadingActivityCorrection(
                        com.javierrb35.bibliotecaia.data.ReadingActivityCorrection.Action.EXCLUDE).encode(), 1, "writer"))
            db.readingAnalyticsEditDao().merge(edits)
            val beforeFiles = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("reading-query-") }.map { it.name }.toSet()
            val scope = ReadingDashboardView.Scope(ReadingDashboardFacts.Window(day, day.plusDays(1)),
                null, ReadingDashboardView.Mode.READING, ReadingDimensions(hours = setOf(2)))
            val effective = EffectiveReadingHistory.overlay(rows, edits, from, until)
            val expected = ReadingDashboardFacts.calculate(ReadingDashboardView.select(effective, scope, zone), scope.window, zone)
            val actual = ReadingSummary.load(app, db, emptyList(), scope, zone, null)
            assertEquals(expected, actual.current)
            assertEquals(4099, actual.current.sessions)
            assertEquals(2, actual.byBook.size)
            var count = 0
            var largestPage = 0
            EffectiveReadingHistory.visit(db, from, until) {
                count += it.size; largestPage = maxOf(largestPage, it.size)
            }
            assertEquals(effective.size, count)
            assertTrue(largestPage <= 256)
            val candidates = EffectiveReadingHistory.correctionCandidates(db, from, until, { true })
            assertEquals(250, candidates.size)
            assertEquals(rows.filter { it.startMs >= from }.sortedWith(compareByDescending<ReadingActivityEntity> { it.startMs }.thenByDescending { it.id })
                .take(250).map { it.id }, candidates.map { it.first.id })
            assertEquals(beforeFiles, app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("reading-query-") }.map { it.name }.toSet())
            assertEquals(rows.first(), db.readingActivityDao().find(rows.first().id))
            assertEquals(11, db.openHelper.readableDatabase.version)
        }
    }

    @Test fun failedSummaryRemovesItsPrivateWorkspaceAndKeepsOriginals() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build().withClosed { db ->
            val row = event()
            db.readingActivityDao().record(listOf(row))
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO reading_analytics_edits (id,kind,payload,revision,writer) VALUES (?,?,?,?,?)",
                arrayOf<Any>("event:" + row.id, "CORRECTION", "{invalid}", 1, "test"))
            val before = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("reading-query-") }.map { it.name }.toSet()
            try {
                ReadingSummary.load(app, db, emptyList(),
                    ReadingDashboardView.Scope(ReadingDashboardFacts.Window(java.time.LocalDate.of(1970, 1, 1), java.time.LocalDate.of(1970, 1, 2)),
                        null, ReadingDashboardView.Mode.READING), java.time.ZoneId.of("UTC"), null)
                fail("Corrupt correction must fail visibly")
            } catch (_: org.json.JSONException) { }
            assertEquals(before, app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("reading-query-") }.map { it.name }.toSet())
            assertEquals(row, db.readingActivityDao().find(row.id))
        }
    }
}
