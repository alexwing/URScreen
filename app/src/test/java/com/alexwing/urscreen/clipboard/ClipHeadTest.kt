package com.alexwing.urscreen.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipHeadTest {

    private val hash = "a".repeat(64)

    @Test
    fun `una cabecera valida se lee campo a campo`() {
        val head = ClipHead.parse("7 image 3 150000 $hash")!!
        assertEquals(7L, head.id)
        assertEquals("image", head.kind)
        assertEquals(3, head.chunks)
        assertEquals(150000L, head.bytes)
        assertEquals(hash, head.hash)
        assertEquals(ClipKind.IMAGE, head.clipKind())
        assertFalse(head.isSkip)
    }

    @Test
    fun `tolera espacios sobrantes alrededor y entre campos`() {
        val head = ClipHead.parse("  12   text\t1  5 $hash \n")!!
        assertEquals(12L, head.id)
        assertEquals(1, head.chunks)
        assertEquals(5L, head.bytes)
        assertEquals(hash, head.hash)
    }

    @Test
    fun `una cabecera con menos de cinco campos es invalida`() {
        assertNull(ClipHead.parse(""))
        assertNull(ClipHead.parse("7 text 1 5"))
        assertEquals(hash, ClipHead.parse("7 text 1 5 $hash extra")!!.hash) // los campos sobrantes se ignoran
    }

    @Test
    fun `id, n o bytes no numericos o negativos hacen invalida la cabecera`() {
        assertNull(ClipHead.parse("x text 1 5 $hash"))
        assertNull(ClipHead.parse("-1 text 1 5 $hash"))
        assertNull(ClipHead.parse("7 text x 5 $hash"))
        assertNull(ClipHead.parse("7 text -1 5 $hash"))
        assertNull(ClipHead.parse("7 text 1 x $hash"))
        assertNull(ClipHead.parse("7 text 1 -5 $hash"))
    }

    @Test
    fun `un tipo desconocido se lee pero no tiene ClipKind`() {
        val head = ClipHead.parse("1 video 1 5 $hash")!!
        assertNull(head.clipKind())
        assertFalse(head.isSkip)
    }

    @Test
    fun `un skip lleva el motivo en el hash y no tiene tipo`() {
        val head = ClipHead.parse("4 skip 0 123456 toolarge")!!
        assertTrue(head.isSkip)
        assertEquals("toolarge", head.hash)
        assertEquals(0, head.chunks)
        assertEquals(123456L, head.bytes)
        assertNull(head.clipKind())
    }
}
