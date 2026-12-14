package com.javierrb35.bibliotecaia.ui

import androidx.room.InvalidationTracker
import androidx.room.RoomDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn

/**
 * Emits once on start and again whenever any of [tables] changes, conflated.
 *
 * Registering and removing a Room observer opens a transaction to sync triggers.
 * While the catalogue import writes 150,000 books that transaction waits for the
 * connection, so doing it on the main thread froze the app («no responde») when the
 * library screen stopped mid-import. flowOn(IO) keeps both calls off the main thread.
 */
object RoomChanges {
    fun of(db: RoomDatabase, vararg tables: String): Flow<Unit> = callbackFlow {
        val observer = object : InvalidationTracker.Observer(arrayOf(*tables)) {
            override fun onInvalidated(tables: Set<String>) { trySend(Unit) }
        }
        db.invalidationTracker.addObserver(observer)
        send(Unit)
        awaitClose { db.invalidationTracker.removeObserver(observer) }
    }.flowOn(Dispatchers.IO).conflate()
}
