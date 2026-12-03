package com.alexwing.urscreen.clipboard

import java.security.MessageDigest

/** Tipo de un elemento del portapapeles, con el nombre que usa el protocolo (`kind` de `put` y de `<id>.head`). */
enum class ClipKind(val wire: String) {
    TEXT("text"),
    IMAGE("image"),
    FILES("files");

    companion object {
        /** El tipo que corresponde a ese nombre del protocolo, o `null` si no se conoce. */
        fun fromWire(wire: String): ClipKind? = entries.firstOrNull { it.wire == wire }
    }
}

object ClipHash {
    private val HEX = "0123456789abcdef".toCharArray()

    /** SHA-256 de [bytes] en hexadecimal minúscula (64 caracteres). */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(out)
    }
}

/** Un elemento completo del portapapeles: su tipo y su payload. El hash se calcula la primera vez que hace falta. */
class ClipItem(val kind: ClipKind, val bytes: ByteArray) {
    /** SHA-256 en hexadecimal minúscula de [bytes]. */
    val hash: String by lazy { ClipHash.sha256Hex(bytes) }
}

object ClipLimits {
    /** Tope de un elemento de texto, en bytes (1 MiB). */
    const val TEXT_MAX_BYTES = 1 shl 20

    /** Tope por defecto de imágenes y ficheros, en MiB. */
    const val DEFAULT_MAX_MB = 50

    /** Tamaño por defecto de cada trozo, en KiB. */
    const val DEFAULT_CHUNK_KB = 48
}
