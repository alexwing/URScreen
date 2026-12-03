package com.alexwing.urscreen.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceClipboardNamesTest {

    @Test
    fun `nombres repetidos reciben sufijo antes de la extension`() {
        assertEquals(
            listOf("a.txt", "a (2).txt", "a (3).txt"),
            DeviceClipboard.uniqueNames(listOf("a.txt", "a.txt", "a.txt")),
        )
    }

    @Test
    fun `sin extension el sufijo va al final`() {
        assertEquals(listOf("notas", "notas (2)"), DeviceClipboard.uniqueNames(listOf("notas", "notas")))
    }

    @Test
    fun `la comparacion no distingue mayusculas`() {
        assertEquals(listOf("Foto.JPG", "foto (2).jpg"), DeviceClipboard.uniqueNames(listOf("Foto.JPG", "foto.jpg")))
    }

    @Test
    fun `se queda con el ultimo segmento de la ruta`() {
        assertEquals(
            listOf("a.txt", "a (2).txt"),
            DeviceClipboard.uniqueNames(listOf("docs/x/a.txt", "C:\\otra\\a.txt")),
        )
    }

    @Test
    fun `un sufijo generado no choca con un nombre que viene despues`() {
        assertEquals(
            listOf("a.txt", "a (2).txt", "a (3).txt"),
            DeviceClipboard.uniqueNames(listOf("a.txt", "a (2).txt", "a.txt")),
        )
    }

    @Test
    fun `los nombres se sanean como en el ZIP`() {
        assertEquals(listOf("a_b.txt", "archivo"), DeviceClipboard.uniqueNames(listOf("a?b.txt", "..")))
    }

    @Test
    fun `withSuffix con y sin extension`() {
        assertEquals("informe (2).pdf", DeviceClipboard.withSuffix("informe.pdf", 2))
        assertEquals("notas (3)", DeviceClipboard.withSuffix("notas", 3))
    }

    @Test
    fun `formatSize elige KB o MB`() {
        // No se fija el separador decimal: depende del locale del sistema.
        assertTrue(DeviceClipboard.formatSize(100).endsWith(" KB"))
        assertTrue(DeviceClipboard.formatSize(2L * 1024 * 1024).endsWith(" MB"))
    }
}
