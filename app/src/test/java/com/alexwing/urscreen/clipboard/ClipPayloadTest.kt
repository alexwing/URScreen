package com.alexwing.urscreen.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipPayloadTest {

    @Test
    fun `el hash es el SHA-256 en hexadecimal minuscula`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ClipHash.sha256Hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ClipHash.sha256Hex("abc".toByteArray()))
    }

    @Test
    fun `los tipos se leen por su nombre del protocolo`() {
        assertEquals(ClipKind.TEXT, ClipKind.fromWire("text"))
        assertEquals(ClipKind.IMAGE, ClipKind.fromWire("image"))
        assertEquals(ClipKind.FILES, ClipKind.fromWire("files"))
        assertNull(ClipKind.fromWire("TEXT"))
        assertNull(ClipKind.fromWire("skip"))
    }

    @Test
    fun `un elemento calcula su hash la primera vez`() {
        val item = ClipItem(ClipKind.TEXT, "abc".toByteArray())
        assertEquals(ClipHash.sha256Hex("abc".toByteArray()), item.hash)
    }
}
