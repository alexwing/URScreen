package com.alexwing.urscreen.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveThrottleTest {
    private var now = 1_000L
    private val throttle = MoveThrottle(intervalMs = 16) { now }

    @Test
    fun `la primera posicion se envia al momento`() {
        assertEquals(SourcePoint(10, 20), throttle.offer(10, 20))
    }

    @Test
    fun `dentro del intervalo se retiene y se entrega al cumplirse`() {
        throttle.offer(0, 0)
        now += 5
        assertNull(throttle.offer(1, 1))
        assertEquals(11L, throttle.waitMs())
        assertNull(throttle.due()) // aun es pronto
        now += 11
        assertEquals(SourcePoint(1, 1), throttle.due())
        assertNull(throttle.waitMs())
        assertNull(throttle.due())
    }

    @Test
    fun `siempre acaba enviando la ultima posicion`() {
        throttle.offer(0, 0)
        now += 3
        throttle.offer(1, 1)
        now += 3
        throttle.offer(2, 2)
        now += 3
        throttle.offer(3, 3)
        now += 20
        assertEquals(SourcePoint(3, 3), throttle.due())
    }

    @Test
    fun `pasado el intervalo una posicion nueva se envia directa y anula la pendiente`() {
        throttle.offer(0, 0)
        now += 5
        throttle.offer(1, 1)
        now += 16
        assertEquals(SourcePoint(2, 2), throttle.offer(2, 2))
        assertNull(throttle.due())
    }

    @Test
    fun `el ritmo maximo es un envio por intervalo`() {
        var enviados = 0
        repeat(1000) { // un evento por ms durante un segundo
            if (throttle.offer(it, it) != null) enviados++
            now += 1
            if (throttle.due() != null) enviados++
        }
        assertTrue("enviados: $enviados", enviados in 60..65) // ~62 envios/s
    }

    @Test
    fun `noteSent descarta lo pendiente y reinicia el intervalo`() {
        throttle.offer(0, 0)
        now += 5
        throttle.offer(1, 1)
        throttle.noteSent()
        assertNull(throttle.waitMs())
        now += 5
        assertNull(throttle.offer(2, 2)) // sigue dentro del intervalo contado desde noteSent
    }

    @Test(expected = IllegalArgumentException::class)
    fun `un intervalo cero lanza IllegalArgumentException`() {
        MoveThrottle(intervalMs = 0) { now }
    }

    // Con realimentación: camino rápido a 16 ms, suelo seguro a 60 ms, hasta 4 sin confirmar.
    private val adaptive = MoveThrottle(intervalMs = 60, fastIntervalMs = 16, maxOutstanding = 4) { now }

    /** Ofrece y registra un movimiento como lo haría el VM; devuelve si se envió. */
    private fun send(n: Int): Boolean = adaptive.offer(n, n)?.also { adaptive.recordSent(it.x, it.y) } != null

    /** Envía 4 movimientos (0..3) a 16 ms, sin confirmar ninguno. */
    private fun fillQueue() {
        assertTrue(send(0))
        repeat(3) {
            now += 16
            assertTrue(send(it + 1))
        }
    }

    @Test
    fun `sin confirmaciones se envian 4 a 16 ms y el quinto espera a los 60`() {
        fillQueue()
        now += 16
        assertFalse(send(4))
        now += 43 // 59 ms desde el ultimo
        assertNull(adaptive.due())
        now += 1
        assertEquals(SourcePoint(4, 4), adaptive.due())
    }

    @Test
    fun `una confirmacion con coincidencia reabre el camino rapido`() {
        fillQueue()
        now += 16
        assertFalse(send(4))
        adaptive.onCursor(0, 0)
        assertEquals(SourcePoint(4, 4), adaptive.due()) // outstanding 3 < 4
    }

    @Test
    fun `una confirmacion sin coincidencia no cambia nada`() {
        fillQueue()
        adaptive.onCursor(99, 99)
        now += 16
        assertFalse(send(4))
    }

    @Test
    fun `confirmar una posicion intermedia confirma tambien las anteriores`() {
        fillQueue()
        adaptive.onCursor(2, 2) // confirma 0, 1 y 2: solo el 3 queda sin confirmar
        now += 16
        assertTrue(send(4))
        now += 16
        assertTrue(send(5))
        now += 16
        assertTrue(send(6)) // con este quedan 4 sin confirmar
        now += 16
        assertFalse(send(7))
    }

    @Test
    fun `posiciones repetidas confirman la mas reciente`() {
        adaptive.recordSent(5, 5)
        adaptive.recordSent(7, 7)
        adaptive.recordSent(5, 5)
        adaptive.recordSent(8, 8)
        adaptive.onCursor(5, 5) // confirma el tercero: queda 1 sin confirmar
        now += 16
        assertTrue(send(9)) // 1 -> 2
        now += 16
        assertTrue(send(10)) // 3
        now += 16
        assertTrue(send(11)) // 4 sin confirmar: ya no caben más
        now += 16
        assertFalse(send(12))
    }

    @Test
    fun `una confirmacion ya confirmada no deshace nada`() {
        fillQueue()
        adaptive.onCursor(3, 3) // todo confirmado
        adaptive.onCursor(0, 0) // cursor viejo: no resucita movimientos
        repeat(4) {
            now += 16
            assertTrue(send(10 + it))
        }
    }

    @Test
    fun `reset vacia el estado`() {
        fillQueue()
        adaptive.offer(9, 9) // pendiente
        adaptive.reset()
        assertNull(adaptive.waitMs())
        assertNotNull(adaptive.offer(1, 1)) // como la primera vez
        adaptive.onCursor(3, 3) // lo anterior ya no existe
        repeat(3) {
            adaptive.recordSent(it, it)
        }
        adaptive.recordSent(1, 1)
        now += 16
        assertNull(adaptive.offer(2, 2)) // outstanding 4
    }

    @Test
    fun `waitMs no pasa de 10 con pendiente`() {
        fillQueue()
        now += 16
        assertFalse(send(4))
        assertEquals(10L, adaptive.waitMs()) // faltan 44 para el suelo seguro
        adaptive.onCursor(3, 3)
        assertEquals(0L, adaptive.waitMs()) // camino rapido abierto
    }

    @Test
    fun `con la cola llena el movimiento se retiene hasta los 60 ms aunque llegue un cursor sin coincidencia`() {
        fillQueue()
        now += 20
        assertFalse(send(4))
        adaptive.onCursor(50, 50)
        assertEquals(10L, adaptive.waitMs())
        assertNull(adaptive.due())
    }
}
