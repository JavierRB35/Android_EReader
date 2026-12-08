package com.javierrb35.bibliotecaia.kindle

import java.text.Normalizer
import java.util.Locale

/**
 * Reglas puras de «Enviar a Kindle» por correo (sin dependencias de Android,
 * probadas en JVM). Amazon recibe el libro en la dirección @kindle.com del
 * usuario y solo lo acepta si llega desde un remitente aprobado en su cuenta.
 */
object KindleRules {
    const val KINDLE_DOMAIN = "kindle.com"

    /** Límite de Amazon para un correo a Send to Kindle (adjuntos incluidos). */
    const val AMAZON_LIMIT_BYTES = 50L * 1024 * 1024

    /** Gmail y la mayoría de servicios no adjuntan más de 25 MB: por encima
     * convierten el adjunto en un enlace que el Kindle no puede recibir. */
    const val MAIL_APP_LIMIT_BYTES = 25L * 1024 * 1024

    /** Tipos con los que se ofrece el adjunto, por orden: algunas apps de
     * correo no declaran application/epub+zip y sí cualquier archivo. */
    val ATTACHMENT_TYPES = listOf("application/epub+zip", "application/octet-stream", "*/*")

    /** Tiendas de Amazon para abrir la página correcta de la cuenta. */
    val STORES: List<Pair<String, String>> = listOf(
        "amazon.es" to "España (amazon.es)",
        "amazon.com" to "Estados Unidos (amazon.com)",
        "amazon.com.mx" to "México (amazon.com.mx)",
        "amazon.co.uk" to "Reino Unido (amazon.co.uk)",
        "amazon.de" to "Alemania (amazon.de)",
        "amazon.fr" to "Francia (amazon.fr)",
        "amazon.it" to "Italia (amazon.it)"
    )
    const val DEFAULT_STORE = "amazon.es"

    fun store(raw: String?): String =
        STORES.firstOrNull { it.first == raw }?.first ?: DEFAULT_STORE

    /** Página «Gestionar contenido y dispositivos», pestaña Preferencias. */
    fun preferencesUrl(store: String): String =
        "https://www.${store(store)}/hz/mycd/myx#/home/settings/payment"

    /** Ayuda oficial: añadir un correo a la lista de remitentes aprobados. */
    fun approvedSenderHelpUrl(store: String): String =
        "https://www.${store(store)}/gp/help/customer/display.html?nodeId=GX9XLEVV8G4DB28H"

    private val LOCAL_PART = Regex("^[A-Za-z0-9._%+-]+$")
    private val DOMAIN = Regex("^[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+$")

    sealed class AddressCheck {
        data class Valid(val address: String) : AddressCheck()
        data class Invalid(val reason: String) : AddressCheck()
    }

    /**
     * Normaliza la dirección del Kindle. Acepta el nombre suelto («javi_abc»)
     * y añade @kindle.com; rechaza cualquier otro dominio, incluido el antiguo
     * @free.kindle.com que Amazon ya no admite.
     */
    fun kindleAddress(raw: String): AddressCheck {
        val value = raw.trim().replace(" ", "")
        if (value.isEmpty()) return AddressCheck.Invalid("Escribe la dirección de tu Kindle.")
        val at = value.indexOf('@')
        val local = if (at < 0) value else value.substring(0, at)
        val domain = if (at < 0) KINDLE_DOMAIN else value.substring(at + 1).lowercase(Locale.ROOT)
        if (value.count { it == '@' } > 1 || local.isEmpty() || !LOCAL_PART.matches(local) ||
            local.startsWith('.') || local.endsWith('.') || local.contains("..")) {
            return AddressCheck.Invalid("La dirección no es válida. Cópiala tal como aparece en Amazon.")
        }
        if (domain == "free.$KINDLE_DOMAIN") {
            return AddressCheck.Invalid("Amazon ya no usa @free.kindle.com. Escribe la dirección que termina en @kindle.com.")
        }
        if (domain != KINDLE_DOMAIN) {
            return AddressCheck.Invalid("La dirección del Kindle siempre termina en @kindle.com.")
        }
        return AddressCheck.Valid("$local@$KINDLE_DOMAIN")
    }

    /** Correo desde el que el usuario envía (el que debe aprobar en Amazon). */
    fun senderAddress(raw: String): AddressCheck {
        val value = raw.trim()
        val at = value.indexOf('@')
        if (at <= 0 || value.count { it == '@' } != 1) {
            return AddressCheck.Invalid("Escribe tu correo completo, por ejemplo nombre@gmail.com.")
        }
        val local = value.substring(0, at)
        val domain = value.substring(at + 1).lowercase(Locale.ROOT)
        if (!LOCAL_PART.matches(local) || !DOMAIN.matches(domain)) {
            return AddressCheck.Invalid("Ese correo no parece válido. Revísalo.")
        }
        if (domain == KINDLE_DOMAIN || domain.endsWith(".$KINDLE_DOMAIN")) {
            return AddressCheck.Invalid("Aquí va tu correo personal (Gmail, Outlook…), no el del Kindle.")
        }
        return AddressCheck.Valid("$local@$domain")
    }

    enum class SizeVerdict { OK, LARGE_FOR_MAIL, TOO_LARGE }

    fun size(bytes: Long): SizeVerdict = when {
        bytes > AMAZON_LIMIT_BYTES -> SizeVerdict.TOO_LARGE
        bytes > MAIL_APP_LIMIT_BYTES -> SizeVerdict.LARGE_FOR_MAIL
        else -> SizeVerdict.OK
    }

    fun megabytes(bytes: Long): String =
        String.format(Locale("es", "ES"), "%.1f MB", bytes / (1024.0 * 1024.0))

    /**
     * Nombre del adjunto: el título sin acentos ni caracteres que rechazan
     * algunos servicios de correo, con extensión .epub. El título que muestra
     * el Kindle sale de los metadatos del EPUB, no de este nombre.
     */
    fun attachmentName(title: String): String {
        val plain = Normalizer.normalize(title, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^A-Za-z0-9 ._()-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '-')
            .take(80)
            .trim()
        return (plain.ifEmpty { "libro" }) + ".epub"
    }
}
