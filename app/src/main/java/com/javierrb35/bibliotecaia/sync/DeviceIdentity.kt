package com.javierrb35.bibliotecaia.sync

import android.content.Context
import java.util.UUID

/**
 * Stable identity of this installation. It names this device's own catalogue
 * file (`_Catalogo/_Dispositivos/bia-dispositivo-v1-<id>-…`) and the reading
 * activity it records. Kept in the same preferences file and key as before
 * ADR-010 so existing installations keep their identity (and their catalogue).
 */
object DeviceIdentity {
    private const val PREFS = "biblioteca_position_saf_sync"
    private const val DEVICE = "device"

    // UI, reader and WorkManager can request the first ID concurrently.
    // Never generate two identities for the same installation.
    @Synchronized
    fun id(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(DEVICE, null)?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "")
        check(prefs.edit().putString(DEVICE, id).commit()) {
            "No se pudo conservar la identidad local del dispositivo."
        }
        return id
    }
}
