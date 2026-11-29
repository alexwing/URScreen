package com.alexwing.urscreen.ui

/**
 * Convierte el desplazamiento de la rueda de un ratón físico en pasos enteros de rueda del PC. Compose da
 * `scrollDelta.y` en "líneas" con el convenio de pantalla (positivo = hacia abajo), y una rueda de alta resolución o
 * un panel táctil dan fracciones: se acumulan hasta formar un paso.
 */
class WheelScroll {
    private val accumulator = ScrollAccumulator(1f)

    /**
     * Pasos para [scrollDeltaY]: positivo = rueda hacia arriba, como [ViewerViewModel.scroll]. Girar la rueda hacia
     * delante llega con delta negativo y sube el contenido, como en un PC.
     */
    fun notches(scrollDeltaY: Float): Int = accumulator.add(-scrollDeltaY)
}
