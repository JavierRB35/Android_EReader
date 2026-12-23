package com.javierrb35.bibliotecaia

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.ui.SplashActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Ensures the actual launcher does not wait for ZIP completion. */
@RunWith(AndroidJUnit4::class)
class SplashActivityLaunchTest {
    @Test
    fun splashDisplaysBackupStateAndLeavesWithoutWaiting() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val intent = Intent(context, SplashActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val activity = instrumentation.startActivitySync(intent) as SplashActivity
        try {
            instrumentation.waitForIdleSync()
            assertNotNull(activity.findViewById<View>(R.id.splashBackupProgress))
            assertTrue(activity.findViewById<TextView>(R.id.splashBackupStatus).text.isNotBlank())
            @Suppress("DEPRECATION")
            val installedVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            val version = activity.findViewById<TextView>(R.id.splashVersion)
            // Not isShown: a slow emulator may already be leaving this brief screen.
            assertEquals(View.VISIBLE, version.visibility)
            assertEquals(context.getString(R.string.splash_version, installedVersion), version.text.toString())
            // The brand screen is brief (0.35 s): it never holds the library back.
            SystemClock.sleep(1_500L)
            instrumentation.waitForIdleSync()
            assertTrue(activity.isFinishing || activity.isDestroyed)
        } finally {
            instrumentation.runOnMainSync { if (!activity.isDestroyed) activity.finish() }
        }
    }
}
