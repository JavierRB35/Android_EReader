package com.javierrb35.bibliotecaia.ui

import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class CoverArtTest {
    private fun luminance(color: Int): Double {
        fun channel(shift: Int) = ((color shr shift and 0xff) / 255.0)
            .let { if (it <= .03928) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (light + .05) / (dark + .05)
    }

    @Test fun letteringIsReadableOnEveryCloth() {
        for (cloth in CoverArt.CLOTHS) {
            assertTrue("Title on ${Integer.toHexString(cloth)}", contrast(0xfff4e8d7.toInt(), cloth) >= 7)
            assertTrue("Author on ${Integer.toHexString(cloth)}", contrast(0xffe9c282.toInt(), cloth) >= 4.5)
        }
    }

    @Test fun anAuthorsBooksShareTheirCloth() {
        assertEquals(CoverArt.cloth("Ana María Matute", "Olvidado rey Gudú"), CoverArt.cloth(" ana maría matute", "Aranmanoth"))
        assertEquals(CoverArt.cloth(null, "Anónimo"), CoverArt.cloth("  ", "Anónimo"))
    }
}
