package com.javierrb35.bibliotecaia.kindle

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.javierrb35.bibliotecaia.BuildConfig
import com.javierrb35.bibliotecaia.backup.BackupRoutine
import com.javierrb35.bibliotecaia.backup.TempReadingCache
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.BookEntity
import com.javierrb35.bibliotecaia.data.BookFormat
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * «Enviar a Kindle» por correo, sin contraseñas ni OAuth: la app prepara una
 * copia del EPUB y abre la aplicación de correo del usuario con el destinatario
 * @kindle.com y el libro adjunto; el usuario solo pulsa Enviar. Así el correo
 * sale de su propia cuenta, que es la que aprueba en Amazon.
 */
object KindleSender {
    internal const val OUTBOX = "kindle-outbox"
    private const val OUTBOX_RETENTION_MS = 24L * 60 * 60 * 1000

    private fun authority(context: Context) = context.packageName + ".kindle.fileprovider"

    private fun outbox(context: Context): File =
        File(context.applicationContext.cacheDir, OUTBOX).apply { mkdirs() }

    /** Retira adjuntos de envíos anteriores; la app de correo ya los habrá leído. */
    private fun sweepOutbox(context: Context) {
        val limit = System.currentTimeMillis() - OUTBOX_RETENTION_MS
        outbox(context).listFiles()?.forEach { if (it.lastModified() < limit) it.delete() }
    }

    fun hasMailApp(context: Context): Boolean = mailPackages(context).isNotEmpty()

    /** Paquetes de las aplicaciones de correo instaladas (las que abren mailto:). */
    internal fun mailPackages(context: Context): List<String> =
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")), 0)
            .map { it.activityInfo.packageName }
            .distinct()

