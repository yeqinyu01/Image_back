package com.example.image_back.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AlbumIdentityTest {
    @Test
    fun `case and unicode compatibility forms share one identity`() {
        val names = listOf("Pictures", "pictures", "PICTURES", "PiCtUrEs")
        val keys = names.map(::albumIdentityKey).toSet()
        assertEquals(1, keys.size)
        assertEquals("pictures", keys.single())
    }

    @Test
    fun `nfc and nfd and common case fold equivalents agree like backend`() {
        assertEquals(albumIdentityKey("Caf\u00e9"), albumIdentityKey("Cafe\u0301"))
        assertEquals(albumIdentityKey("Stra\u00dfe"), albumIdentityKey("STRASSE"))
        assertEquals(albumIdentityKey("\u039f\u03a3"), albumIdentityKey("\u03bf\u03c2"))
        assertNotEquals(albumIdentityKey("Camera"), albumIdentityKey("Screenshots"))
    }
}
