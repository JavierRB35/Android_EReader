package com.javierrb35.bibliotecaia.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.view.WindowManager

/**
 * Keeps the screen on while any app screen is in the foreground (owner's request,
 * 14/12/2026: long catalogue reads and reading sessions on the tablet). The window
 * flag only acts while the window is visible: once the app leaves the foreground the
 * device's own screen timeout applies again. Switch in Ajustes, on by default.
 */
object ScreenAwake : Application.ActivityLifecycleCallbacks {
    private const val PREFS = "screen_awake"
    private const val KEY = "enabled"

    fun enabled(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(activity: Activity, value: Boolean) {
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, value).apply()
        apply(activity)
    }

    fun apply(activity: Activity) {
        if (enabled(activity)) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onActivityResumed(activity: Activity) = apply(activity)
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
