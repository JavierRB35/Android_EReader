package com.javierrb35.bibliotecaia.kindle

import androidx.core.content.FileProvider

/**
 * Proveedor propio para «Enviar a Kindle»: expone solo la bandeja de salida
 * `cache/kindle-outbox/` a la aplicación de correo elegida, y separado del
 * proveedor de actualizaciones. Nunca comparte la biblioteca ni los originales.
 */
class KindleFileProvider : FileProvider()
