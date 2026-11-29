package com.alexwing.urscreen.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldButtonsTest {
    private val buttons = HeldButtons()

    @Test
    fun `pulsar y soltar envian una sola vez`() {
        assertTrue(buttons.down("Left"))
        assertFalse(buttons.down("Left")) // ya pulsado
        assertTrue(buttons.up("Left"))
        assertFalse(buttons.up("Left"))   // ya soltado: no hay MouseUp suelto
    }

    @Test
    fun `releaseAll devuelve los pulsados y los vacia`() {
        buttons.down("Left")
        buttons.down("Middle")
        assertEquals(listOf("Left", "Middle"), buttons.releaseAll())
        assertTrue(buttons.releaseAll().isEmpty())
        assertFalse(buttons.up("Left")) // tras soltarlos a la fuerza, el MouseUp posterior sobra
    }

    @Test
    fun `si se pierde la conexion con un boton pulsado queda pendiente para reconectar`() {
        buttons.down("Left")
        buttons.connectionLost()
        assertTrue(buttons.anyStuck)
        assertEquals(listOf("Left"), buttons.staleButtons)
        assertFalse(buttons.up("Left")) // ya no se considera pulsado por esta conexion
        buttons.clearStale()
        assertFalse(buttons.anyStuck)
    }

    @Test
    fun `los pendientes siguen ahi hasta que se limpian`() {
        buttons.down("Right")
        buttons.connectionLost()
        assertEquals(listOf("Right"), buttons.staleButtons)
        assertEquals(listOf("Right"), buttons.staleButtons) // un envio fallido no los pierde
    }

    @Test
    fun `un fallo al soltar al salir los deja como pendientes sin duplicar`() {
        buttons.addStale(listOf("Left"))
        buttons.addStale(listOf("Left", "Right"))
        assertEquals(listOf("Left", "Right"), buttons.staleButtons)
    }

    @Test
    fun `sin nada pulsado no hay nada atascado`() {
        assertFalse(buttons.anyStuck)
        buttons.down("Left")
        assertTrue(buttons.anyStuck)
        buttons.up("Left")
        assertFalse(buttons.anyStuck)
    }
}
