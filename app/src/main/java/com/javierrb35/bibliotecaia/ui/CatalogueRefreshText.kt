package com.javierrb35.bibliotecaia.ui

import com.javierrb35.bibliotecaia.sync.PcCatalogue

/** What a catalogue refresh really did, including what it could not read (no silent «0 nuevos»). */
internal object CatalogueRefreshText {
    fun message(outcome: PcCatalogue.Outcome, status: String, publishErrors: List<String>): String {
        val devices = outcome.devices
        val parts = ArrayList<String>()
        parts += if (outcome.pointer == null && outcome.books == 0) status.ifBlank { "Catálogo no disponible todavía." }
            else "Catálogo actualizado: ${outcome.books} libros en el catálogo; ${outcome.added} fichas nuevas en este dispositivo."
        if (devices.found > 0 || devices.own > 0)
            parts += "Catálogos de otros dispositivos: ${devices.found} (${devices.read} leídos ahora, " +
                "${devices.alreadyRead} ya leídos antes" + (if (devices.failures.isNotEmpty()) ", ${devices.failures.size} con fallos" else "") + ")."
        if (devices.failures.isNotEmpty())
            parts += "Aviso: no se pudo leer todo; se conserva lo ya leído y se reintentará en la próxima actualización.\n· " +
                devices.failures.joinToString("\n· ")
        if (publishErrors.isNotEmpty()) parts += "Libros de este dispositivo: " + publishErrors.joinToString(" · ")
        return parts.joinToString("\n\n")
    }

    fun recovery(missing: Int, removed: Int): String = buildString {
        if (missing > 0) append("Se volverán a crear $missing fichas que están en el catálogo y faltan en este dispositivo. ")
        append("Solo se leen otra vez los paquetes que las contienen; no se descargan libros ni se cambian tus notas, posiciones o valoraciones.")
        if (removed > 0) append("\n\n$removed libros los quitaste tú de este dispositivo y siguen quitados. Si quieres alguno de nuevo, pulsa «Elegir quitados…» y márcalo.")
    }
}