    /**
     * Abre la app de correo con el adjunto. Devuelve false si no hay ninguna.
     *
     * No se usa `Intent.selector` con `mailto:` dentro de un selector del
     * sistema: en Android 14 de Samsung el selector lo ignora y muestra
     * «Ninguna aplicación puede realizar esta acción». En su lugar se busca
     * cada app de correo y se le dirige un ACTION_SEND explícito.
     */
    fun openMail(activity: AppCompatActivity, attachment: File, kindle: String, subject: String): Boolean {
        val uri = FileProvider.getUriForFile(activity, authority(activity), attachment)
        val pm = activity.packageManager
        fun send(type: String) = Intent(Intent.ACTION_SEND).apply {
            this.type = type
            putExtra(Intent.EXTRA_EMAIL, arrayOf(kindle))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, "Enviado desde Biblioteca IA.")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(attachment.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val targets = mailPackages(activity).mapNotNull { pkg ->
            KindleRules.ATTACHMENT_TYPES.asSequence()
                .map { send(it).setPackage(pkg) }
                .firstOrNull { pm.queryIntentActivities(it, 0).isNotEmpty() }
                ?.also { activity.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        if (targets.isEmpty()) return false
        return try {
            if (targets.size == 1) {
                activity.startActivity(targets.single())
            } else {
                activity.startActivity(Intent.createChooser(targets.first(), "Enviar a Kindle con…")
                    .putExtra(Intent.EXTRA_INITIAL_INTENTS, targets.drop(1).toTypedArray())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    fun noMailAppDialog(activity: AppCompatActivity) {
        AlertDialog.Builder(activity)
            .setTitle("No hay aplicación de correo")
            .setMessage("Para enviar libros al Kindle necesitas una aplicación de correo con tu cuenta " +
                "configurada en este teléfono, por ejemplo Gmail u Outlook. Instálala, inicia sesión y vuelve a intentarlo.")
            .setPositiveButton("Entendido", null)
            .show()
    }

    /** Genera el libro de prueba y abre el correo. */
    fun sendTestBook(activity: AppCompatActivity, kindle: String): Boolean {
        sweepOutbox(activity)
        val file = File(outbox(activity), KindleTestBook.FILE_NAME)
        file.outputStream().use { KindleTestBook.write(it) }
        val opened = openMail(activity, file, kindle, "Prueba de Biblioteca IA")
        if (!opened) noMailAppDialog(activity)
        return opened
    }

    /** Botón «Enviar a Kindle» de la ficha de un libro. */
    fun sendBook(activity: AppCompatActivity, book: BookEntity) {
        val config = KindleSettings.current(activity)
        if (config == null) {
            AlertDialog.Builder(activity)
                .setTitle("Configura «Enviar a Kindle»")
                .setMessage("Antes de enviar el primer libro hay que preparar tu Kindle. " +
                    "Es un asistente de 4 pasos que solo se hace una vez.")
                .setPositiveButton("Empezar") { _, _ -> KindleSetupActivity.start(activity) }
                .setNegativeButton("Ahora no", null)
                .show()
            return
        }
        if (book.format != BookFormat.EPUB) {
            AlertDialog.Builder(activity)
                .setTitle("Formato no admitido")
                .setMessage("Amazon solo acepta libros EPUB por correo. Este libro es " +
                    book.format.name + " y Amazon ya no admite ese formato en «Enviar a Kindle».")
                .setPositiveButton("Entendido", null)
                .show()
            return
        }
        when (KindleRules.size(book.sizeBytes)) {
            KindleRules.SizeVerdict.TOO_LARGE -> {
                AlertDialog.Builder(activity)
                    .setTitle("Libro demasiado grande")
                    .setMessage("Este libro ocupa ${KindleRules.megabytes(book.sizeBytes)} y Amazon " +
                        "no acepta correos de más de 50 MB.")
                    .setPositiveButton("Entendido", null)
                    .show()
                return
            }
            KindleRules.SizeVerdict.LARGE_FOR_MAIL -> confirm(activity, book, config, large = true)
            KindleRules.SizeVerdict.OK -> confirm(activity, book, config, large = false)
        }
    }

    private fun confirm(activity: AppCompatActivity, book: BookEntity, config: KindleSettings.Config, large: Boolean) {
        val message = StringBuilder()
            .append("Se preparará un correo con «").append(book.title).append("» (")
            .append(KindleRules.megabytes(book.sizeBytes)).append(") para ").append(config.kindle).append(".\n\n")
            .append("En tu aplicación de correo, comprueba que envías desde ").append(config.sender)
            .append(" y pulsa Enviar. El libro llegará al Kindle en unos minutos.")
        if (large) {
            message.append("\n\nAtención: ocupa más de 25 MB. Gmail y muchos correos no adjuntan archivos " +
                "tan grandes y los cambian por un enlace, que el Kindle no puede recibir.")
        }
        if (!config.tested) {
            message.append("\n\nTodavía no has confirmado que el libro de prueba llegó. Si este no llega, " +
                "repite el asistente desde Ajustes.")
        }
        AlertDialog.Builder(activity)
            .setTitle("Enviar a Kindle")
            .setMessage(message)
            .setPositiveButton("Preparar correo") { _, _ -> prepareAndOpen(activity, book, config) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun prepareAndOpen(activity: AppCompatActivity, book: BookEntity, config: KindleSettings.Config) {
        if (!hasMailApp(activity)) {
            noMailAppDialog(activity)
            return
        }
        activity.lifecycleScope.launch {
            val app = activity.applicationContext
            var progress: AlertDialog? = null
            TempReadingCache.pin(book.contentHash)
            try {
                val local = TempReadingCache.resolve(app, book)
                val source: File = if (local != null) local else {
                    if (!SharedLibrary.configured(app) && BackupRoutine.centralUri(app) == null) {
                        Toast.makeText(activity, "Conecta la biblioteca para enviar este libro.",
                            Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    val job = coroutineContext[Job]!!
                    val dialog = AlertDialog.Builder(activity)
                        .setTitle("Preparando el libro")
                        .setMessage("Conectando con la biblioteca…")
                        .setNegativeButton("Cancelar") { _, _ -> job.cancel() }
                        .setCancelable(false).create()
                    progress = dialog
                    dialog.show()
                    TempReadingCache.fetch(app, AppDatabase.get(app), BuildConfig.VERSION_NAME, book) { phase ->
                        withContext(Dispatchers.Main) { if (dialog.isShowing) dialog.setMessage(phase) }
                    }
                }
                val attachment = withContext(Dispatchers.IO) {
                    sweepOutbox(app)
                    val target = File(outbox(app), KindleRules.attachmentName(book.title))
                    val part = File(target.path + ".part")
                    source.inputStream().use { input -> part.outputStream().use { input.copyTo(it) } }
                    require(part.length() == book.sizeBytes) { "La copia del libro está incompleta." }
                    target.delete()
                    require(part.renameTo(target)) { "No se pudo preparar el adjunto." }
                    target
                }
                progress?.dismiss()
                progress = null
                if (!openMail(activity, attachment, config.kindle, book.title)) noMailAppDialog(activity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(activity, "No se pudo preparar el libro: " +
                    (com.javierrb35.bibliotecaia.ui.UserMessage.of(e, "inténtalo de nuevo.")), Toast.LENGTH_LONG).show()
            } finally {
                progress?.dismiss()
                TempReadingCache.unpin(book.contentHash)
            }
        }
    }
}
