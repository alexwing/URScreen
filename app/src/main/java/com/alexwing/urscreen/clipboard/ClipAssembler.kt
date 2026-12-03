package com.alexwing.urscreen.clipboard

import java.io.ByteArrayOutputStream

/** Resultado de [ClipAssembler]: un elemento completo, un elemento que el PC no manda o uno que llegó mal. */
sealed interface ClipEvent {
    class Item(val id: Long, val item: ClipItem) : ClipEvent

    class Skipped(val id: Long, val reason: String, val bytes: Long) : ClipEvent

    class Corrupt(val id: Long, val why: String) : ClipEvent
}

/**
 * Monta el elemento que llega del PC, trozo a trozo. Solo hay un elemento a medias: una cabecera nueva descarta
 * el anterior, aunque su id sea menor (cada sesión del programa auxiliar empieza su cuenta de nuevo).
 *
 * [maxBytes] es el tope de tamaño que se acepta; los textos se limitan además a [ClipLimits.TEXT_MAX_BYTES].
 */
class ClipAssembler(private val maxBytes: Long) {

    private var head: ClipHead? = null
    private val parts = HashMap<Int, ByteArray>()

    /** Atiende una cabecera. Devuelve un evento si el elemento ya queda resuelto (skip, vacío o inválido); `null` si quedan trozos por llegar. */
    fun onHead(head: ClipHead): ClipEvent? {
        reset()
        if (head.isSkip) return ClipEvent.Skipped(head.id, head.hash, head.bytes)
        val kind = head.clipKind() ?: return ClipEvent.Corrupt(head.id, "tipo desconocido: ${head.kind}")
        if (head.bytes == 0L && head.chunks == 0) return ClipEvent.Skipped(head.id, "empty", 0L)
        val limit = if (kind == ClipKind.TEXT) minOf(maxBytes, ClipLimits.TEXT_MAX_BYTES.toLong()) else maxBytes
        if (head.bytes > limit) return ClipEvent.Corrupt(head.id, "demasiado grande: ${head.bytes} bytes")
        if (head.chunks == 0 && head.bytes > 0) return ClipEvent.Corrupt(head.id, "sin trozos para ${head.bytes} bytes")
        this.head = head
        return null
    }

    /**
     * Atiende un trozo. Se ignoran (devuelven `null`) los de otro id, los de índice fuera de rango y los repetidos.
     * Cuando llegan todos, devuelve el [ClipEvent.Item] si el tamaño y el SHA-256 cuadran, o [ClipEvent.Corrupt].
     */
    fun onChunk(id: Long, index: Int, data: ByteArray): ClipEvent? {
        val current = head ?: return null
        if (id != current.id || index < 0 || index >= current.chunks || parts.containsKey(index)) return null
        parts[index] = data.copyOf()
        if (parts.size < current.chunks) return null
        return finish(current)
    }

    private fun finish(current: ClipHead): ClipEvent {
        val out = ByteArrayOutputStream()
        for (i in 0 until current.chunks) out.write(parts.getValue(i))
        reset()
        val kind = current.clipKind() ?: return ClipEvent.Corrupt(current.id, "tipo desconocido: ${current.kind}")
        val bytes = out.toByteArray()
        if (bytes.size.toLong() != current.bytes) {
            return ClipEvent.Corrupt(current.id, "tamaño ${bytes.size} distinto de ${current.bytes}")
        }
        if (!ClipHash.sha256Hex(bytes).equals(current.hash, ignoreCase = true)) {
            return ClipEvent.Corrupt(current.id, "el SHA-256 no coincide")
        }
        return ClipEvent.Item(current.id, ClipItem(kind, bytes))
    }

    private fun reset() {
        head = null
        parts.clear()
    }
}
