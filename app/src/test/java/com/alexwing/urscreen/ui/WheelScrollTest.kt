package com.alexwing.urscreen.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WheelScrollTest {
    private val wheel = WheelScroll()

    @Test
    fun `girar la rueda hacia delante (delta negativo) da pasos positivos, hacia arriba`() {
        assertEquals(1, wheel.notches(-1f))
        assertEquals(3, wheel.notches(-3f))
    }

    @Test
    fun `girar hacia atras (delta positivo) da pasos negativos, hacia abajo`() {
        assertEquals(-1, wheel.notches(1f))
        assertEquals(-2, wheel.notches(2f))
    }

    @Test
    fun `las fracciones se acumulan hasta formar un paso`() {
        assertEquals(0, wheel.notches(-0.4f))
        assertEquals(0, wheel.notches(-0.4f))
        assertEquals(1, wheel.notches(-0.4f)) // 1.2 -> 1, resto 0.2
        assertEquals(0, wheel.notches(-0.7f)) // 0.9
        assertEquals(1, wheel.notches(-0.2f)) // 1.1 -> 1
    }

    @Test
    fun `el sentido coincide con el del scroll tactil`() {
        // Dedos hacia arriba (pan.y negativo) dan pasos negativos en el scroll tactil; la rueda hacia atras (delta
        // positivo, el contenido sube igual) también.
        assertEquals(-1, ScrollAccumulator(24f).add(-24f))
        assertEquals(-1, wheel.notches(1f))
    }

    @Test
    fun `valores no finitos se ignoran`() {
        assertEquals(0, wheel.notches(Float.NaN))
        assertEquals(1, wheel.notches(-1f))
    }
}
