package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local timing log for slow one-off operations (catalogue re-read, search index
 * rebuild) so the owner can read durations on the phone without adb: Ajustes →
 * «Ver tiempos medidos». Also written to logcat under [TAG]. Keeps the last
 * [MAX] lines in private preferences; counts and durations only, no titles,
 * names or other book content.
 */
internal object PerfLog {
    const val TAG = "BiaTiempos"
    private const val PREFS = "bia_perf_log"
    private const val KEY = "lines"
    private const val MAX = 80
    @Volatile private var app: Context? = null

    /** Process start (Application.onCreate), for the first-list startup time. */
    @Volatile var processStart = 0L
        private set
    private val firstLists = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun init(context: Context) { app = context.applicationContext; processStart = now() }

    /**
     * Once per process and view: the first list on screen. [askedMs] is when that view
     * was asked for; the time since process start is added only for the first of them.
     */
    fun firstList(view: String, books: Int, askedMs: Long) {
        if (processStart == 0L) return
        val startup = firstLists.isEmpty()
        if (!firstLists.add(view)) return
        record((if (startup) "Arranque: primera lista ($view, $books libros) en ${seconds(processStart)}, "
            else "Primera lista ($view, $books libros), ") + "${seconds(askedMs)} desde que se pide")
    }

    fun now(): Long = SystemClock.elapsedRealtime()

    fun seconds(sinceMs: Long): String = String.format(Locale.ROOT, "%.1f s", (now() - sinceMs) / 1000.0)

    /** Record only what the reader would notice: operations of [thresholdMs] or longer. */
    fun slow(label: String, startedMs: Long, thresholdMs: Long = 500L) {
        if (now() - startedMs >= thresholdMs) record("$label en ${seconds(startedMs)}")
    }

    @Synchronized fun record(message: String) {
        Log.i(TAG, message)
        val context = app ?: return
        val stamp = SimpleDateFormat("dd/MM HH:mm:ss", Locale.ROOT).format(Date())
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lines = prefs.getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() } + "$stamp  $message"
        prefs.edit().putString(KEY, lines.takeLast(MAX).joinToString("\n")).apply()
    }

    fun text(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
