package com.javierrb35.bibliotecaia.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Typeface
import android.view.Gravity
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.View
import com.google.android.material.button.MaterialButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.javierrb35.bibliotecaia.BuildConfig
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.ai.AiSetupActivity
import com.javierrb35.bibliotecaia.ai.AiClients
import com.javierrb35.bibliotecaia.ai.AiKeyStore
import com.javierrb35.bibliotecaia.ai.AiFallbackConsent
import com.javierrb35.bibliotecaia.backup.CompleteBackupManager
import com.javierrb35.bibliotecaia.backup.BackupRoutine
import com.javierrb35.bibliotecaia.backup.BackupManager
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.updates.UpdateChecker
import com.javierrb35.bibliotecaia.updates.UpdateInstaller
import com.javierrb35.bibliotecaia.updates.UpdateNotes
import kotlinx.coroutines.Dispatchers
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ajustes: biblioteca local, copia completa voluntaria vía SAF y actualizaciones.
 * Sin registro de cuenta, OAuth ni acceso directo a Drive. El usuario elige proveedor.
 */
class SettingsActivity : AppCompatActivity() {

    private val db by lazy { AppDatabase.get(this) }
    private lateinit var setupWizard: StorageSetupWizard
    private lateinit var unifiedStatus: TextView
    private lateinit var aiStatus: TextView
    private lateinit var kindleStatus: TextView
    private lateinit var kindleSetupButton: MaterialButton
    private lateinit var unifiedAction: MaterialButton
    private var backupBusy = false
    // Diagnostic only: tests the actual provider without changing the selected
    // library, uploading books or provisioning per-device containers.
    private val sharedFolderProbe = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) lifecycleScope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    val resolver = contentResolver
                    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
                    val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    val prior = resolver.persistedUriPermissions.firstOrNull { it.uri == tree }
                    val oldFlags = (if (prior?.isReadPermission == true) read else 0) or
                        (if (prior?.isWritePermission == true) write else 0)
                    val newFlags = (read or write) and oldFlags.inv()
                    try {
                        resolver.takePersistableUriPermission(tree, read or write)
                        require(resolver.persistedUriPermissions.any {
                            it.uri == tree && it.isReadPermission && it.isWritePermission
                        }) { "No se han podido conservar ambos permisos de la carpeta." }
                        // ADR-010: the check only reads the library.
                        if (com.javierrb35.bibliotecaia.sync.PcCatalogue.checkAccess(applicationContext, tree))
                            "Acceso de lectura comprobado y catálogo de Windows encontrado. No se ha cambiado tu biblioteca."
                        else "Acceso de lectura comprobado, pero esta carpeta no contiene _Catalogo. Elige la carpeta BibliotecaAI donde publica el importador de Windows. No se ha cambiado tu biblioteca."
                    } finally {
                        if (newFlags != 0) runCatching { resolver.releasePersistableUriPermission(tree, newFlags) }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                "No se ha podido comprobar el acceso completo a la carpeta: " +
                    (com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "permiso o proveedor no disponible")) +
                    ". Tu biblioteca actual no se ha cambiado."
            }
            androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Comprobación de la carpeta de la biblioteca")
                .setMessage(message)
                .setPositiveButton("Entendido", null).show()
        }
    }
    private lateinit var backupStatus: TextView
    private lateinit var backupError: TextView
    private lateinit var backupRecovery: MaterialButton
    private lateinit var backupPrimary: MaterialButton

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshUpdateNotices()
        // Denied (maybe for good): say where it is changed instead of doing nothing.
        if (!granted) androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Avisos desactivados")
            .setMessage("Android no permite a Biblioteca IA mostrar avisos. Seguirás viendo las actualizaciones al abrir la app. Si quieres los avisos, actívalos en los ajustes de notificaciones de Android.")
            .setPositiveButton("Abrir ajustes de Android") { _, _ -> openNotificationSettings() }
            .setNegativeButton("Ahora no", null).show()
    }
    private lateinit var updateNotices: com.google.android.material.switchmaterial.SwitchMaterial
    private lateinit var updateNoticesStatus: TextView

    private fun noticesAllowed() =
        androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()

    /** The switch shows what Android actually allows; it is re-read on every return. */
    private fun refreshUpdateNotices() {
        if (!::updateNotices.isInitialized) return
        val on = noticesAllowed()
        updateNotices.isChecked = on
        updateNoticesStatus.text =
            if (on) "Activados: recibirás un aviso cuando haya una versión nueva."
            else "Desactivados: verás las versiones nuevas al abrir la app o con «Comprobar ahora»."
    }

    private fun openNotificationSettings() {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Abre los ajustes de Android → Aplicaciones → Biblioteca IA → Notificaciones.", Toast.LENGTH_LONG).show()
        }
    }

    private val createBackup = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.let { data ->
                data.data?.let { uri ->
                    if (persistBackupPermission(uri, data.flags)) {
                        exportTo(uri, replaceExisting = false)
                    }
                }
            }
        }
    }

    private val selectExistingBackup = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.let { data ->
                data.data?.let { uri ->
                    if (persistBackupPermission(uri, data.flags)) {
                        exportTo(uri, replaceExisting = true)
                    }
                }
            }
        }
    }

    private val importLegacyJson = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> if (uri != null) confirmLegacyRestore(uri) }

    // #142: exceptional one-time import, independent of the normal AI queue.
    private var catalogPatchButton: MaterialButton? = null
    private val catalogPatchPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) previewCatalogPatch(uri)
    }

    private fun catalogPatchPrefs() =
        getSharedPreferences("exceptional_catalog_patch_v1", android.content.Context.MODE_PRIVATE)

    private fun previewCatalogPatch(uri: Uri) {
        val app = applicationContext
        val connection = SharedLibrary.uri(app)
        if (connection == null) {
            Toast.makeText(this, "Conecta primero la carpeta de la biblioteca.", Toast.LENGTH_LONG).show()
            return
        }
        val progress = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Comprobando catalogación")
            .setMessage("Leyendo el archivo y reconciliando los metadatos actuales.")
            .setCancelable(false).show()
        lifecycleScope.launch {
            try {
                val (records, preview) = withContext(Dispatchers.IO) {
                    val records = contentResolver.openInputStream(uri)?.use {
                        com.javierrb35.bibliotecaia.catalog.OneOffCatalogPatch.read(it)
                    } ?: error("No se puede leer el JSON.")
                    check(SharedLibrary.uri(app) == connection) { "La biblioteca ha cambiado." }
                    check(SharedLibrary.refreshCatalogue(app, db).errors.isEmpty()) {
                        "No se ha podido comprobar la carpeta de la biblioteca. No se importará nada."
                    }
                    check(SharedLibrary.uri(app) == connection) { "La biblioteca ha cambiado." }
                    records to com.javierrb35.bibliotecaia.catalog.OneOffCatalogPatch.preview(db, records)
                }
                progress.dismiss()
                val dialog = androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Importación excepcional de catalogación")
                    .setMessage(preview.summary + "\n\nSolo se completarán campos ausentes. Los argumentos nuevos son preliminares. No se modificarán originales ni datos de lectura.")
                    .setNegativeButton(android.R.string.cancel, null)
                if (preview.entries.isNotEmpty()) dialog.setPositiveButton("Aplicar una vez") { _, _ ->
                    val applying = androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Aplicando catalogación")
                        .setMessage("Comprobando de nuevo y guardando los metadatos.")
                        .setCancelable(false).show()
                    lifecycleScope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                check(SharedLibrary.uri(app) == connection) { "La biblioteca ha cambiado." }
                                check(SharedLibrary.refreshCatalogue(app, db).errors.isEmpty()) {
                                    "La biblioteca no está disponible. No se importará nada."
                                }
                                check(SharedLibrary.uri(app) == connection) { "La biblioteca ha cambiado." }
                                withContext(kotlinx.coroutines.NonCancellable) {
                                    val report = com.javierrb35.bibliotecaia.catalog.OneOffCatalogPatch.apply(db, records, preview)
                                    catalogPatchPrefs().edit().putBoolean("applied", true).apply()
                                    report
                                }
                            }
                            catalogPatchButton?.visibility = View.GONE
                            androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                                .setTitle("Catalogación incorporada")
                                .setMessage(result.summary + "\n\nDatos guardados en este dispositivo.")
                                .setPositiveButton("Entendido", null).show()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                                .setTitle("No se ha aplicado la importación")
                                .setMessage(com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo validar el archivo."))
                                .setPositiveButton("Entendido", null).show()
                        } finally { applying.dismiss() }
                    }
                }
                dialog.show()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Archivo no importado")
                    .setMessage(com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "No se pudo comprobar el JSON."))
                    .setPositiveButton("Entendido", null).show()
            } finally { progress.dismiss() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Opened from the library to connect it: once connected, go back to the books.
        val openedToConnect = intent.getBooleanExtra(StorageSetupWizard.EXTRA_OPEN, false)
        setupWizard = StorageSetupWizard(this, db, { refreshUnifiedStatus() }) {
            if (openedToConnect && !isFinishing) finish()
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }
        val root = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(ContextCompat.getColor(this@SettingsActivity, R.color.bia_background))
            addView(layout)
        }
        setContentView(root)

        header(layout, getString(R.string.settings_title))
        hint(layout, getString(R.string.settings_subtitle))
        section(layout, "Biblioteca")
        val setupCard = card(layout)
        unifiedStatus = hint(setupCard, "")
        unifiedAction = action(setupCard, "Configurar biblioteca", primary = true) { setupWizard.start() }
        action(setupCard, "Actualizar catálogo de la biblioteca") {
            val app = applicationContext
            if (!SharedLibrary.configured(app) || !SharedLibrary.hasAccess(app)) {
                Toast.makeText(this, "Conecta primero la carpeta de la biblioteca.", Toast.LENGTH_LONG).show()
            } else lifecycleScope.launch {
                Toast.makeText(this@SettingsActivity, "Leyendo el catálogo de Windows; con muchos libros Drive puede tardar un minuto…", Toast.LENGTH_LONG).show()
                val message = try {
                    val catalogue = com.javierrb35.bibliotecaia.sync.PcCatalogue
                    val outcome = catalogue.refresh(app, db)
                    val published = if (catalogue.needsPublish(app)) catalogue.publishLocal(app, db, emptySet()).errors else emptyList()
                    CatalogueRefreshText.message(outcome, catalogue.status(app), published)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { UserMessage.of(e, "No se pudo leer la lista de libros de la carpeta. Comprueba la conexión y vuelve a intentarlo; no se ha cambiado nada.") }
                // Long enough to read (a toast truncates the warnings).
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Catálogo de la biblioteca").setMessage(message)
                    .setPositiveButton(android.R.string.ok, null).show()
                refreshUnifiedStatus()
            }
        }
        action(setupCard, LibraryArrivalsActivity.TITLE) {
            startActivity(Intent(this, LibraryArrivalsActivity::class.java))
        }
        // Moved from the library screen (pantalla principal limpia); runs and reports there.
        action(setupCard, getString(R.string.central_missing_title)) {
            LibraryShortcuts.open(this, LibraryShortcuts.MISSING_ORIGINALS)
        }
        hint(setupCard, "Se abre en la biblioteca, donde verás el resultado.")
        // Restoration is not another configuration process.
        action(setupCard, "Recuperar una copia") {
            if (BackupRoutine.status(this).recoveryPending) recoverPreviousBackup()
            else androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Recuperar una copia")
                .setMessage("No hay ninguna copia pendiente de recuperar. Para consultar una copia antigua sin modificarla, ábrela desde «Toda la biblioteca» cuando no haya carpeta de biblioteca conectada.")
                .setPositiveButton("Entendido", null).show()
        }
        refreshUnifiedStatus()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { SharedLibrary.changes.collect { refreshUnifiedStatus() } }
                launch { com.javierrb35.bibliotecaia.sync.PcCatalogue.changes.collect { refreshUnifiedStatus() } }
            }
        }

        section(layout, "Inteligencia artificial")
        val aiCard = card(layout)
        aiStatus = hint(aiCard, "")
        action(aiCard, "Configurar inteligencia artificial") {
            startActivity(Intent(this, AiSetupActivity::class.java))
        }
        // Catalogación automática de libros nuevos (#142).
        val autoCatalog = com.google.android.material.switchmaterial.SwitchMaterial(this).apply {
            text = getString(R.string.settings_auto_catalog_new)
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.bia_text))
            isChecked = com.javierrb35.bibliotecaia.catalog.AutoCatalogSettings
                .newBooksEnabled(applicationContext)
            setOnCheckedChangeListener { _, checked ->
                com.javierrb35.bibliotecaia.catalog.AutoCatalogSettings
                    .setNewBooksEnabled(applicationContext, checked)
            }
        }
        aiCard.addView(autoCatalog, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        hint(aiCard, getString(R.string.settings_auto_catalog_hint))
        // Moved from the library screen; the queue and its progress stay there.
        action(aiCard, getString(R.string.catalog_auto_all)) {
            LibraryShortcuts.open(this, LibraryShortcuts.CATALOG_ALL)
        }
        hint(aiCard, "Se abre en la biblioteca, que te pedirá confirmación antes de empezar.")
        refreshAiStatus()

        section(layout, getString(R.string.settings_reading_section))
        val readingCard = card(layout)
        readingCard.addView(com.google.android.material.switchmaterial.SwitchMaterial(this).apply {
            text = getString(R.string.settings_keep_screen_on)
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.bia_text))
            isChecked = ScreenAwake.enabled(applicationContext)
            setOnCheckedChangeListener { _, checked -> ScreenAwake.setEnabled(this@SettingsActivity, checked) }
        }, LinearLayout.LayoutParams(-1, -2))
        hint(readingCard, getString(R.string.settings_keep_screen_on_hint))
        action(readingCard, getString(R.string.settings_reading_analytics)) {
            startActivity(Intent(this, com.javierrb35.bibliotecaia.analytics.ReadingDashboardActivity::class.java))
        }
        action(readingCard, getString(R.string.settings_organize)) {
            startActivity(Intent(this, OrganizeActivity::class.java))
        }

        section(layout, "Kindle")
        val kindleCard = card(layout)
        kindleStatus = hint(kindleCard, "")
        kindleSetupButton = action(kindleCard, "Configurar «Enviar a Kindle»") {
            com.javierrb35.bibliotecaia.kindle.KindleSetupActivity.start(this)
        }
        refreshKindleStatus()

        section(layout, getString(R.string.settings_updates))
        val updatesCard = card(layout)
        action(updatesCard, getString(R.string.settings_updates_check)) { checkUpdates() }
        // Revisión UX 1.0: a switch that shows its state, not a button that may do nothing.
        updateNotices = com.google.android.material.switchmaterial.SwitchMaterial(this).apply {
            text = getString(R.string.settings_updates_notifications)
            textSize = 14f
            minHeight = dp(48)
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.bia_text))
            setOnClickListener { enableBackgroundNotifications() }
        }
        updatesCard.addView(updateNotices, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        updateNoticesStatus = hint(updatesCard, "")
        refreshUpdateNotices()
        hint(updatesCard, getString(R.string.settings_updates_short_note))

        // UX mejora 11: rarely needed checks, folded away until asked for.
        val advancedCard = card(layout)
        val advancedToggle = action(layout, getString(R.string.settings_advanced_show)) {}
        layout.removeView(advancedToggle)
        layout.addView(advancedToggle, layout.indexOfChild(advancedCard),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(21) })
        advancedCard.visibility = View.GONE
        (advancedCard.layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
        advancedToggle.setOnClickListener {
            val open = advancedCard.visibility != View.VISIBLE
            advancedCard.visibility = if (open) View.VISIBLE else View.GONE
            advancedToggle.setText(if (open) R.string.settings_advanced_hide else R.string.settings_advanced_show)
        }
        hint(advancedCard, getString(R.string.settings_advanced_hint))
        action(advancedCard, "Comprobar acceso a la carpeta de la biblioteca") {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Comprobar acceso sin cambiar tu biblioteca")
                .setMessage("Selecciona la carpeta BibliotecaAI de Google Drive. Solo se lee la carpeta; no se escribe nada. Si Drive no aparece, ese proveedor no ofrece selección de carpeta en este dispositivo.")
                .setPositiveButton("Seleccionar carpeta") { _, _ -> sharedFolderProbe.launch(null) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        action(advancedCard, "Diagnóstico del catálogo") { askCatalogueDiagnosis() }
        // Durations of the catalogue re-read and search index rebuild (counts and times only).
        action(advancedCard, "Ver tiempos medidos") { showTimings() }
        if (!catalogPatchPrefs().getBoolean("applied", false)) {
            catalogPatchButton = action(advancedCard, "Importar catalogación excepcional (JSON)") {
                catalogPatchPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
        }

        section(layout, getString(R.string.settings_about))
        hint(layout, getString(R.string.settings_about_text, BuildConfig.VERSION_NAME))
        setupWizard.restore(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(StorageSetupWizard.EXTRA_OPEN, false))
            window.decorView.post { setupWizard.start() }
        refreshUnifiedStatus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::setupWizard.isInitialized) setupWizard.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        refreshAiStatus()
        refreshUpdateNotices()
        if (::kindleStatus.isInitialized) refreshKindleStatus()
        if (::backupStatus.isInitialized) refreshBackupStatus()
        refreshUnifiedStatus()
    }

    private fun refreshAiStatus() {
        if (!::aiStatus.isInitialized) return
        // Gemini is the one that matters; the optional ones are named only once they have a key.
        aiStatus.text = AiKeyStore.providers().filter {
            it == AiClients.GEMINI || !AiKeyStore.getKey(this, it).isNullOrBlank()
        }.joinToString(" · ") { provider ->
            val saved = !AiKeyStore.getKey(this, provider).isNullOrBlank()
            val status = when {
                !saved -> "falta la clave gratuita"
                (provider == AiClients.OPENROUTER || provider == AiClients.CLOUDFLARE) &&
                    !AiFallbackConsent.extraEnabled(this, provider) -> "sin autorización"
                else -> "configurado"
            }
            AiClients.providerName(provider) + ": " + status
        }
    }

    /** Read-only: what Drive lists, the local catalogue and Room; optional search terms. */
    private fun askCatalogueDiagnosis() {
        val app = applicationContext
        if (!SharedLibrary.configured(app) || !SharedLibrary.hasAccess(app)) {
            Toast.makeText(this, "Conecta primero la carpeta de la biblioteca.", Toast.LENGTH_LONG).show()
            return
        }
        val input = android.widget.EditText(this).apply {
            hint = "Títulos, autores o archivos, separados por comas (opcional)"
            setSingleLine(false)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Diagnóstico del catálogo")
            .setMessage("Solo lee: no cambia la biblioteca, ni tus libros ni tus datos.")
            .setView(input)
            .setPositiveButton("Analizar") { _, _ -> runCatalogueDiagnosis(input.text.toString().split(',')) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun runCatalogueDiagnosis(terms: List<String>) {
        val app = applicationContext
        val progress = androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Diagnóstico del catálogo")
            .setMessage("Leyendo lo que muestra Drive y el catálogo de este dispositivo…").setCancelable(false).show()
        lifecycleScope.launch {
            val result = try { com.javierrb35.bibliotecaia.sync.PcCatalogue.diagnose(app, db, terms) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { com.javierrb35.bibliotecaia.sync.PcCatalogue.Diagnosis(
                    "No se pudo completar el diagnóstico: " + (e.message ?: e.javaClass.simpleName), 0, emptyList()) }
            progress.dismiss()
            if (isFinishing || isDestroyed) return@launch
            val builder = androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Diagnóstico del catálogo")
                .setMessage(result.text)
                .setPositiveButton("Copiar") { _, _ ->
                    getSystemService(android.content.ClipboardManager::class.java)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("Diagnóstico BibliotecaAI", result.text))
                    Toast.makeText(this@SettingsActivity, "Diagnóstico copiado.", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
            if (result.missing > 0 || result.removed.isNotEmpty())
                builder.setNeutralButton("Recuperar fichas…") { _, _ -> confirmCatalogueRecovery(result) }
            builder.show()
        }
    }

    private fun confirmCatalogueRecovery(result: com.javierrb35.bibliotecaia.sync.PcCatalogue.Diagnosis) {
        val removed = result.removed
        val text = CatalogueRefreshText.recovery(result.missing, removed.size)
        val builder = androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Recuperar fichas").setMessage(text)
            .setNegativeButton(android.R.string.cancel, null)
        if (result.missing > 0) builder.setPositiveButton("Recuperar ${result.missing}") { _, _ -> recoverCatalogue(emptySet()) }
        if (removed.isNotEmpty()) builder.setNeutralButton("Elegir quitados…") { _, _ ->
            val chosen = BooleanArray(removed.size)
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Mostrar de nuevo libros que quitaste")
                .setMultiChoiceItems(removed.map { it.second }.toTypedArray(), chosen) { _, i, on -> chosen[i] = on }
                .setPositiveButton("Recuperar") { _, _ ->
                    recoverCatalogue(removed.filterIndexed { i, _ -> chosen[i] }.map { it.first }.toSet())
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        builder.show()
    }

    private fun recoverCatalogue(restore: Set<String>) {
        val app = applicationContext
        val progress = androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Recuperar fichas")
            .setMessage("Leyendo de nuevo solo los paquetes que contienen esas fichas…").setCancelable(false).show()
        lifecycleScope.launch {
            val message = try {
                val catalogue = com.javierrb35.bibliotecaia.sync.PcCatalogue
                CatalogueRefreshText.message(catalogue.recoverMissing(app, db, restore), catalogue.status(app), emptyList())
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { UserMessage.of(e, "No se pudo completar la recuperación. Vuelve a intentarlo dentro de unos minutos.") + " No se ha borrado nada." }
            progress.dismiss()
            if (isFinishing || isDestroyed) return@launch
            androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity).setTitle("Recuperar fichas")
                .setMessage(message).setPositiveButton(android.R.string.ok, null).show()
            refreshUnifiedStatus()
        }
    }

    private fun showTimings() {
        val text = com.javierrb35.bibliotecaia.analytics.PerfLog.text(this)
            .ifBlank { "Todavía no hay tiempos medidos. Se registran al leer el catálogo de Windows y al reconstruir el índice de búsqueda." }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Tiempos medidos")
            .setMessage(text)
            .setPositiveButton("Copiar") { _, _ ->
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Tiempos BibliotecaAI", text))
                Toast.makeText(this, "Tiempos copiados.", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Borrar") { _, _ -> com.javierrb35.bibliotecaia.analytics.PerfLog.clear(this) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshUnifiedStatus() {
        if (!::unifiedStatus.isInitialized) return
        val app = applicationContext
        val access = SharedLibrary.writeAccess(app)
        if (!SharedLibrary.configured(app)) {
            unifiedStatus.text = "Conecta la carpeta de la biblioteca (en Drive) para ver todos tus libros y descargar cada uno cuando lo pidas. Tus notas, posiciones y clasificaciones se guardan solo en este dispositivo."
            unifiedAction.text = "Configurar biblioteca"
            return
        }
        unifiedStatus.text = (if (access == com.javierrb35.bibliotecaia.sync.SharedWriteAccess.READY)
            "Biblioteca conectada. Ves todos los libros de la carpeta y descargas cada uno solo cuando lo pides. Los libros que importes en este dispositivo se suben solos a la biblioteca. Tus notas, posiciones y clasificaciones se guardan solo aquí."
        else access.message + " No se borrará ningún dato.")
        unifiedStatus.append("\n" + SharedLibrary.status(app))
        unifiedAction.text = if (access == com.javierrb35.bibliotecaia.sync.SharedWriteAccess.READY) "Comprobar configuración" else "Resolver configuración"
    }

    private fun refreshBackupStatus() {
        refreshUnifiedStatus()
        if (!::backupStatus.isInitialized) return
        val state = BackupRoutine.status(this)
        backupStatus.text = when {
            state.recoveryPending -> getString(R.string.settings_backup_recovery_required)
            state.uri == null -> getString(R.string.settings_backup_not_configured)
            state.lastSuccess == 0L -> getString(R.string.settings_backup_not_verified)
            state.missingTitles.isNotEmpty() -> "Copia verificada con originales ausentes: " + state.missingTitles.size +
                "\n" + state.missingTitles.joinToString("\n").take(800)
            else -> getString(R.string.settings_backup_last_verified,
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(state.lastSuccess)))
        }
        backupStatus.setTextColor(ContextCompat.getColor(this,
            if (state.recoveryPending || state.uri == null) R.color.bia_accent
            else R.color.bia_text))
        backupError.visibility = if (state.lastError.isBlank()) View.GONE else View.VISIBLE
        backupError.text = if (state.lastError.isBlank()) "" else
            getString(R.string.settings_backup_last_error, state.lastError)
        backupRecovery.visibility = if (state.recoveryPending) View.VISIBLE else View.GONE
        backupPrimary.text = getString(R.string.settings_backup_create_now)
        backupPrimary.isEnabled = !backupBusy && !state.recoveryPending
    }

    private fun chooseBackupDestination() {
        // Scriptura's two explicit SAF choices: create once, or reuse an
        // existing file. CreateDocument alone cannot overwrite an existing ZIP.
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.settings_backup_pick_destination)
            .setItems(arrayOf(
                getString(R.string.settings_backup_choose_new),
                getString(R.string.settings_backup_choose_existing)
            )) { _, option ->
                val create = option == 0
                val intent = Intent(
                    if (create) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT
                ).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    if (create) putExtra(Intent.EXTRA_TITLE, "BibliotecaIA-completa.zip")
                }
                if (create) createBackup.launch(intent) else selectExistingBackup.launch(intent)
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun persistBackupPermission(uri: Uri, resultFlags: Int): Boolean {
        return try {
            val mask = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            require((resultFlags and mask) == mask) {
                getString(R.string.settings_backup_permission_error)
            }
            contentResolver.takePersistableUriPermission(uri, mask)
            true
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.settings_backup_permission_error),
                Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun exportTo(uri: Uri, replaceExisting: Boolean) {
        if (backupBusy) return
        backupBusy = true
        refreshBackupStatus()
        backupStatus.text = getString(R.string.settings_backup_in_progress)
        lifecycleScope.launch {
            try {
                val result = BackupRoutine.save(applicationContext, db, BuildConfig.VERSION_NAME,
                    force = true, chosenUri = uri, replaceExisting = replaceExisting)
                refreshBackupStatus()
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(R.string.backup_export_done_title)
                    .setMessage(if (result == BackupRoutine.Result.PARTIAL)
                        "Copia guardada y verificada, pero incompleta. Se conservan los datos, notas y posiciones de todos los libros. No se han encontrado los originales de:\n\n" +
                            BackupRoutine.status(this@SettingsActivity).missingTitles.joinToString("\n") +
                            "\n\nPuedes reincorporarlos más adelante."
                        else getString(R.string.settings_backup_verified_message))
                    .setPositiveButton(R.string.dialog_ok, null).show()
            } catch (error: Exception) {
                refreshBackupStatus()
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(R.string.settings_backup_error_title)
                    .setMessage(com.javierrb35.bibliotecaia.ui.UserMessage.of(error, getString(R.string.backup_error_generic)))
                    .setPositiveButton(R.string.dialog_ok, null).show()
            } finally {
                backupBusy = false
                refreshBackupStatus()
            }
        }
    }

    private fun recoverPreviousBackup() {
        if (backupBusy) return
        backupBusy = true
        lifecycleScope.launch {
            try {
                BackupRoutine.recover(applicationContext, db, BuildConfig.VERSION_NAME)
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(R.string.settings_backup_recover_previous)
                    .setMessage(R.string.settings_backup_recovered)
                    .setPositiveButton(R.string.dialog_ok, null).show()
            } catch (error: Exception) {
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(R.string.settings_backup_error_title)
                    .setMessage(com.javierrb35.bibliotecaia.ui.UserMessage.of(error, getString(R.string.backup_error_generic)))
                    .setPositiveButton(R.string.dialog_ok, null).show()
            } finally {
                backupBusy = false
                refreshBackupStatus()
            }
        }
    }

    private fun confirmLegacyRestore(uri: Uri) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.settings_backup_legacy)
            .setMessage(R.string.backup_legacy_warning)
            .setPositiveButton(R.string.dialog_ok) { _, _ -> restoreLegacy(uri) }
            .setNegativeButton(R.string.dialog_cancel, null).show()
    }

    private fun restoreLegacy(uri: Uri) {
        if (backupBusy) return
        backupBusy = true
        lifecycleScope.launch {
            try {
                val report = withContext(Dispatchers.IO) {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                        it.readText()
                    } ?: throw IllegalArgumentException("Archivo no legible.")
                    BackupManager(db, BuildConfig.VERSION_NAME).restoreJson(text)
                }
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(R.string.backup_restore_done_title)
                    .setMessage(getString(R.string.backup_legacy_result, report.booksRestored))
                    .setPositiveButton(R.string.dialog_ok, null).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, getString(R.string.backup_error,
                    com.javierrb35.bibliotecaia.ui.UserMessage.of(e, getString(R.string.backup_error_generic))), Toast.LENGTH_LONG).show()
            } finally {
                backupBusy = false
            }
        }
    }

    private fun enableBackgroundNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // Only Android can turn them off (or back on once blocked there).
            openNotificationSettings()
        }
        refreshUpdateNotices()
    }

    private fun checkUpdates() {
        if (BuildConfig.QA_BUILD) {
            Toast.makeText(this, "Compilación QA aislada. No se instalarán actualizaciones de producción.", Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                UpdateChecker.check(BuildConfig.VERSION_NAME)
            }
            val release = when (result) {
                is UpdateChecker.CheckResult.Available -> result.release
                UpdateChecker.CheckResult.Current -> {
                    Toast.makeText(this@SettingsActivity, R.string.updates_none, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                is UpdateChecker.CheckResult.Unavailable -> {
                    androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("No se pudo comprobar la actualización")
                        .setMessage(result.reason + "\n\nVersión instalada: " + BuildConfig.VERSION_NAME)
                        .setPositiveButton("Reintentar") { _, _ -> checkUpdates() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return@launch
                }
            }
            androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                .setTitle(getString(R.string.updates_available, release.versionName))
                .setMessage(UpdateNotes.detail(release.notes))
                .setPositiveButton("Instalar actualización") { _, _ ->
                    UpdateInstaller.start(this@SettingsActivity, release)
                }
                .setNegativeButton(R.string.dialog_cancel, null)
                .show()
        }
    }

    // ---------- OLED settings: compact premium cards, proper Android touch targets ----------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun header(parent: LinearLayout, value: String) {
        val masthead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        masthead.addView(android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_editorial_back)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            contentDescription = "Volver"
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.bg_premium_note)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        masthead.addView(TextView(this).apply {
            text = "Biblioteca IA"
            textSize = 20f
            setTypeface(EditorialTypeface.serif(context), Typeface.BOLD)
            setTextColor(getColor(R.color.bia_text))
            setPadding(dp(12), 0, 0, 0)
        })
        parent.addView(masthead)
        parent.addView(TextView(this).apply {
            text = value
            textSize = 33f
            typeface = EditorialTypeface.serif(context)
            setTextColor(getColor(R.color.bia_text))
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            setPadding(0, dp(14), 0, dp(4))
        })
    }

    private fun section(parent: LinearLayout, value: String) {
        parent.addView(TextView(this).apply {
            text = value
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.bia_accent))
            setPadding(0, dp(21), 0, dp(9))
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        })
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(14), dp(17), dp(14))
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@SettingsActivity, R.color.bia_surface))
                cornerRadius = dp(17).toFloat()
                setStroke(dp(1), ContextCompat.getColor(this@SettingsActivity, R.color.bia_outline))
            }
        }
        parent.addView(content, LinearLayout.LayoutParams(-1, -2))
        return content
    }

    private fun action(
        parent: LinearLayout,
        label: String,
        primary: Boolean = false,
        onClick: () -> Unit,
    ): MaterialButton {
        val button = MaterialButton(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            minHeight = dp(48)
            cornerRadius = dp(12)
            insetTop = 0
            insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this@SettingsActivity,
                    if (primary) R.color.bia_accent else R.color.bia_surface_high)
            )
            setTextColor(ContextCompat.getColor(this@SettingsActivity,
                if (primary) R.color.bia_background else R.color.bia_text))
            if (!primary) {
                strokeWidth = dp(1)
                strokeColor = ColorStateList.valueOf(
                    ContextCompat.getColor(this@SettingsActivity, R.color.bia_outline))
            }
            setOnClickListener { onClick() }
        }
        val params = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
        }
        parent.addView(button, params)
        return button
    }

    private fun refreshKindleStatus() {
        val config = com.javierrb35.bibliotecaia.kindle.KindleSettings.current(this)
        kindleStatus.text = when {
            config == null -> "Envía libros EPUB a tu Kindle por correo. Un asistente te guía paso a paso."
            config.tested -> "Configurado: ${config.kindle}, enviando desde ${config.sender}."
            else -> "Configurado sin prueba confirmada: ${config.kindle}, enviando desde ${config.sender}."
        }
        kindleSetupButton.text = if (config == null) "Configurar «Enviar a Kindle»" else "Revisar o cambiar «Enviar a Kindle»"
    }

    private fun hint(parent: LinearLayout, value: String): TextView {
        val view = TextView(this).apply {
            text = value
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.bia_text_secondary))
            setLineSpacing(dp(2).toFloat(), 1.08f)
            setPadding(0, dp(3), 0, dp(4))
            if (value.length > 210) {
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
                contentDescription = "Mostrar información completa: " + value
                isClickable = true
                isFocusable = true
                setOnClickListener { maxLines = if (maxLines == 3) Integer.MAX_VALUE else 3 }
            }
        }
        parent.addView(view)
        return view
    }
}
