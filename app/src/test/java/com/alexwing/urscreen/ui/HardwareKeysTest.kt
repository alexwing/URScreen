package com.alexwing.urscreen.ui

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareKeysTest {

    private val names = SpanishKeyboard.allKeys.map { it.name }.toSet()

    // Teclas que no están en el teclado en pantalla pero el servidor acepta (ver HardwareKeys).
    private val fueraDelTeclado = setOf(
        "home", "end", "pageup", "pagedown", "insert", "rctrl", "rwin", "apps",
        "numpad0", "numpad1", "numpad2", "numpad3", "numpad4", "numpad5", "numpad6", "numpad7", "numpad8", "numpad9",
        "numpadadd", "numpadsubtract", "numpadmultiply", "numpaddivide", "numpaddecimal",
    )

    private val porScanCode = (0..255).mapNotNull { sc -> HardwareKeys.nameFor(sc, 0)?.let { sc to it } }
    private val alcanzables = porScanCode.map { it.second }.toSet() +
        (0..300).mapNotNull { kc -> HardwareKeys.nameFor(0, kc) }

    @Test
    fun `todo nombre devuelto esta en el teclado en pantalla o es una tecla fuera de el con evidencia`() {
        val desconocidos = alcanzables - names - fueraDelTeclado

        assertEquals(emptySet<String>(), desconocidos)
    }

    @Test
    fun `todas las teclas del teclado en pantalla son alcanzables desde algun scanCode`() {
        val inalcanzables = names - porScanCode.map { it.second }.toSet()

        assertEquals(emptySet<String>(), inalcanzables)
    }

    @Test
    fun `dos scanCodes distintos no dan el mismo nombre`() {
        val repetidos = porScanCode.groupBy({ it.second }, { it.first }).filterValues { it.size > 1 }

        assertEquals(emptyMap<String, List<Int>>(), repetidos)
    }

    @Test
    fun `sin scanCode se usa el keyCode`() {
        assertEquals("a", HardwareKeys.nameFor(0, KeyEvent.KEYCODE_A))
        assertEquals("return", HardwareKeys.nameFor(0, KeyEvent.KEYCODE_ENTER))
        assertEquals("left", HardwareKeys.nameFor(0, KeyEvent.KEYCODE_DPAD_LEFT))
    }

    @Test
    fun `un scanCode conocido manda sobre el keyCode`() {
        // scanCode 30 es la A en evdev, aunque el keyCode diga Atrás
        assertEquals("a", HardwareKeys.nameFor(30, KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun `Back, volumen y encendido no se reenvian`() {
        assertNull(HardwareKeys.nameFor(0, KeyEvent.KEYCODE_BACK))
        assertNull(HardwareKeys.nameFor(0, KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(HardwareKeys.nameFor(0, KeyEvent.KEYCODE_VOLUME_DOWN))
        assertNull(HardwareKeys.nameFor(0, KeyEvent.KEYCODE_POWER))
        assertNull(HardwareKeys.nameFor(999, KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun `el Intro del teclado numerico no se confunde con el Intro principal`() {
        // Sin mapear a propósito: si entrara, sería otro scanCode con el mismo nombre "return".
        assertNull(HardwareKeys.nameFor(96, KeyEvent.KEYCODE_NUMPAD_ENTER))
    }
}
