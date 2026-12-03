package com.alexwing.urscreen.clipboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ClipZipTest {

    /** ZIP con entradas de nombre arbitrario, tal como podría venir de un emisor malicioso. */
    private fun rawZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun source(name: String, data: ByteArray) =
        ZipSource(name, data.size.toLong()) { ByteArrayInputStream(data) }

    /** Desempaqueta en memoria y devuelve el contenido de cada ruta escrita. */
    private fun unpackToMap(zip: ByteArray, maxBytes: Long = 1L shl 20, maxEntries: Int = 2000): Map<String, ByteArray> {
        val streams = LinkedHashMap<String, ByteArrayOutputStream>()
        val written = ClipZip.unpack(zip, maxBytes, maxEntries) { path -> ByteArrayOutputStream().also { streams[path] = it } }
        assertEquals(written, streams.keys.toList())
        return streams.mapValues { it.value.toByteArray() }
    }

    @Test
    fun `el round trip conserva carpetas, subcarpetas y contenido`() {
        val a = "hola".toByteArray()
        val b = ByteArray(5000) { it.toByte() }
        val zip = ClipZip.pack(listOf(source("carpeta/a.txt", a), source("carpeta/sub/b.bin", b)), 1L shl 20)

        val files = unpackToMap(zip)
        assertEquals(listOf("carpeta/a.txt", "carpeta/sub/b.bin"), files.keys.toList())
        assertArrayEquals(a, files.getValue("carpeta/a.txt"))
        assertArrayEquals(b, files.getValue("carpeta/sub/b.bin"))
    }

    @Test
    fun `un zip vacio se desempaqueta sin escribir nada`() {
        assertTrue(ClipZip.unpack(ClipZip.pack(emptyList(), 100), 100) { error("no debe escribir") }.isEmpty())
    }

    @Test
    fun `las entradas que intentan salir de la carpeta se reducen a rutas relativas`() {
        val zip = rawZip(
            "../x" to byteArrayOf(1),
            "..\\x" to byteArrayOf(2),
            "/abs" to byteArrayOf(3),
            "C:\\x" to byteArrayOf(4),
        )
        val written = ClipZip.unpack(zip, 1L shl 20) { ByteArrayOutputStream() }
        assertEquals(listOf("x", "x", "abs", "x"), written)
        for (path in written) {
            assertFalse(path, path.contains(".."))
            assertFalse(path, path.startsWith("/"))
            assertFalse(path, path.contains(":"))
        }
    }

    @Test
    fun `sanitize quita los segmentos peligrosos y las letras de unidad`() {
        assertEquals("a/b", ClipZip.sanitize("a/../b"))
        assertEquals("a/b", ClipZip.sanitize("a/./b"))
        assertEquals("x", ClipZip.sanitize("../x"))
        assertEquals("x", ClipZip.sanitize("..\\x"))
        assertEquals("abs", ClipZip.sanitize("/abs"))
        assertEquals("x", ClipZip.sanitize("C:\\x"))
        assertEquals("file.txt", ClipZip.sanitize("D:file.txt"))
        assertEquals("carpeta/sub/a.txt", ClipZip.sanitize("carpeta\\sub\\a.txt"))
    }

    @Test
    fun `sanitize devuelve null si no queda nada`() {
        assertNull(ClipZip.sanitize(""))
        assertNull(ClipZip.sanitize("../.."))
        assertNull(ClipZip.sanitize("/"))
        assertNull(ClipZip.sanitize("C:"))
        assertNull(ClipZip.sanitize("..."))
    }

    @Test
    fun `sanitize sustituye los caracteres no validos y recorta puntos y espacios finales`() {
        assertEquals("a_b_c_d", ClipZip.sanitize("a<b>c|d"))
        assertEquals("q_r_s", ClipZip.sanitize("q?r*s"))
        assertEquals("con_comillas_", ClipZip.sanitize("con\"comillas\""))
        assertEquals("tab_x", ClipZip.sanitize("tab\u0001x"))
        assertEquals("file", ClipZip.sanitize("file. "))
        assertEquals("dir/file", ClipZip.sanitize("dir./file"))
    }

    @Test
    fun `los nombres reservados de Windows llevan un guion bajo delante`() {
        assertEquals("_CON", ClipZip.sanitize("CON"))
        assertEquals("_nul.txt", ClipZip.sanitize("nul.txt"))
        assertEquals("_com1.log", ClipZip.sanitize("com1.log"))
        assertEquals("dir/_LPT9", ClipZip.sanitize("dir/LPT9"))
        assertEquals("CONTA.txt", ClipZip.sanitize("CONTA.txt"))
        assertEquals("_AUX", ClipZip.sanitize("AUX"))
    }

    @Test
    fun `cada segmento se limita a 120 caracteres y la ruta a 240`() {
        val long = "a".repeat(200)
        assertEquals(120, ClipZip.sanitize(long)!!.length)

        val deep = (1..20).joinToString("/") { "d".repeat(100) }
        val result = ClipZip.sanitize(deep)!!
        assertTrue(result.length <= 240)
        assertTrue(result.split('/').all { it.length <= 120 })
        assertFalse(result.endsWith("/"))
    }

    @Test
    fun `desempaquetar con un tope de bytes lanza ClipTooLargeException`() {
        val zip = ClipZip.pack(listOf(source("a.bin", ByteArray(1000))), 1L shl 20)
        assertThrows(ClipTooLargeException::class.java) { ClipZip.unpack(zip, 500) { ByteArrayOutputStream() } }
        // Con el tope justo, sí pasa.
        assertEquals(listOf("a.bin"), ClipZip.unpack(zip, 1000) { ByteArrayOutputStream() })
    }

    @Test
    fun `un fichero omitido por el escritor tambien cuenta para el tope de bytes`() {
        val zip = ClipZip.pack(listOf(source("a.bin", ByteArray(1000))), 1L shl 20)
        assertThrows(ClipTooLargeException::class.java) { ClipZip.unpack(zip, 500) { null } }
    }

    @Test
    fun `desempaquetar con mas entradas que el tope lanza ClipTooLargeException`() {
        val zip = rawZip("a" to byteArrayOf(1), "b" to byteArrayOf(2), "c" to byteArrayOf(3), "d" to byteArrayOf(4), "e" to byteArrayOf(5))
        assertThrows(ClipTooLargeException::class.java) { ClipZip.unpack(zip, 1L shl 20, maxEntries = 3) { ByteArrayOutputStream() } }
        assertEquals(5, ClipZip.unpack(zip, 1L shl 20, maxEntries = 5) { ByteArrayOutputStream() }.size)
    }

    @Test
    fun `empaquetar mas de maxBytes lanza ClipTooLargeException sin abrir los ficheros`() {
        var opened = false
        val sources = listOf(
            ZipSource("a", 600) { opened = true; ByteArrayInputStream(ByteArray(600)) },
            ZipSource("b", 600) { opened = true; ByteArrayInputStream(ByteArray(600)) },
        )
        assertThrows(ClipTooLargeException::class.java) { ClipZip.pack(sources, 1000) }
        assertFalse(opened)
    }

    @Test
    fun `empaquetar lanza ClipTooLargeException si lo leido de verdad supera maxBytes`() {
        // El tamaño declarado miente: cabe, pero el contenido real no.
        val lying = ZipSource("a", 10) { ByteArrayInputStream(ByteArray(2000)) }
        assertThrows(ClipTooLargeException::class.java) { ClipZip.pack(listOf(lying), 1000) }
    }
}
