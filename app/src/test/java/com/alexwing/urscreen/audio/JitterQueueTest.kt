package com.alexwing.urscreen.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class JitterQueueTest {

    // 24 kHz estéreo de 16 bits: 96 bytes por ms. Un trozo de 20 ms son 1920 bytes.
    private val bytesPerMs = 96
    private val trozo = 1920

    // Precarga de 100 ms = 5 trozos; máximo de 300 ms = 15 trozos.
    private val queue = JitterQueue(bytesPerMs)

    private fun chunk(seq: Long, bytes: Int = trozo) = AudioChunk(seq, ByteArray(bytes))

    @Test
    fun `no entrega nada antes de la precarga`() {
        for (i in 0L until 4L) queue.offer(chunk(i))

        assertNull(queue.tryTake())
        assertEquals(80, queue.queuedMs)
    }

    @Test
    fun `tras la precarga entrega en orden`() {
        for (i in 0L until 5L) queue.offer(chunk(i))

        assertEquals(100, queue.queuedMs)
        for (i in 0L until 5L) assertEquals(i, queue.tryTake()!!.seq)
    }

    @Test
    fun `al vaciarse sigue sonando y lo siguiente se entrega sin volver a precargar`() {
        for (i in 0L until 5L) queue.offer(chunk(i))
        repeat(5) { queue.tryTake() }
        assertNull(queue.tryTake())

        queue.offer(chunk(5))
        assertEquals(5L, queue.tryTake()!!.seq)
        assertEquals(0L, queue.stats.underruns)
    }

    @Test
    fun `rebuffer vuelve a acumular y cuenta un underrun`() {
        for (i in 0L until 5L) queue.offer(chunk(i))
        repeat(5) { queue.tryTake() }

        queue.rebuffer()

        assertEquals(1L, queue.stats.underruns)
        queue.offer(chunk(5))
        assertNull(queue.tryTake()) // solo 20 ms: acumulando otra vez
        for (i in 6L until 10L) queue.offer(chunk(i))
        assertEquals(5L, queue.tryTake()!!.seq)
    }

    @Test
    fun `descarta los mas viejos al pasar maxMs y devuelve cuantos descarto`() {
        for (i in 0L until 15L) assertEquals(0, queue.offer(chunk(i))) // 300 ms exactos: sin descartes

        // Un trozo de 100 ms más: hay que bajar 9600 bytes, o sea 5 trozos de 1920.
        val descartados = queue.offer(chunk(15, bytes = 9600))

        assertEquals(5, descartados)
        assertEquals(5L, queue.stats.dropped)
        assertTrue(queue.queuedMs <= 300)
        assertEquals(5L, queue.tryTake()!!.seq) // los más viejos (0..4) se han ido
    }

    @Test
    fun `cuenta perdidas por huecos de seq`() {
        queue.offer(chunk(0))
        queue.offer(chunk(1))
        queue.offer(chunk(5)) // faltan 2, 3 y 4

        assertEquals(3L, queue.stats.lost)
        assertEquals(3L, queue.stats.received)
    }

    @Test
    fun `un reinicio del emisor no cuenta como perdida`() {
        queue.offer(chunk(100))
        queue.offer(chunk(101))
        queue.offer(chunk(0)) // reinicio: solo reinicia la referencia
        queue.offer(chunk(1))
        queue.offer(chunk(2))
        assertEquals(0L, queue.stats.lost)

        queue.offer(chunk(5)) // hueco real tras el reinicio: 3 y 4
        assertEquals(2L, queue.stats.lost)
    }

    @Test
    fun `clear vuelve a acumular sin contar underrun y conserva las estadisticas`() {
        for (i in 0L until 5L) queue.offer(chunk(i))
        queue.tryTake()
        queue.clear()

        assertEquals(0, queue.queuedMs)
        assertEquals(0L, queue.stats.underruns)
        assertEquals(5L, queue.stats.received)
        for (i in 10L until 15L) queue.offer(chunk(i))
        assertEquals(10L, queue.tryTake()!!.seq)
    }

    @Test
    fun `take sin datos vence el plazo y devuelve null`() {
        val inicio = System.nanoTime()
        assertNull(queue.take(10))
        assertTrue(System.nanoTime() - inicio < 1_000_000_000L)
    }

    @Test
    fun `take bloquea y despierta cuando otro hilo hace offer`() {
        val resultado = AtomicReference<AudioChunk?>()
        val hilo = Thread { resultado.set(queue.take(2000)) }
        hilo.start()
        Thread.sleep(20)
        for (i in 0L until 5L) queue.offer(chunk(i))
        hilo.join(2000)

        assertFalse(hilo.isAlive)
        assertEquals(0L, resultado.get()!!.seq)
    }

    @Test
    fun `take devuelve null tras close y offer ya no hace nada`() {
        val resultado = AtomicReference<AudioChunk?>(chunk(-1))
        val hilo = Thread { resultado.set(queue.take(5000)) }
        hilo.start()
        Thread.sleep(20)
        queue.close()
        hilo.join(2000)

        assertFalse(hilo.isAlive)
        assertNull(resultado.get())
        assertEquals(0, queue.offer(chunk(0)))
        assertEquals(0L, queue.stats.received)
        assertNull(queue.take(0))
    }

    @Test
    fun `take interrumpido devuelve null y conserva la interrupcion`() {
        Thread.currentThread().interrupt()
        assertNull(queue.take(1000))
        assertTrue(Thread.interrupted())
    }
}
