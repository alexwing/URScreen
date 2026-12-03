package com.alexwing.urscreen.clipboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ClipChunkerTest {

    private fun payload(size: Int) = ByteArray(size) { (it * 31 + 7).toByte() }

    private fun decodeAll(parts: List<String>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (p in parts) out.write(Base64.getDecoder().decode(p))
        return out.toByteArray()
    }

    @Test
    fun `el round trip por base64 devuelve el mismo payload`() {
        for (size in listOf(0, 1, 2, 3, 49152, 49153, 150000)) {
            val data = payload(size)
            assertArrayEquals("tamaño $size", data, decodeAll(ClipChunker.split(data)))
        }
    }

    @Test
    fun `todos los trozos menos el ultimo miden un multiplo de 3 bytes`() {
        val data = payload(150000)
        val parts = ClipChunker.split(data, chunkKb = 1) // 1024 bytes pedidos: se fuerzan a 1023
        assertEquals(147, parts.size)
        for (p in parts.dropLast(1)) assertEquals(0, Base64.getDecoder().decode(p).size % 3)
        for (p in parts.dropLast(1)) assertEquals(1023, Base64.getDecoder().decode(p).size)
        assertArrayEquals(data, decodeAll(parts))
    }

    @Test
    fun `el tamano por defecto de 48 KiB da un trozo de 49152 bytes`() {
        val parts = ClipChunker.split(payload(49153))
        assertEquals(2, parts.size)
        assertEquals(49152, Base64.getDecoder().decode(parts[0]).size)
        assertEquals(1, Base64.getDecoder().decode(parts[1]).size)
    }

    @Test
    fun `los trozos no llevan saltos de linea`() {
        for (p in ClipChunker.split(payload(150000))) assertTrue(p.none { it == '\n' || it == '\r' })
    }

    @Test
    fun `un payload vacio da una lista vacia`() {
        assertTrue(ClipChunker.split(ByteArray(0)).isEmpty())
        assertEquals(0, ClipChunker.count(0, 48))
    }

    @Test
    fun `count cuenta los trozos que da split`() {
        assertEquals(1, ClipChunker.count(49152, 48))
        assertEquals(2, ClipChunker.count(49153, 48))
        assertEquals(4, ClipChunker.count(150000, 48))
        for (size in listOf(1, 3, 1000, 49153, 150000)) {
            assertEquals(ClipChunker.split(payload(size)).size, ClipChunker.count(size, 48))
        }
    }

    @Test
    fun `un tamano de trozo menor que 3 bytes se fuerza a 3`() {
        val parts = ClipChunker.split(payload(10), chunkKb = 0)
        assertEquals(4, parts.size)
        assertArrayEquals(payload(10), decodeAll(parts))
    }
}
