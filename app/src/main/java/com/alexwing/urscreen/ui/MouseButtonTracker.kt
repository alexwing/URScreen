package com.alexwing.urscreen.ui

/** Un botón del ratón que ha cambiado de estado; [button] es el nombre que entiende el servidor ("Left", "Right", "Middle"). */
data class MouseButtonChange(val button: String, val pressed: Boolean)

/**
 * Compara el estado de los botones del ratón entre eventos y dice cuáles se han pulsado o soltado. Se mira el estado
 * completo en cada evento, no el botón "que cambió", porque este último no es fiable con varios botones a la vez.
 * Los botones atrás y adelante no se miran: se ignoran.
 */
class MouseButtonTracker {
    private var left = false
    private var right = false
    private var middle = false

    /** Estado actual de los botones; devuelve los cambios respecto al anterior, primero las pulsaciones. */
    fun update(left: Boolean, right: Boolean, middle: Boolean): List<MouseButtonChange> {
        val changes = buildList {
            if (left != this@MouseButtonTracker.left) add(MouseButtonChange("Left", left))
            if (right != this@MouseButtonTracker.right) add(MouseButtonChange("Right", right))
            if (middle != this@MouseButtonTracker.middle) add(MouseButtonChange("Middle", middle))
        }.sortedByDescending { it.pressed }
        this.left = left
        this.right = right
        this.middle = middle
        return changes
    }
}
