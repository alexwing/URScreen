package com.alexwing.urscreen.clipboard

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Un fichero que se va a empaquetar: [name] es su ruta relativa con `/`, [size] su tamaño sin comprimir y [open] abre su contenido. */
class ZipSource(val name: String, val size: Long, val open: () -> InputStream)

/** Se supera un tope de tamaño o de entradas (al empaquetar o al desempaquetar). */
class ClipTooLargeException(message: String) : Exception(message)

/** Empaqueta y desempaqueta los ficheros del elemento `files` (ZIP con rutas relativas). */
object ClipZip {
    private const val MAX_SEGMENT = 120
    private const val MAX_PATH = 240
    private const val BUFFER_SIZE = 64 * 1024

    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL") +
        (1..9).flatMap { listOf("COM$it", "LPT$it") }
    private val INVALID_CHARS = Regex("[<>:\"|?*\\x00-\\x1F\\x7F]")
    private val DRIVE = Regex("^[A-Za-z]:")

    /**
     * Empaqueta [sources] en un ZIP (DEFLATED, nivel 1). Las entradas con un nombre que [sanitize] descarta se omiten.
     * Lanza [ClipTooLargeException] si la suma de los tamaños declarados supera [maxBytes] (sin abrir nada) o si lo que se
     * lee de verdad lo supera.
     */
    fun pack(sources: List<ZipSource>, maxBytes: Long): ByteArray {
        var declared = 0L
        for (source in sources) {
            declared += source.size
            if (declared > maxBytes) throw ClipTooLargeException("los ficheros suman más de $maxBytes bytes")
        }
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.setLevel(1)
            var total = 0L
            for (source in sources) {
                val name = sanitize(source.name) ?: continue
                zip.putNextEntry(ZipEntry(name))
                source.open().use { input -> total = copyCounting(input, zip, total, maxBytes) }
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    /**
     * Desempaqueta [zip] y escribe cada fichero donde indique [writer] (que recibe la ruta relativa ya saneada; si devuelve
     * `null`, el fichero se omite). Lanza [ClipTooLargeException] si pasan de [maxEntries] entradas o si lo descomprimido
     * pasa de [maxBytes]; las entradas omitidas también cuentan. Devuelve las rutas relativas escritas.
     */
    fun unpack(
        zip: ByteArray,
        maxBytes: Long,
        maxEntries: Int = 2000,
        writer: (relativePath: String) -> OutputStream?,
    ): List<String> {
        val written = ArrayList<String>()
        var entries = 0
        var total = 0L
        ZipInputStream(ByteArrayInputStream(zip)).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                entries++
                if (entries > maxEntries) throw ClipTooLargeException("más de $maxEntries entradas")
                if (entry.isDirectory) continue
                val relative = sanitize(entry.name)
                val out = relative?.let { writer(it) }
                if (relative == null || out == null) {
                    total = copyCounting(zin, DiscardStream, total, maxBytes)
                    continue
                }
                out.use { total = copyCounting(zin, it, total, maxBytes) }
                written.add(relative)
            }
        }
        return written
    }

    /**
     * Convierte un nombre de entrada en una ruta relativa segura, o `null` si no queda nada. Cambia `\` por `/`, quita
     * letras de unidad y las `/` iniciales, omite los segmentos vacíos, `.` y `..`, sustituye por `_` los caracteres no
     * válidos en Windows o Android, recorta puntos y espacios finales, y antepone `_` a los nombres reservados de
     * Windows. Cada segmento queda en 120 caracteres como mucho y la ruta en 240.
     */
    fun sanitize(name: String): String? {
        val path = name.replace('\\', '/').trimStart('/').replaceFirst(DRIVE, "")
        val segments = ArrayList<String>()
        for (raw in path.split('/')) {
            if (raw.isEmpty() || raw == "." || raw == "..") continue
            var segment = raw.replace(INVALID_CHARS, "_").trimEnd('.', ' ')
            if (segment.isEmpty()) continue
            if (segment.substringBefore('.').uppercase() in RESERVED) segment = "_$segment"
            segment = segment.take(MAX_SEGMENT).trimEnd('.', ' ')
            if (segment.isNotEmpty()) segments.add(segment)
        }
        val joined = segments.joinToString("/")
        if (joined.isEmpty()) return null
        if (joined.length <= MAX_PATH) return joined
        return joined.take(MAX_PATH).trimEnd('.', ' ', '/').ifEmpty { null }
    }

    /** Copia [input] a [output] y devuelve el total acumulado (partiendo de [before]); lanza si pasa de [limit]. */
    /** Tira lo que se le escribe (`OutputStream.nullOutputStream()` no existe antes de Android 13). */
    private object DiscardStream : OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    private fun copyCounting(input: InputStream, output: OutputStream, before: Long, limit: Long): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var total = before
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) throw ClipTooLargeException("más de $limit bytes")
            output.write(buffer, 0, n)
        }
        return total
    }
}
