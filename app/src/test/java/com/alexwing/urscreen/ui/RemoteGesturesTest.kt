package com.alexwing.urscreen.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteGesturesTest {
    private val slop = 20f

    private fun clasifica(span: Float, pan: Offset) = classifyTwoFingers(span, pan, slop)

    @Test
    fun `mientras no se muevan lo bastante no se decide`() {
        assertNull(clasifica(0f, Offset.Zero))
        assertNull(clasifica(15f, Offset(5f, 12f)))
    }

    @Test
    fun `arrastrar los dos dedos es rueda`() {
        assertEquals(MultiMode.Scroll, clasifica(0f, Offset(0f, 25f)))
        assertEquals(MultiMode.Scroll, clasifica(0f, Offset(3f, -40f)))
    }

    @Test
    fun `que la separacion baile al hacer rueda no la convierte en zoom`() {
        assertEquals(MultiMode.Scroll, clasifica(18f, Offset(0f, 25f)))
        assertEquals(MultiMode.Scroll, clasifica(-70f, Offset(0f, 90f)))
    }

    @Test
    fun `pellizcar es zoom`() {
        assertEquals(MultiMode.Pinch, clasifica(70f, Offset(0f, 10f)))
        assertEquals(MultiMode.Pinch, clasifica(-70f, Offset.Zero))
    }

    @Test
    fun `pellizcar con un dedo quieto es zoom, sin pasar antes por rueda`() {
        // El centro se mueve la mitad de lo que cambia la separación.
        for (d in 1..61) {
            val mode = clasifica(d.toFloat(), Offset(0f, d / 2f))
            if (d <= 60) assertNull(mode) else assertEquals(MultiMode.Pinch, mode)
        }
    }

    @Test
    fun `si se mueven mucho y sigue sin estar claro es rueda`() {
        assertEquals(MultiMode.Scroll, clasifica(80f, Offset(0f, 70f)))
    }

    @Test
    fun `la vista solo se desplaza junto al borde, y mas cuanto mas cerca`() {
        assertEquals(0f, edgePan(500f, 1000f, 50f, 10f), 0f)
        assertEquals(5f, edgePan(25f, 1000f, 50f, 10f), 0.01f)
        assertEquals(10f, edgePan(-30f, 1000f, 50f, 10f), 0.01f)
        assertEquals(-10f, edgePan(1000f, 1000f, 50f, 10f), 0.01f)
        assertEquals(0f, edgePan(10f, 80f, 50f, 10f), 0f)
    }

    @Test
    fun `la lupa va encima del dedo, y arriba del todo a un lado sin taparlo`() {
        assertEquals(Offset(500f, 340f), loupeCenter(Offset(500f, 500f), 1000f, 800f, 100f, 60f))
        for (x in listOf(5f, 400f, 995f)) {
            val finger = Offset(x, 20f)
            val c = loupeCenter(finger, 1000f, 800f, 100f, 60f)
            assertTrue(c.x in 100f..900f && c.y in 100f..700f)
            assertTrue((c - finger).getDistance() > 100f)
        }
    }

    @Test
    fun `con clamp, salirse de la imagen da el borde`() {
        assertNull(mapTapToSource(-5f, 50f, 100f, 100f, 100, 100, 0, 0, 0, 0))
        assertEquals(SourcePoint(0, 50), mapTapToSource(-5f, 50f, 100f, 100f, 100, 100, 0, 0, 0, 0, clamp = true))
        assertEquals(SourcePoint(99, 99), mapTapToSource(500f, 500f, 100f, 100f, 100, 100, 0, 0, 0, 0, clamp = true))
    }
}
