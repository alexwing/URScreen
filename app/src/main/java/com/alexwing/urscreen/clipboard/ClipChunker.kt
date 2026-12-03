package com.alexwing.urscreen.clipboard

import java.util.Base64

/** Corta un payload en trozos de base64, como viajan en `put` (la app) y en `clip_chunk` (el PC). */
object ClipChunker {

    /** Mayor tamaño de trozo admitido, en bytes: múltiplo de 3 y dentro de Int. */
    private const val MAX_CHUNK_BYTES = (Int.MAX_VALUE / 3) * 3

    /**
     * Bytes de cada trozo: `chunkKb` KiB redondeados a múltiplo de 3 (para que cada trozo sea un base64 válido por sí
     * solo), con un mínimo de 3 bytes.
     */
    private fun chunkBytes(chunkKb: Int): Int {
        val bytes = chunkKb.toLong() * 1024 / 3 * 3
        return bytes.coerceIn(3L, MAX_CHUNK_BYTES.toLong()).toInt()
    }

    /** Trozos de [payload] en base64 sin saltos de línea. Un payload vacío da una lista vacía. */
    fun split(payload: ByteArray, chunkKb: Int = ClipLimits.DEFAULT_CHUNK_KB): List<String> {
        val size = chunkBytes(chunkKb)
        val encoder = Base64.getEncoder()
        val out = ArrayList<String>(count(payload.size, chunkKb))
        var pos = 0
        while (pos < payload.size) {
            val end = if (payload.size - pos > size) pos + size else payload.size
            out.add(encoder.encodeToString(payload.copyOfRange(pos, end)))
            pos = end
        }
        return out
    }

    /** Número de trozos que sale de un payload de [size] bytes con trozos de `chunkKb` KiB. */
    fun count(size: Int, chunkKb: Int): Int {
        if (size <= 0) return 0
        val chunk = chunkBytes(chunkKb)
        return ((size.toLong() + chunk - 1) / chunk).toInt()
    }
}
