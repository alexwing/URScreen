package com.alexwing.urscreen.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioChunksTest {

    /** Registro [seq u32 LE][bytes u16 LE][pcm]; `bytesDeclarados` permite fabricar registros inválidos. */
    private fun registro(seq: Long, pcm: ByteArray, bytesDeclarados: Int = pcm.size): ByteArray {
        val out = ByteArray(6 + pcm.size)
        for (i in 0 until 4) out[i] = (seq ushr (8 * i)).toByte()
        out[4] = bytesDeclarados.toByte()
        out[5] = (bytesDeclarados ushr 8).toByte()
        pcm.copyInto(out, 6)
        return out
    }

    private fun unir(vararg partes: ByteArray): ByteArray =
        partes.fold(ByteArray(0)) { acc, p -> acc + p }

    @Test
    fun `parsea varios registros en orden`() {
        val a = byteArrayOf(1, 2, 3, 4)
        val b = byteArrayOf(9, 8)
        val chunks = AudioChunks.parse(unir(registro(0, a), registro(1, b)))

        assertEquals(2, chunks.size)
        assertEquals(0L, chunks[0].seq)
        assertArrayEquals(a, chunks[0].pcm)
        assertEquals(1L, chunks[1].seq)
        assertArrayEquals(b, chunks[1].pcm)
    }

    @Test
    fun `datos vacios no dan registros`() {
        assertTrue(AudioChunks.parse(ByteArray(0)).isEmpty())
    }

    @Test
    fun `un registro truncado al final se ignora y no afecta a los completos`() {
        val completo = byteArrayOf(1, 2)
        // Declara 100 bytes pero solo trae 10.
        val truncado = registro(7, ByteArray(10), bytesDeclarados = 100)
        val chunks = AudioChunks.parse(unir(registro(0, completo), truncado))

        assertEquals(1, chunks.size)
        assertEquals(0L, chunks[0].seq)
    }

    @Test
    fun `una cabecera incompleta al final se ignora`() {
        val chunks = AudioChunks.parse(unir(registro(0, byteArrayOf(5, 6)), byteArrayOf(1, 2, 3)))

        assertEquals(1, chunks.size)
    }

    @Test
    fun `longitud impar corta el parseo y se ignora el resto`() {
        val chunks = AudioChunks.parse(
            unir(registro(0, byteArrayOf(1, 2)), registro(1, ByteArray(3)), registro(2, byteArrayOf(4, 4)))
        )

        assertEquals(1, chunks.size)
        assertEquals(0L, chunks[0].seq)
    }

    @Test
    fun `longitud cero corta el parseo`() {
        val chunks = AudioChunks.parse(unir(registro(0, ByteArray(0)), registro(1, byteArrayOf(1, 2))))

        assertTrue(chunks.isEmpty())
    }

    @Test
    fun `seq alto por encima de 2 a 31 se lee como positivo`() {
        val chunks = AudioChunks.parse(
            unir(registro(0x80000000L, byteArrayOf(1, 2)), registro(0xFFFFFFFFL, byteArrayOf(3, 4)))
        )

        assertEquals(2, chunks.size)
        assertEquals(2147483648L, chunks[0].seq)
        assertEquals(4294967295L, chunks[1].seq)
    }
}
