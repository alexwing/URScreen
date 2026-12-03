package com.alexwing.urscreen.clipboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoGuardTest {

    @Test
    fun `recuerda los ocho ultimos hashes por defecto`() {
        val guard = EchoGuard()
        for (i in 1..8) guard.remember("h$i")
        for (i in 1..8) assertTrue("h$i", guard.isEcho("h$i"))
        assertFalse(guard.isEcho("otro"))
    }

    @Test
    fun `al pasar la capacidad expulsa el mas antiguo`() {
        val guard = EchoGuard()
        for (i in 1..9) guard.remember("h$i")
        assertFalse(guard.isEcho("h1"))
        for (i in 2..9) assertTrue("h$i", guard.isEcho("h$i"))
    }

    @Test
    fun `una capacidad propia se respeta`() {
        val guard = EchoGuard(capacity = 2)
        guard.remember("a")
        guard.remember("b")
        guard.remember("c")
        assertFalse(guard.isEcho("a"))
        assertTrue(guard.isEcho("b"))
        assertTrue(guard.isEcho("c"))
    }

    @Test
    fun `un hash repetido no ocupa otro hueco`() {
        val guard = EchoGuard(capacity = 2)
        guard.remember("a")
        guard.remember("b")
        guard.remember("a") // pasa a ser el más reciente; "b" sigue dentro
        guard.remember("c") // expulsa "b", que es ahora el más antiguo
        assertTrue(guard.isEcho("a"))
        assertFalse(guard.isEcho("b"))
        assertTrue(guard.isEcho("c"))
    }
}
