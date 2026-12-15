package com.javierrb35.bibliotecaia.ui

import com.javierrb35.bibliotecaia.sync.PcCatalogue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueRefreshTextTest {
    @Test fun failedDeviceCatalogueIsNeverHiddenBehindZeroNew() {
        val outcome = PcCatalogue.Outcome("bia-catalogo-v1-75-x.json", 152608, 0,
            PcCatalogue.DeviceReport(found = 2, read = 0, alreadyRead = 1,
                failures = listOf("dispositivo 78f72 n.º 1: no se pudo abrir (FileNotFoundException: Cello error 2)")))
        val text = CatalogueRefreshText.message(outcome, "", emptyList())
        assertTrue(text, text.contains("152608 libros") && text.contains("0 fichas nuevas"))
        assertTrue(text, text.contains("1 con fallos") && text.contains("78f72") && text.contains("se reintentará"))
    }

    @Test fun cleanRefreshHasNoWarning() {
        val text = CatalogueRefreshText.message(PcCatalogue.Outcome("p", 10, 1, PcCatalogue.DeviceReport(found = 1, read = 1)), "", emptyList())
        assertFalse(text, text.contains("Aviso"))
        assertTrue(text, text.contains("1 leídos ahora"))
    }

    @Test fun recoveryNeverPromisesToBringBackRemovedBooks() {
        val text = CatalogueRefreshText.recovery(2, 1)
        assertTrue(text, text.contains("2 fichas") && text.contains("siguen quitados") && text.contains("no se descargan"))
    }
}
