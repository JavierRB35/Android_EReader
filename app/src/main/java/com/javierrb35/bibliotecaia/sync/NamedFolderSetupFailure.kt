package com.javierrb35.bibliotecaia.sync

/** Report the failing operation, not the state of an unrelated saved grant.
 * Keep provider details local; do not include them in analytics or release notes. */
internal class NamedFolderSetupFailure(val stage: Stage, cause: Exception) :
    IllegalStateException(cause.message, cause) {
    enum class Stage(val label: String, val advice: String) {
        FOLDER_ACCESS("Acceso a la carpeta seleccionada",
            "No se ha verificado el acceso completo de lectura y escritura. Selecciona de nuevo la carpeta de Drive. Un archivo individual no concede acceso a la carpeta.")
    }

    fun userMessage(): String = stage.advice + "\n\nEtapa: " + stage.label +
        "\nDetalle: " + (cause?.message?.take(600)?.takeIf { it.isNotBlank() }
            ?: cause?.javaClass?.simpleName ?: "Error no especificado")
}
