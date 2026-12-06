package com.javierrb35.bibliotecaia.study

import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Keeps Readium's own selection actions and observes its suspend selection API
 * only while the selection toolbar is active. No WebView bridge or book text injection. */
class ReadiumDictionaryCallback(
    private val activity: AppCompatActivity,
    private val delegate: ActionMode.Callback,
    private val selectedText: suspend () -> String?
) : ActionMode.Callback, DefaultLifecycleObserver {
    private var dictionary: AutomaticDictionary? = null
    private var observation: Job? = null
    init { activity.lifecycle.addObserver(this) }

    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
        stop()
        val accepted = delegate.onCreateActionMode(mode, menu)
        if (accepted) {
            val panel = AutomaticDictionary(activity)
            dictionary = panel
            observation = activity.lifecycleScope.launch {
                while (isActive) {
                    val selection = try { selectedText() }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                    if (dictionary !== panel || !isActive) break
                    panel.update(selection)
                    delay(180)
                }
            }
        }
        return accepted
    }
    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) =
        delegate.onPrepareActionMode(mode, menu)
    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) =
        delegate.onActionItemClicked(mode, item)
    override fun onDestroyActionMode(mode: ActionMode?) {
        stop()
        delegate.onDestroyActionMode(mode)
    }
    override fun onStop(owner: LifecycleOwner) = stop()
    override fun onDestroy(owner: LifecycleOwner) {
        stop()
        owner.lifecycle.removeObserver(this)
    }
    private fun stop() {
        observation?.cancel()
        observation = null
        dictionary?.clear()
        dictionary = null
    }
}
