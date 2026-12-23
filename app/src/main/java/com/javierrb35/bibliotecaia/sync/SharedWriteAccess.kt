package com.javierrb35.bibliotecaia.sync

/** A backup is an independent recovery feature, not a write permission.
 * This gate describes persisted access, not network/provider availability. */
enum class SharedWriteAccess(val message: String) {
    READY(""),
    NOT_CONNECTED("Selecciona la carpeta de la biblioteca en Ajustes. No necesitas una copia de seguridad independiente."),
    NO_WRITE_GRANT("La biblioteca no tiene permiso persistente de lectura y escritura. Selecciona de nuevo la carpeta con esos permisos.");

    companion object {
        fun evaluate(configured: Boolean, hasReadWriteGrant: Boolean): SharedWriteAccess =
            when {
                !configured -> NOT_CONNECTED
                !hasReadWriteGrant -> NO_WRITE_GRANT
                else -> READY
            }
    }
}
