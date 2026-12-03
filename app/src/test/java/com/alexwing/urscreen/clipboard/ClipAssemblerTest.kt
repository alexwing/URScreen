package com.alexwing.urscreen.clipboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipAssemblerTest {

    private val text = "hola mundo, esto es un texto de prueba".toByteArray()
    private val emptyHash = ClipHash.sha256Hex(ByteArray(0))

    /** Trozos de [payload] de [size] bytes (el último puede ser más corto). */
    private fun pieces(payload: ByteArray, size: Int): List<ByteArray> =
        payload.toList().chunked(size).map { it.toByteArray() }

    private fun head(id: Long, payload: ByteArray, size: Int, kind: String = "text") = ClipHead(
        id, kind, pieces(payload, size).size, payload.size.toLong(), ClipHash.sha256Hex(payload),
    )

    private fun item(ev: ClipEvent?): ClipEvent.Item = ev as ClipEvent.Item

    @Test
    fun `un elemento que llega en orden se entrega al recibir el ultimo trozo`() {
        val assembler = ClipAssembler(1L shl 20)
        val parts = pieces(text, 10)
        assertNull(assembler.onHead(head(1, text, 10)))
        for (i in 0 until parts.size - 1) assertNull(assembler.onChunk(1, i, parts[i]))

        val ev = item(assembler.onChunk(1, parts.size - 1, parts.last()))
        assertEquals(1L, ev.id)
        assertEquals(ClipKind.TEXT, ev.item.kind)
        assertArrayEquals(text, ev.item.bytes)
        assertEquals(ClipHash.sha256Hex(text), ev.item.hash)
    }

    @Test
    fun `los trozos desordenados se ensamblan en orden de indice`() {
        val assembler = ClipAssembler(1L shl 20)
        val parts = pieces(text, 7)
        assembler.onHead(head(2, text, 7))
        for (i in parts.size - 1 downTo 1) assertNull(assembler.onChunk(2, i, parts[i]))

        val ev = item(assembler.onChunk(2, 0, parts[0]))
        assertArrayEquals(text, ev.item.bytes)
    }

    @Test
    fun `un trozo repetido se ignora y no cuenta para completar el elemento`() {
        val assembler = ClipAssembler(1L shl 20)
        val parts = pieces(text, 10)
        assembler.onHead(head(1, text, 10))
        assertNull(assembler.onChunk(1, 0, parts[0]))
        assertNull(assembler.onChunk(1, 0, parts[0]))
        for (i in 1 until parts.size - 1) assertNull(assembler.onChunk(1, i, parts[i]))

        val ev = item(assembler.onChunk(1, parts.size - 1, parts.last()))
        assertArrayEquals(text, ev.item.bytes)
    }

    @Test
    fun `trozos fuera de rango o de otro id se ignoran`() {
        val assembler = ClipAssembler(1L shl 20)
        val parts = pieces(text, 10)
        assembler.onHead(head(1, text, 10))
        assertNull(assembler.onChunk(1, -1, parts[0]))
        assertNull(assembler.onChunk(1, parts.size, parts[0]))
        assertNull(assembler.onChunk(9, 0, parts[0]))
        assertNull(ClipAssembler(1L shl 20).onChunk(1, 0, parts[0]))
    }

    @Test
    fun `un hash que no coincide da Corrupt`() {
        val assembler = ClipAssembler(1L shl 20)
        assertNull(assembler.onHead(ClipHead(3, "text", 1, text.size.toLong(), "0".repeat(64))))
        val ev = assembler.onChunk(3, 0, text) as ClipEvent.Corrupt
        assertEquals(3L, ev.id)
        assertTrue(ev.why.contains("SHA-256"))
    }

    @Test
    fun `un tamano que no coincide da Corrupt aunque el hash sea el correcto`() {
        val assembler = ClipAssembler(1L shl 20)
        assertNull(assembler.onHead(ClipHead(3, "text", 1, text.size + 1L, ClipHash.sha256Hex(text))))
        val ev = assembler.onChunk(3, 0, text)
        assertTrue(ev is ClipEvent.Corrupt)
    }

    @Test
    fun `una cabecera nueva descarta lo que hubiera a medias aunque el id sea menor`() {
        val assembler = ClipAssembler(1L shl 20)
        val parts = pieces(text, 10)
        val second = "segundo".toByteArray() // 7 bytes en dos trozos de 4 y 3
        assembler.onHead(head(5, text, 10))
        assertNull(assembler.onChunk(5, 0, parts[0]))

        assertNull(assembler.onHead(head(3, second, 4)))
        assertNull(assembler.onChunk(5, 1, parts[1])) // trozo del elemento descartado
        assertNull(assembler.onChunk(3, 0, second.copyOfRange(0, 4)))
        val ev = item(assembler.onChunk(3, 1, second.copyOfRange(4, 7)))
        assertEquals(3L, ev.id)
        assertArrayEquals(second, ev.item.bytes)
    }

    @Test
    fun `un skip se emite al momento con su motivo y su tamano`() {
        val ev = ClipAssembler(1L shl 20).onHead(ClipHead(4, "skip", 0, 123456, "toolarge")) as ClipEvent.Skipped
        assertEquals(4L, ev.id)
        assertEquals("toolarge", ev.reason)
        assertEquals(123456L, ev.bytes)
    }

    @Test
    fun `un elemento vacio se emite como skip empty`() {
        val ev = ClipAssembler(1L shl 20).onHead(ClipHead(6, "text", 0, 0, emptyHash)) as ClipEvent.Skipped
        assertEquals(6L, ev.id)
        assertEquals("empty", ev.reason)
        assertEquals(0L, ev.bytes)
    }

    @Test
    fun `un elemento mayor que el tope da Corrupt en la cabecera`() {
        val assembler = ClipAssembler(10)
        val ev = assembler.onHead(ClipHead(1, "files", 1, 11, emptyHash)) as ClipEvent.Corrupt
        assertEquals(1L, ev.id)
        assertNull(assembler.onChunk(1, 0, ByteArray(11)))
    }

    @Test
    fun `un texto de mas de 1 MiB da Corrupt aunque el tope general sea mayor`() {
        val tooBig = ClipLimits.TEXT_MAX_BYTES + 1L
        val ev = ClipAssembler(50L shl 20).onHead(ClipHead(1, "text", 1, tooBig, emptyHash))
        assertTrue(ev is ClipEvent.Corrupt)
        // Una imagen del mismo tamano sí se acepta como cabecera.
        assertNull(ClipAssembler(50L shl 20).onHead(ClipHead(1, "image", 1, tooBig, emptyHash)))
    }

    @Test
    fun `un texto de exactamente 1 MiB se acepta`() {
        val full = ByteArray(ClipLimits.TEXT_MAX_BYTES) { 'x'.code.toByte() }
        val assembler = ClipAssembler(50L shl 20)
        assertNull(assembler.onHead(head(1, full, full.size)))
        assertTrue(assembler.onChunk(1, 0, full) is ClipEvent.Item)
    }

    @Test
    fun `un tipo desconocido da Corrupt y un elemento sin trozos con bytes tambien`() {
        assertTrue(ClipAssembler(1L shl 20).onHead(ClipHead(1, "video", 1, 5, emptyHash)) is ClipEvent.Corrupt)
        assertTrue(ClipAssembler(1L shl 20).onHead(ClipHead(1, "text", 0, 5, emptyHash)) is ClipEvent.Corrupt)
    }
}
