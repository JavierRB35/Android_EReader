package com.javierrb35.bibliotecaia.analytics

import android.app.Activity
import android.text.TextWatcher
import android.widget.EditText
import android.view.ViewTreeObserver
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingActivityEntity
import com.javierrb35.bibliotecaia.sync.ReadingPositionSafSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Observes a reader, without changing gestures, locators, positions or Drive.
 * Foreground/focused/interactive only. No network, sensor or storage IO on UI
 * except the existing one-time device-ID initialization.
 */
interface ReadingAnnotationCaptureOwner {
    fun observeReadingAnnotationEditor(dialog: AlertDialog, input: EditText)
}

internal class ReaderActivityCapture(
    private val activity: Activity,
    private val visibleContent: () -> ReadingViewport? = { null },
    private val visibleModality: () -> String?
) {
    private val app = activity.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var resumed = false
    private var capture: ReadingCaptureSession? = null
    private var writeTail: Job? = null
    private var changedSincePause = false
    private var lastInteractionElapsed: Long? = null
    private var lastMovementElapsed: Long? = null
    private var previousView: ReadingViewport? = null
    private var navigating = false
    private var annotationDialog: AlertDialog? = null
    private var annotationEngaged = false
    private val heartbeat = object : Runnable {
        override fun run() {
            if (!resumed) return
            refresh(boundaryKnown = false)
            handler.postDelayed(this, 10_000L)
        }
    }

    fun bind(bookHash: String) {
        // Historical/synthetic records without a valid content hash must not
        // acquire an invented identity. Never hash or reopen a book here.
        if (capture != null || !bookHash.matches(Regex("[0-9a-f]{64}"))) return
        try {
            val device = ReadingPositionSafSync.deviceId(app)
            capture = ReadingCaptureSession(bookHash, device, { event ->
                writeTail = enqueue(app, event, writeTail)
                changedSincePause = true
            })
            stateChanged()
        } catch (failure: Exception) {
            Log.e(TAG, "Unable to initialize reading history", failure)
            Toast.makeText(app, "No se pudo iniciar el historial de lectura.", Toast.LENGTH_SHORT).show()
        }
    }

    fun resume() {
        if (resumed) return
        resumed = true
        stateChanged()
        handler.postDelayed(heartbeat, 10_000L)
    }

    fun pause() {
        if (!resumed) return
        resumed = false
        navigating = false
        annotationEngaged = false
        lastInteractionElapsed = null
        lastMovementElapsed = null
        previousView = null
        handler.removeCallbacks(heartbeat)
        capture?.end(SystemClock.elapsedRealtime(), System.currentTimeMillis(), ZoneId.systemDefault().id)
        if (changedSincePause) {
            changedSincePause = false
            val tail = writeTail
            // Only schedule after all sampled rows have been committed. Reuse
            // unique WorkManager/periodic retry; never schedule per heartbeat.
            writes.launch {
                tail?.join()
                SharedLibrary.schedule(app)
            }
        }
    }

    fun navigationBoundary() {
        navigating = false
        lastInteractionElapsed = null
        lastMovementElapsed = null
        previousView = null
        capture?.navigationBoundary()
    }

    /** Observation only: begin after the existing directional lock, never
     * consume the gesture or turn a page. Cancellation ends the mode too. */
    fun navigationGesture(active: Boolean) {
        if (navigating == active) return
        navigating = active && resumed && activity.hasWindowFocus()
        lastMovementElapsed = null
        lastInteractionElapsed = null
        previousView = null
        capture?.navigationBoundary()
        refresh()
    }

    /** Explicit typing in the existing editor, not dictionary selection or
     * time spent with an untouched dialog open. The editor's own focused
     * window is the foreground surface while the Activity loses focus. */
    fun observeAnnotationEditor(dialog: AlertDialog, input: EditText) {
        annotationDialog = dialog
        annotationEngaged = false
        navigating = false
        refresh()
        val decor = dialog.window?.decorView
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (annotationDialog === dialog) {
                if (!focused) annotationEngaged = false
                refresh()
            }
        }
        decor?.viewTreeObserver?.addOnWindowFocusChangeListener(focus)
        val watcher: TextWatcher = input.doAfterTextChanged {
            if (annotationDialog === dialog && dialog.isShowing &&
                dialog.window?.decorView?.hasWindowFocus() == true && resumed &&
                power.isInteractive && !activity.isFinishing && !activity.isDestroyed) {
                annotationEngaged = true
                refresh(interaction = true)
            }
        }
        dialog.setOnDismissListener {
            input.removeTextChangedListener(watcher)
            decor?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focus)
            if (annotationDialog === dialog) {
                annotationDialog = null
                annotationEngaged = false
                refresh()
            }
        }
    }

    fun stateChanged() = refresh()
    fun interaction() {
        lastInteractionElapsed = SystemClock.elapsedRealtime()
        refresh(interaction = true)
    }

    /** Scroll/gesture observation is separate from generic taps and controls. */
    fun movement() {
        val now = SystemClock.elapsedRealtime()
        if (resumed && lastInteractionElapsed?.let { now - it in 0L..1_500L } == true)
            lastMovementElapsed = now
    }

    private fun refresh(interaction: Boolean = false, boundaryKnown: Boolean = true) {
        val foreground = resumed && power.isInteractive && !activity.isFinishing && !activity.isDestroyed
        val activityFocused = foreground && activity.hasWindowFocus()
        val dialog = annotationDialog
        val annotationFocused = foreground && dialog?.isShowing == true &&
            dialog.window?.decorView?.hasWindowFocus() == true
        if (!activityFocused) navigating = false
        if (!annotationFocused) annotationEngaged = false
        val mode = when {
            annotationFocused && annotationEngaged -> "ANNOTATION"
            dialog?.isShowing == true -> null
            activityFocused -> visibleModality()?.let {
                if (navigating && it == "VISUAL_ESTIMATED") "NAVIGATION" else it
            }
            else -> null
        }
        val elapsed = SystemClock.elapsedRealtime()
        val view = if (mode == "VISUAL_ESTIMATED") visibleContent() else null
        val recent = lastInteractionElapsed?.let { elapsed - it in 0L..15_000L } ?: false
        val moved = lastMovementElapsed?.let { elapsed - it in 0L..15_000L } ?: false
        capture?.update(mode, elapsed, System.currentTimeMillis(),
            ZoneId.systemDefault().id, interaction, boundaryKnown, view, recent, moved)
        // One movement signal cannot credit an unrelated later viewport change.
        if (view == null || (previousView != null && previousView != view)) lastMovementElapsed = null
        previousView = view
    }

    companion object {
        private const val TAG = "BibliotecaReadingHistory"
        private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val warned = AtomicBoolean(false)

        /** Activity destruction must not cancel an already sampled interval. */
        private fun enqueue(app: Context, event: ReadingActivityEntity, previous: Job?): Job =
            writes.launch {
                previous?.join()
                var last: Exception? = null
                repeat(3) { attempt ->
                    try {
                        AppDatabase.get(app).readingActivityDao().record(listOf(event))
                        return@launch
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        last = failure
                        if (attempt < 2) delay(250L * (attempt + 1))
                    }
                }
                Log.e(TAG, "Unable to persist reading activity", last)
                if (warned.compareAndSet(false, true)) withContext(Dispatchers.Main) {
                    Toast.makeText(app, "No se pudo guardar parte del historial de lectura.",
                        Toast.LENGTH_LONG).show()
                }
            }
    }
}
