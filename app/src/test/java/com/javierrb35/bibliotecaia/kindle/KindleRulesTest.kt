package com.javierrb35.bibliotecaia.kindle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KindleRulesTest {
    private fun valid(check: KindleRules.AddressCheck) =
        (check as KindleRules.AddressCheck.Valid).address

    @Test
    fun kindleAddressAcceptsFullAddressOrBareName() {
        assertEquals("javi_abc123@kindle.com", valid(KindleRules.kindleAddress(" javi_abc123@Kindle.COM ")))
        assertEquals("javi_abc123@kindle.com", valid(KindleRules.kindleAddress("javi_abc123")))
    }

    @Test
    fun kindleAddressRejectsOtherDomainsAndRetiredFreeDomain() {
        assertTrue(KindleRules.kindleAddress("javi@gmail.com") is KindleRules.AddressCheck.Invalid)
        assertTrue(KindleRules.kindleAddress("javi@free.kindle.com") is KindleRules.AddressCheck.Invalid)
        assertTrue(KindleRules.kindleAddress("") is KindleRules.AddressCheck.Invalid)
        assertTrue(KindleRules.kindleAddress("a@b@kindle.com") is KindleRules.AddressCheck.Invalid)
        assertTrue(KindleRules.kindleAddress(".javi@kindle.com") is KindleRules.AddressCheck.Invalid)
    }

    @Test
    fun senderMustBeAPersonalAddressNotTheKindle() {
        assertEquals("ana.lopez@gmail.com", valid(KindleRules.senderAddress(" ana.lopez@Gmail.com ")))
        assertTrue(KindleRules.senderAddress("ana@kindle.com") is KindleRules.AddressCheck.Invalid)
        assertTrue(KindleRules.senderAddress("ana") is KindleRules.AddressCheck.Invalid)
        assertTrue(KindleRules.senderAddress("ana@gmail") is KindleRules.AddressCheck.Invalid)
    }

    @Test
    fun sizeFollowsAmazonAndMailLimits() {
        val mb = 1024L * 1024
        assertEquals(KindleRules.SizeVerdict.OK, KindleRules.size(25 * mb))
        assertEquals(KindleRules.SizeVerdict.LARGE_FOR_MAIL, KindleRules.size(25 * mb + 1))
        assertEquals(KindleRules.SizeVerdict.LARGE_FOR_MAIL, KindleRules.size(50 * mb))
        assertEquals(KindleRules.SizeVerdict.TOO_LARGE, KindleRules.size(50 * mb + 1))
    }

    @Test
    fun attachmentNameIsPlainAndKeepsEpubExtension() {
        assertEquals("El nino y la cancion de Leon.epub", KindleRules.attachmentName("El niño y la canción de León"))
        assertEquals("Que es esto.epub", KindleRules.attachmentName("¿Qué es esto?"))
        assertEquals("libro.epub", KindleRules.attachmentName("¿¡!?"))
        assertTrue(KindleRules.attachmentName("x".repeat(300)).length <= 85)
        assertEquals("A B.epub", KindleRules.attachmentName("A/B"))
    }

    @Test
    fun storeLinksUseTheChosenAmazonStore() {
        assertEquals("amazon.es", KindleRules.store("desconocida"))
        assertTrue(KindleRules.preferencesUrl("amazon.com.mx").startsWith("https://www.amazon.com.mx/"))
        assertTrue(KindleRules.approvedSenderHelpUrl("amazon.es").contains("GX9XLEVV8G4DB28H"))
    }

    @Test
    fun attachmentIsOfferedAsEpubFirstThenAsAnyFile() {
        assertEquals(listOf("application/epub+zip", "application/octet-stream", "*/*"), KindleRules.ATTACHMENT_TYPES)
    }
}
