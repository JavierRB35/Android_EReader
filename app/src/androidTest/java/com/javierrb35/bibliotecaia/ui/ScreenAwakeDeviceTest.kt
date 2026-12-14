package com.javierrb35.bibliotecaia.ui

import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Owner's request (14/12/2026): the screen stays on while the app is in the foreground. */
@RunWith(AndroidJUnit4::class)
class ScreenAwakeDeviceTest {
    private fun keepsOn(activity: android.app.Activity) =
        activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    @Test fun libraryKeepsTheScreenOnByDefaultAndTheSwitchTurnsItOff() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("screen_awake", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                main.onActivity { assertTrue("on by default", keepsOn(it)) }
                main.onActivity { ScreenAwake.setEnabled(it, false); assertFalse(keepsOn(it)) }
                main.recreate()
                main.onActivity { assertFalse("switched off survives a new screen", keepsOn(it)) }
            }
        } finally {
            context.getSharedPreferences("screen_awake", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
