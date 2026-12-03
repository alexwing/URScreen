package com.alexwing.urscreen.clipboard

/**
 * Recuerda los hashes de lo que la app ha puesto en el portapapeles del PC, para no devolverlo como si fuera una copia
 * nueva. Guarda los últimos [capacity] hashes distintos: al pasar del tope expulsa el más antiguo.
 */
class EchoGuard(private val capacity: Int = 8) {

    init {
        require(capacity > 0) { "capacity debe ser positivo" }
    }

    private val hashes = ArrayDeque<String>()

    /** Recuerda [hash]. Si ya estaba, pasa a ser el más reciente en vez de ocupar otro hueco. */
    @Synchronized
    fun remember(hash: String) {
        hashes.remove(hash)
        hashes.addLast(hash)
        while (hashes.size > capacity) hashes.removeFirst()
    }

    /** ¿Está [hash] entre los recordados? */
    @Synchronized
    fun isEcho(hash: String): Boolean = hash in hashes
}
