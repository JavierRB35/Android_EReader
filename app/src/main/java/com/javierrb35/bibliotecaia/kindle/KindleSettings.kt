package com.javierrb35.bibliotecaia.kindle

import android.content.Context

/**
 * Configuración de «Enviar a Kindle». Solo direcciones de correo y la tienda
 * de Amazon: no se guarda ninguna contraseña ni credencial, porque el envío lo
 * hace la aplicación de correo del propio usuario.
 */
object KindleSettings {
    private const val PREFS = "kindle_send"
    private const val KEY_KINDLE = "kindle_address"
    private const val KEY_SENDER = "sender_address"
    private const val KEY_STORE = "amazon_store"
    private const val KEY_TESTED = "test_confirmed"

    data class Config(val kindle: String, val sender: String, val store: String, val tested: Boolean)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun current(context: Context): Config? {
        val p = prefs(context)
        val kindle = p.getString(KEY_KINDLE, null) ?: return null
        val sender = p.getString(KEY_SENDER, null) ?: return null
        return Config(kindle, sender, KindleRules.store(p.getString(KEY_STORE, null)), p.getBoolean(KEY_TESTED, false))
    }

    fun configured(context: Context): Boolean = current(context) != null

    fun save(context: Context, kindle: String, sender: String, store: String, tested: Boolean) {
        prefs(context).edit()
            .putString(KEY_KINDLE, kindle)
            .putString(KEY_SENDER, sender)
            .putString(KEY_STORE, KindleRules.store(store))
            .putBoolean(KEY_TESTED, tested)
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
