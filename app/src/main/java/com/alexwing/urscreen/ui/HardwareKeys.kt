package com.alexwing.urscreen.ui

import android.view.KeyEvent

/**
 * Traduce una tecla de un teclado físico al nombre que usa el teclado en pantalla ([SpanishKeyboard]), que a su vez
 * es el que entiende el servidor de Unified Remote.
 *
 * Se mira primero el scanCode (código evdev de Linux): es posicional, así que la tecla sale igual aunque Android
 * tenga otra distribución cargada. El keyCode solo entra si no hay scanCode (0 o desconocido), que pasa con
 * eventos sintéticos.
 *
 * Teclas fuera del teclado en pantalla (Inicio, Fin, RePág, AvPág, Insertar, Ctrl derecho, Win derecho, menú,
 * teclado numérico) se incluyen solo si el servidor las acepta: "pageup", "pagedown" y "home" aparecen en los
 * remotes oficiales; el resto (end, insert, rctrl, rwin, apps, numpad*) está en la tabla de nombres de
 * RemoteServerWin.exe. Ojo: "menu" en el servidor es Alt, no la tecla de aplicación, por eso esa tecla va como "apps".
 */
object HardwareKeys {

    private val byScanCode: Map<Int, String> = buildMap {
        put(1, "esc")
        "1234567890".forEachIndexed { i, c -> put(2 + i, c.toString()) }   // 2..11 = 1..9, 0
        put(12, "oem_4")      // '?
        put(13, "oem_6")      // ¡¿
        put(14, "back")
        put(15, "tab")
        "qwertyuiop".forEachIndexed { i, c -> put(16 + i, c.toString()) }
        put(26, "oem_1")      // `^
        put(27, "oem_plus")   // +*
        put(28, "return")
        put(29, "lctrl")
        "asdfghjkl".forEachIndexed { i, c -> put(30 + i, c.toString()) }
        put(39, "oem_3")      // Ñ
        put(40, "oem_7")      // ´¨
        put(41, "oem_5")      // ºª
        put(42, "lshift")
        put(43, "oem_2")      // Ç
        "zxcvbnm".forEachIndexed { i, c -> put(44 + i, c.toString()) }
        put(51, "oem_comma")
        put(52, "oem_period")
        put(53, "oem_minus")
        put(54, "rshift")
        put(55, "numpadmultiply")
        put(56, "lalt")
        put(57, "space")
        put(58, "capital")
        for (f in 1..10) put(58 + f, "f$f")      // 59..68
        put(71, "numpad7")
        put(72, "numpad8")
        put(73, "numpad9")
        put(74, "numpadsubtract")
        put(75, "numpad4")
        put(76, "numpad5")
        put(77, "numpad6")
        put(78, "numpadadd")
        put(79, "numpad1")
        put(80, "numpad2")
        put(81, "numpad3")
        put(82, "numpad0")
        put(83, "numpaddecimal")
        put(86, "oem_102")   // < >
        put(87, "f11")
        put(88, "f12")
        put(97, "rctrl")
        put(98, "numpaddivide")
        put(100, "ralt")
        put(102, "home")
        put(103, "up")
        put(104, "pageup")
        put(105, "left")
        put(106, "right")
        put(107, "end")
        put(108, "down")
        put(109, "pagedown")
        put(110, "insert")
        put(111, "delete")
        put(125, "lwin")
        put(126, "rwin")
        put(127, "apps")
    }

    private val byKeyCode: Map<Int, String> = buildMap {
        for (i in 0..25) put(KeyEvent.KEYCODE_A + i, ('a' + i).toString())
        for (d in 0..9) put(KeyEvent.KEYCODE_0 + d, d.toString())
        for (f in 1..12) put(KeyEvent.KEYCODE_F1 + f - 1, "f$f")
        for (d in 0..9) put(KeyEvent.KEYCODE_NUMPAD_0 + d, "numpad$d")
        put(KeyEvent.KEYCODE_NUMPAD_DIVIDE, "numpaddivide")
        put(KeyEvent.KEYCODE_NUMPAD_MULTIPLY, "numpadmultiply")
        put(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, "numpadsubtract")
        put(KeyEvent.KEYCODE_NUMPAD_ADD, "numpadadd")
        put(KeyEvent.KEYCODE_NUMPAD_DOT, "numpaddecimal")
        put(KeyEvent.KEYCODE_DPAD_UP, "up")
        put(KeyEvent.KEYCODE_DPAD_DOWN, "down")
        put(KeyEvent.KEYCODE_DPAD_LEFT, "left")
        put(KeyEvent.KEYCODE_DPAD_RIGHT, "right")
        put(KeyEvent.KEYCODE_ENTER, "return")
        put(KeyEvent.KEYCODE_DEL, "back")
        put(KeyEvent.KEYCODE_FORWARD_DEL, "delete")
        put(KeyEvent.KEYCODE_SPACE, "space")
        put(KeyEvent.KEYCODE_TAB, "tab")
        put(KeyEvent.KEYCODE_ESCAPE, "esc")
        put(KeyEvent.KEYCODE_CAPS_LOCK, "capital")
        put(KeyEvent.KEYCODE_SHIFT_LEFT, "lshift")
        put(KeyEvent.KEYCODE_SHIFT_RIGHT, "rshift")
        put(KeyEvent.KEYCODE_CTRL_LEFT, "lctrl")
        put(KeyEvent.KEYCODE_CTRL_RIGHT, "rctrl")
        put(KeyEvent.KEYCODE_ALT_LEFT, "lalt")
        put(KeyEvent.KEYCODE_ALT_RIGHT, "ralt")
        put(KeyEvent.KEYCODE_META_LEFT, "lwin")
        put(KeyEvent.KEYCODE_META_RIGHT, "rwin")
        put(KeyEvent.KEYCODE_MENU, "apps")
        put(KeyEvent.KEYCODE_MOVE_HOME, "home")
        put(KeyEvent.KEYCODE_MOVE_END, "end")
        put(KeyEvent.KEYCODE_PAGE_UP, "pageup")
        put(KeyEvent.KEYCODE_PAGE_DOWN, "pagedown")
        put(KeyEvent.KEYCODE_INSERT, "insert")
    }

    /** Nombre del teclado en pantalla para esta tecla física, o `null` si no la gestionamos (Back, volumen...). */
    fun nameFor(scanCode: Int, keyCode: Int): String? = byScanCode[scanCode] ?: byKeyCode[keyCode]
}
