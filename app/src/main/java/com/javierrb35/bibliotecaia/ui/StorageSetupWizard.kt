package com.javierrb35.bibliotecaia.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.sync.NamedFolderSetupFailure
import com.javierrb35.bibliotecaia.sync.PcCatalogue
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import com.javierrb35.bibliotecaia.sync.StorageGrants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** One resumable setup: select the library folder (ADR-010). A picker grants
 * access; it never asks the reader to construct, name or edit a JSON or ZIP. */
internal class StorageSetupWizard(
    private val activity: AppCompatActivity, private val db: AppDatabase,
    private val changed: () -> Unit,
    /** Revisión UX 1.0: the reader closed the result of a successful connection. */
    private val finished: () -> Unit = {}
) {
    companion object {
        private const val PREFS = "storage_setup_wizard"
        const val EXTRA_OPEN = "storage_setup_wizard_open"
        fun pending(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return !prefs.getBoolean("dismissed", false) &&
                SharedLibrary.writeAccess(context) != com.javierrb35.bibliotecaia.sync.SharedWriteAccess.READY
        }
    }
    private val app get() = activity.applicationContext
    private val prefs get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var active = false
    private var waiting = false
    private var busy = false
    private var folder: Uri? = null
    private var prompt: AlertDialog? = null
    private var folderAccessStep = false
    private var choosingLocation = false
    private var locatingDrive = false

    // A document picker can expose a provider that is absent from the tree
    // picker. Its result is a navigation hint ONLY, never a library grant.
    private val locateDrive = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        waiting = false
        if (uri == null || uri.scheme != "content") {
            locatingDrive = false
            showLocationChoice()
        } else {
            locatingDrive = true
            show("Ahora, la carpeta entera",
                "Drive responde. Falta elegir la carpeta completa: pulsa «Seleccionar carpeta» y luego «Usar esta carpeta». " +
                    "El libro que tocaste no se ha abierto ni se ha cambiado.",
                "Seleccionar carpeta" to { launchPicker { pickFolder.launch(uri) } },
                "Volver" to { locatingDrive = false; showLocationChoice() })
        }
    }

    private val pickFolder = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        waiting = false
        if (uri == null) {
            if (locatingDrive) {
                locatingDrive = false
                showLocationChoice("No se ha elegido ninguna carpeta. Si Drive sale al buscar libros pero no al elegir carpetas, " +
                    "puede que este móvil no permita abrir carpetas enteras de Drive. Inténtalo otra vez o elige otra carpeta.")
            } else showLocationChoice("No se ha elegido ninguna carpeta. No ha cambiado nada.")
            return@registerForActivityResult
        }
        locatingDrive = false
        runStep {
            folderAccessStep = true
            require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) {
                "La ubicación devuelta no es un permiso de carpeta."
            }
            val resolver = activity.contentResolver
            val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
            val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val prior = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
            val oldFlags = (if (prior?.isReadPermission == true) read else 0) or
                (if (prior?.isWritePermission == true) write else 0)
            val newFlags = (read or write) and oldFlags.inv()
            var activated = false
            try {
                resolver.takePersistableUriPermission(uri, read or write)
                require(resolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission && it.isWritePermission
                }) { "Faltan permisos persistentes de lectura y escritura sobre la carpeta." }
                folder = uri
                prepareAll(uri)
                activated = true
                choosingLocation = false
            } finally {
                // Failed selection must not revoke a previously granted permission
                // or replace the last valid library. Retry asks for a fresh tree.
                if (!activated) {
                    folder = null
                    if (newFlags != 0 && SharedLibrary.uri(app) != uri)
                        runCatching { resolver.releasePersistableUriPermission(uri, newFlags) }
                }
            }
        }
    }
    fun restore(state: Bundle?) {
        choosingLocation = state?.getBoolean("wizard_choosing_location") == true
        locatingDrive = state?.getBoolean("wizard_locating_drive") == true
        active = state?.getBoolean("wizard_active") == true
        waiting = state?.getBoolean("wizard_waiting") == true
        folder = state?.getString("wizard_folder")?.let(Uri::parse) ?: SharedLibrary.uri(app)
        if (active && !waiting) activity.window.decorView.post {
            if (choosingLocation) showLocationChoice() else advance()
        }
    }
    fun save(state: Bundle) {
        state.putBoolean("wizard_choosing_location", choosingLocation)
        state.putBoolean("wizard_locating_drive", locatingDrive)
        state.putBoolean("wizard_active", active)
        state.putBoolean("wizard_waiting", waiting)
        state.putString("wizard_folder", folder?.toString())
    }

    fun start() {
        if (busy || waiting || prompt?.isShowing == true) return
        active = true
        choosingLocation = false
        locatingDrive = false
        prefs.edit().putBoolean("dismissed", false).apply()
        val current = SharedLibrary.uri(app)?.takeIf { StorageGrants.allows(app, it, true) }
        folder = current
        if (current != null) {
            show("Tu biblioteca", "La carpeta de la biblioteca guarda los originales y el catálogo. Tus notas, posiciones y colecciones se guardan solo en este dispositivo; la copia de seguridad es independiente y opcional.",
                "Comprobar" to { runStep { prepareAll(current) } },
                "Cambiar ubicación" to { showLocationChoice() })
        } else showLocationChoice()
    }

    private fun showLocationChoice(detail: String? = null) {
        choosingLocation = true
        locatingDrive = false
        show("Conecta tu biblioteca",
            (detail?.let { "$it\n\n" } ?: "") +
                "Elige la carpeta «BibliotecaAI» de tu Drive: es donde el ordenador deja los libros.\n\n" +
                "1. Pulsa «Seleccionar carpeta».\n" +
                "2. Busca BibliotecaAI y pulsa «Usar esta carpeta».\n" +
                "3. Acepta el permiso que pida el móvil.\n\n" +
                "Si Drive no aparece en la lista, pulsa «Buscar Drive» y toca cualquier libro de esa carpeta. " +
                "No se borra ni se cambia nada hasta comprobar la carpeta.",
            "Seleccionar carpeta" to {
                folder = null
                launchPicker { pickFolder.launch(null) }
            },
            "Buscar Drive" to {
                folder = null
                launchPicker { locateDrive.launch(arrayOf("*/*")) }
            })
    }

    private suspend fun prepareAll(tree: Uri) {
        folderAccessStep = false
        val lib = SharedLibrary.connectNamedFolder(app, db, tree) { message ->
            activity.runOnUiThread {
                if (busy && !activity.isFinishing && !activity.isDestroyed) prompt?.setMessage(message)
            }
        }
        require(lib.errors.isEmpty()) { lib.errors.joinToString(" · ") }
        prefs.edit().putString("unified_location", tree.toString()).apply()
    }

    private fun showUnifiedResult() {
        show("Biblioteca conectada",
            "Ya ves toda la biblioteca. ${PcCatalogue.status(activity)}\n\n" +
                "Toca un libro para leerlo o pulsa el botón de descarga para tenerlo sin conexión. " +
                "Tus notas y posiciones se quedan en este móvil.",
            "Ver mis libros" to { pause(); finished() }, closeLabel = null)
    }

    private fun pause() {
        choosingLocation = false
        locatingDrive = false
        active = false
        prefs.edit().putBoolean("dismissed", true).apply()
        changed()
    }
    private fun show(title: String, message: String, primary: Pair<String, () -> Unit>,
                     secondary: Pair<String, () -> Unit>? = null, closeLabel: String? = "Continuar más tarde") {
        if (!active || activity.isFinishing || activity.isDestroyed) return
        prompt?.dismiss()
        // One filled main action; the rest are visibly secondary (three equal text
        // buttons stacked on the right gave no clue about which one to press).
        val dp = activity.resources.displayMetrics.density
        val column = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (12 * dp).toInt(), (24 * dp).toInt(), (8 * dp).toInt())
        }
        column.addView(android.widget.TextView(activity).apply {
            text = message
            textSize = 15f
            setLineSpacing(3 * dp, 1f)
            setPadding(0, 0, 0, (14 * dp).toInt())
        })
        fun button(label: String, style: Int, action: () -> Unit) =
            com.google.android.material.button.MaterialButton(activity, null, style).apply {
                text = label
                isAllCaps = false
                letterSpacing = 0f
                minHeight = (48 * dp).toInt()
                setOnClickListener { prompt?.dismiss(); action() }
                column.addView(this, android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        button(primary.first, com.google.android.material.R.attr.materialButtonStyle, primary.second)
        if (secondary != null)
            button(secondary.first, com.google.android.material.R.attr.materialButtonOutlinedStyle, secondary.second)
        if (closeLabel != null)
            button(closeLabel, com.google.android.material.R.attr.borderlessButtonStyle) { pause() }
        prompt = AlertDialog.Builder(activity).setTitle(title)
            .setView(android.widget.ScrollView(activity).apply { addView(column) })
            .setOnCancelListener { pause() }.show()
    }
    private fun launchPicker(action: () -> Unit) {
        waiting = true
        try { action() } catch (e: Exception) {
            waiting = false
            show("No se pudo abrir la ubicación", com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "Prueba otra ubicación."),
                "Volver al asistente" to { showLocationChoice() })
        }
    }
    private fun runStep(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        prompt?.dismiss()
        prompt = AlertDialog.Builder(activity).setTitle("Preparando tu biblioteca")
            .setMessage("Comprobando permisos y guardando los datos…").setCancelable(false).show()
        activity.lifecycleScope.launch {
            try {
                block()
                busy = false
                prompt?.dismiss()
                changed()
                showUnifiedResult()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                busy = false
                prompt?.dismiss()
                changed()
                showUnifiedFailure(e)
            }
        }
    }

    private fun showUnifiedFailure(error: Exception) {
        val diagnosed = error as? NamedFolderSetupFailure
        val access = diagnosed?.stage == NamedFolderSetupFailure.Stage.FOLDER_ACCESS ||
            (diagnosed == null && folderAccessStep)
        val message = diagnosed?.userMessage() ?: (
            (if (access) "No se han podido conservar los permisos de la carpeta."
            else "No se ha completado la comprobación de la biblioteca.") +
                " " + UserMessage.of(error, "Comprueba la conexión y que la carpeta sigue en su sitio, y vuelve a intentarlo."))
        show(if (access) "No se ha comprobado el acceso a la carpeta" else "No se ha completado la biblioteca",
            message + "\n\nNo borres los libros ni la ubicación anterior.",
            "Reintentar" to { retryCheck() },
            "Cambiar ubicación" to { showLocationChoice() })
    }

    private fun advance() {
        val selected = folder
        if (selected != null && StorageGrants.allows(app, selected, true)) runStep { prepareAll(selected) }
        else showLocationChoice()
    }

    private fun retryCheck() {
        val tree = folder
        if (tree != null) runStep { prepareAll(tree) } else showLocationChoice()
    }
}
