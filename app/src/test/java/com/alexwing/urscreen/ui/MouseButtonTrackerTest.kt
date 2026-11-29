package com.alexwing.urscreen.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseButtonTrackerTest {
    private val tracker = MouseButtonTracker()

    @Test
    fun `cada boton se mapea a su nombre del servidor`() {
        assertEquals(listOf(MouseButtonChange("Left", true)), tracker.update(true, false, false))
        assertEquals(listOf(MouseButtonChange("Left", false)), tracker.update(false, false, false))
        assertEquals(listOf(MouseButtonChange("Right", true)), tracker.update(false, true, false))
        assertEquals(listOf(MouseButtonChange("Right", false)), tracker.update(false, false, false))
        assertEquals(listOf(MouseButtonChange("Middle", true)), tracker.update(false, false, true))
        assertEquals(listOf(MouseButtonChange("Middle", false)), tracker.update(false, false, false))
    }

    @Test
    fun `sin cambios no hay nada que enviar`() {
        assertTrue(tracker.update(false, false, false).isEmpty())
        tracker.update(true, false, false)
        assertTrue(tracker.update(true, false, false).isEmpty()) // movimiento arrastrando
    }

    @Test
    fun `varios botones a la vez se siguen por separado`() {
        tracker.update(true, false, false)
        assertEquals(listOf(MouseButtonChange("Right", true)), tracker.update(true, true, false))
        assertEquals(listOf(MouseButtonChange("Left", false)), tracker.update(false, true, false))
    }

    @Test
    fun `en un mismo evento las pulsaciones van antes que las liberaciones`() {
        tracker.update(true, false, false)
        assertEquals(
            listOf(MouseButtonChange("Right", true), MouseButtonChange("Left", false)),
            tracker.update(false, true, false),
        )
    }
}
