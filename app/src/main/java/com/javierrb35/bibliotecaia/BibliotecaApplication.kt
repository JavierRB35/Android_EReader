package com.javierrb35.bibliotecaia

import android.app.Application
import android.os.Build
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.updates.UpdateRuntime
import java.io.File

/**
 * Initialize the updater only in the app's main process.
 *
 * PdfRenderService runs in an Android isolated process. WorkManager startup is
 * not available there, so calling UpdateRuntime.initialize() in every process
 * can crash the PDF service before it even binds to the reader Activity.
 */
class BibliotecaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (isMainProcess()) {
            registerActivityLifecycleCallbacks(com.javierrb35.bibliotecaia.ui.ScreenAwake)
            com.javierrb35.bibliotecaia.analytics.PerfLog.init(this)
            if (!BuildConfig.QA_BUILD) UpdateRuntime.initialize(this)
            // Lectura bajo demanda: los partials de recuperaciones interrumpidas
            // por un cierre inesperado se retiran en el arranque. La caché sólo
            // contiene bytes desechables; ningún dato de lectura vive en ella.
            Thread { TempReadingCache.sweep(cacheDir) }.start()
            // ADR-010: devices are independent. Retire every legacy sync job an
            // older version may have queued (idempotent, no data is touched);
            // their worker classes no longer exist.
            // Once per installation: eight database writes on every start delayed the
            // WorkManager query the first library list waits for.
            val startup = getSharedPreferences("startup", MODE_PRIVATE)
            if (!startup.getBoolean("legacy_sync_retired", false)) runCatching {
                val work = androidx.work.WorkManager.getInstance(this)
                for (name in listOf("shared-library-now", "shared-library-periodic", "shared-library-pc-imports",
                        "shared-library-pc-imports-v2", "shared-library-covers", "catalog-repair-v1",
                        "reading-position-json-now", "reading-position-json-retry"))
                    work.cancelUniqueWork(name)
                startup.edit().putBoolean("legacy_sync_retired", true).apply()
            }
        }
    }

    private fun isMainProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            // Android 26/27: the process name is provided by the kernel; read
            // only this local process metadata, never private book content.
            runCatching {
                val bytes = File("/proc/self/cmdline").readBytes()
                bytes.copyOfRange(0, bytes.indexOf(0).takeIf { it >= 0 } ?: bytes.size)
                    .toString(Charsets.UTF_8)
            }.getOrNull()
        }
        return name == packageName
    }
}
