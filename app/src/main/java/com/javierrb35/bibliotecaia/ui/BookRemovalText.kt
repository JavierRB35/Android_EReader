package com.javierrb35.bibliotecaia.ui

/**
 * Textos de «quitar un libro de mi biblioteca». Desde ADR-010 cada dispositivo es
 * independiente: la acción solo borra en ESTE dispositivo (ficha, notas, marcadores,
 * posición y copia local; SharedLibrary.deletePermanent → BookDeletion) y deja una marca
 * local para que el catálogo no lo vuelva a añadir. Nunca toca el original de Drive ni
 * otros dispositivos, así que los avisos no deben prometerlo.
 */
object BookRemovalText {
    const val ACTION = "Quitar de mi biblioteca"
    const val SHORT_ACTION = "Quitar"
    const val ACTION_DESCRIPTION = "Quitar de mi biblioteca en este dispositivo"
    const val CONFIRM = "Quitar"
    const val QUEUED = "Se quitará de este dispositivo. Consulta el progreso en la biblioteca."

    private const val STAYS_SINGLE = "El libro seguirá en la carpeta de la biblioteca: no se borra el original " +
        "de Drive ni cambia nada en otros dispositivos."
    private const val STAYS_BATCH = "Los libros seguirán en la carpeta de la biblioteca: no se borra ningún " +
        "original de Drive ni cambia nada en otros dispositivos."

    fun singleTitle() = ACTION

    fun singleMessage(title: String) =
        "«$title» dejará de aparecer en este dispositivo y se borrarán aquí sus notas, marcadores " +
            "y posición de lectura.\n\n$STAYS_SINGLE"

    fun batchTitle(count: Int) = "Quitar $count ${if (count == 1) "libro" else "libros"} de mi biblioteca"

    fun batchMessage(details: String) =
        "$details\n\nDejarán de aparecer en este dispositivo y se borrarán aquí sus notas, marcadores " +
            "y posiciones (solo los formatos seleccionados).\n\n$STAYS_BATCH"
}
