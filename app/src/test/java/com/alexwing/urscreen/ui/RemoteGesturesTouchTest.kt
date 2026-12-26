package com.alexwing.urscreen.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Toques simulados sobre el reconocedor de verdad: qué gesto sale de cada secuencia de dedos. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoteGesturesTouchTest {
    @get:Rule
    val rule = createComposeRule()

    private val log = mutableListOf<String>()
    private var panned = Offset.Zero
    private var scrolled = 0f
    private var zoomed = 1f
    private var dragStart = Offset.Zero
    private var dragEnd = Offset.Zero

    private fun note(what: String) {
        if (log.lastOrNull() != what) log += what
    }

    private val handler = object : RemoteGestureHandler {
        override fun onTap(position: Offset, viewSize: IntSize) = note("clic")
        override fun onPan(delta: Offset, viewSize: IntSize) { note("vista"); panned += delta }
        override fun onHold(position: Offset, viewSize: IntSize) = note("agarra")
        override fun onLongPress(position: Offset, viewSize: IntSize) = note("derecho")
        override fun onDragStart(start: Offset, viewSize: IntSize) { note("pulsa"); dragStart = start }
        override fun onDragMove(position: Offset, viewSize: IntSize) = note("mueve")
        override fun onDragEnd(position: Offset, viewSize: IntSize) { note("suelta"); dragEnd = position }
        override fun onHoldFinished() = note("fin")
        override fun onPinchPan(centroid: Offset, zoom: Float, pan: Offset, viewSize: IntSize) { note("zoom"); zoomed *= zoom }
        override fun onScrollStart(centroid: Offset, viewSize: IntSize) = note("rueda")
        override fun onScroll(deltaY: Float, viewSize: IntSize) { scrolled += deltaY }
        override fun onMouseMove(position: Offset, viewSize: IntSize) = Unit
        override fun onMouseButton(button: String, pressed: Boolean, position: Offset, viewSize: IntSize) = Unit
        override fun onMouseWheel(position: Offset, deltaY: Float, viewSize: IntSize) = Unit
        override fun onMouseCancel() = Unit
    }

    private fun touch(block: TouchInjectionScope.() -> Unit): List<String> {
        rule.setContent { Box(Modifier.fillMaxSize().testTag("vista").remoteGestures(handler)) }
        rule.onNodeWithTag("vista").performTouchInput(block)
        rule.waitForIdle()
        return log
    }

    private val a = Offset(100f, 200f)
    private val b = Offset(220f, 200f)

    @Test
    fun `toque corto es clic`() {
        assertEquals(listOf("clic"), touch { down(a); advanceEventTime(80); up() })
    }

    @Test
    fun `mantener y soltar es clic derecho, sin pulsar el izquierdo`() {
        assertEquals(listOf("agarra", "derecho", "fin"), touch { down(a); advanceEventTime(600); up() })
    }

    @Test
    fun `mantener y mover arrastra desde donde se apoyo el dedo`() {
        val seen = touch {
            down(a); advanceEventTime(600)
            repeat(10) { moveBy(Offset(10f, 8f)) }
            up()
        }
        assertEquals(listOf("agarra", "pulsa", "mueve", "suelta", "fin"), seen)
        assertEquals(a, dragStart)
        assertEquals(a + Offset(100f, 80f), dragEnd)
    }

    @Test
    fun `apoyar otro dedo a mitad del arrastre no lo corta`() {
        val seen = touch {
            down(0, a); advanceEventTime(600)
            repeat(5) { moveBy(0, Offset(10f, 0f)) }
            down(1, b)
            repeat(5) { moveBy(0, Offset(10f, 0f)) }
            up(1)
            repeat(5) { moveBy(0, Offset(10f, 0f)) }
            up(0)
        }
        assertEquals(listOf("agarra", "pulsa", "mueve", "suelta", "fin"), seen)
        assertEquals(a + Offset(150f, 0f), dragEnd)
    }

    @Test
    fun `deslizar sin esperar mueve la vista y no arrastra`() {
        val seen = touch { down(a); repeat(10) { moveBy(Offset(10f, 0f)) }; up() }
        assertEquals(listOf("vista"), seen)
        assertTrue(panned.x > 50f)
    }

    @Test
    fun `dos dedos en vertical son rueda aunque la separacion baile`() {
        val seen = touch {
            down(0, a); down(1, b)
            repeat(20) { i ->
                updatePointerBy(0, Offset(if (i % 2 == 0) -8f else 8f, 8f))
                updatePointerBy(1, Offset(if (i % 3 == 0) 6f else -2f, 9f))
                move()
            }
            up(0); up(1)
        }
        assertEquals(listOf("rueda"), seen)
        assertTrue("rueda $scrolled", scrolled > 120f)
    }

    @Test
    fun `separar los dedos es zoom`() {
        val seen = touch {
            down(0, a); down(1, b)
            repeat(15) { updatePointerBy(0, Offset(-5f, 0f)); updatePointerBy(1, Offset(6f, 0f)); move() }
            up(0); up(1)
        }
        assertEquals(listOf("zoom"), seen)
        assertTrue("zoom $zoomed", zoomed > 1.2f)
    }
}
