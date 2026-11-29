package com.alexwing.urscreen.ui

/**
 * Botones del ratón que este cliente ha dejado pulsados en el PC, igual que las teclas retenidas del visor: se
 * sueltan al salir o pasar a segundo plano ([releaseAll]) y, si la conexión se cae con alguno pulsado
 * ([connectionLost]), al volver a conectar ([takeStale]). Pura; solo se toca desde el hilo principal.
 */
class HeldButtons {
    private val held = LinkedHashSet<String>()
    private val stale = LinkedHashSet<String>()

    /** Se pulsa [button]. `true` si hay que enviar `MouseDown` (no estaba ya pulsado). */
    fun down(button: String): Boolean = held.add(button)

    /** Se suelta [button]. `true` si hay que enviar `MouseUp` (estaba pulsado por nosotros). */
    fun up(button: String): Boolean = held.remove(button)

    /** Vacía los pulsados y devuelve sus nombres, para soltarlos. */
    fun releaseAll(): List<String> = held.toList().also { held.clear() }

    /** La conexión se perdió: el servidor no suelta los botones solo, así que quedan pendientes de soltar al reconectar. */
    fun connectionLost() {
        stale += held
        held.clear()
    }

    /** Añade botones que no se pudieron soltar (el envío al salir falló) a los pendientes. */
    fun addStale(buttons: Collection<String>) {
        stale += buttons
    }

    /** Los pendientes de soltar tras reconectar. Se quitan con [clearStale] una vez enviados: si el envío falla, siguen ahí. */
    val staleButtons: List<String> get() = stale.toList()

    fun clearStale() = stale.clear()

    /** ¿Hay alguno que pueda estar pulsado en el PC? */
    val anyStuck: Boolean get() = held.isNotEmpty() || stale.isNotEmpty()
}
