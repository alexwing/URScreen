package com.alexwing.urscreen.clipboard

/**
 * Cabecera `<id> <kind> <n> <bytes> <hash>` (`out\<id>.head` del programa auxiliar, que llega como texto en `clip_head`).
 * Con `kind` = `skip`, `n` es 0 y [hash] lleva el motivo (`toolarge`, `empty` o `error`).
 */
data class ClipHead(val id: Long, val kind: String, val chunks: Int, val bytes: Long, val hash: String) {

    /** ¿El PC no manda el elemento? En [hash] va el motivo. */
    val isSkip: Boolean
        get() = kind == SKIP

    /** El tipo del elemento, o `null` si es desconocido (también para un skip). */
    fun clipKind(): ClipKind? = ClipKind.fromWire(kind)

    companion object {
        private const val SKIP = "skip"
        private val SPACES = Regex("\\s+")

        /** Lee una línea de cabecera. Tolera espacios sobrantes; devuelve `null` si faltan campos o id, n o bytes no son números no negativos. */
        fun parse(line: String): ClipHead? {
            val parts = line.trim().split(SPACES)
            if (parts.size < 5) return null
            val id = parts[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val chunks = parts[2].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val bytes = parts[3].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            return ClipHead(id, parts[1], chunks, bytes, parts[4])
        }
    }
}
