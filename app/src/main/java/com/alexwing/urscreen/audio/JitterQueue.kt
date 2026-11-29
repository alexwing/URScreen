package com.alexwing.urscreen.audio

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Cola entre el hilo que recibe de la red y el hilo que escribe en el AudioTrack.
 *
 * Empieza «acumulando»: no entrega nada hasta que lo encolado alcanza [prebufferMs].
 * Entonces pasa a «sonando» y entrega en orden. Que la cola se vacíe no es un corte (el AudioTrack tiene su propio
 * búfer); el que reproduce avisa con [rebuffer] cuando de verdad se quedó sin datos. Si lo encolado supera [maxMs],
 * descarta los trozos más viejos.
 */
class JitterQueue(private val bytesPerMs: Int, prebufferMs: Int = 100, maxMs: Int = 300) {

    data class Stats(val received: Long, val lost: Long, val dropped: Long, val underruns: Long)

    init {
        require(bytesPerMs > 0) { "bytesPerMs debe ser positivo" }
    }

    private val prebufferBytes = prebufferMs * bytesPerMs
    private val maxBytes = maxMs * bytesPerMs

    private val lock = ReentrantLock()
    private val available = lock.newCondition()
    private val queue = ArrayDeque<AudioChunk>()
    private var queuedBytes = 0
    private var playing = false
    private var closed = false
    private var lastSeq: Long? = null
    private var received = 0L
    private var lost = 0L
    private var dropped = 0L
    private var underruns = 0L

    /** Encola un trozo. Si lo encolado supera maxMs, descarta los trozos MÁS VIEJOS hasta quedar por debajo (el audio atrasado no sirve). Devuelve cuántos descartó. Cuenta como pérdida cada hueco en seq respecto al trozo anterior recibido (si seq > anterior + 1, se suman seq - anterior - 1 perdidos; una seq menor o igual que la anterior —reinicio del emisor— no cuenta como pérdida y solo reinicia la referencia). */
    fun offer(chunk: AudioChunk): Int {
        lock.withLock {
            if (closed) return 0
            received++
            val last = lastSeq
            if (last != null && chunk.seq > last + 1) lost += chunk.seq - last - 1
            lastSeq = chunk.seq

            queue.addLast(chunk)
            queuedBytes += chunk.pcm.size
            if (!playing && queuedBytes >= prebufferBytes) playing = true

            var dropCount = 0
            // Se conserva siempre el trozo recién llegado (queue.size > 1).
            while (queuedBytes > maxBytes && queue.size > 1) {
                queuedBytes -= queue.removeFirst().pcm.size
                dropCount++
            }
            dropped += dropCount
            available.signalAll()
            return dropCount
        }
    }

    /** Sin bloquear: null si no hay nada o si todavía se está acumulando (ver abajo). */
    fun tryTake(): AudioChunk? = lock.withLock { takeLocked() }

    /** Bloquea hasta timeoutMs esperando un trozo disponible; null si vence el plazo, si se cierra la cola o si se interrumpe el hilo. */
    fun take(timeoutMs: Long): AudioChunk? {
        var nanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        lock.withLock {
            while (true) {
                takeLocked()?.let { return it }
                if (closed || nanos <= 0L) return null
                nanos = try {
                    available.awaitNanos(nanos)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }
    }

    /** Vacía la cola y vuelve a «acumulando». No cuenta underrun ni borra las estadísticas. */
    fun clear() {
        lock.withLock {
            queue.clear()
            queuedBytes = 0
            playing = false
        }
    }

    /** Despierta a los que esperan; después take devuelve null y offer no hace nada. */
    fun close() {
        lock.withLock {
            closed = true
            available.signalAll()
        }
    }

    /** Duración encolada ahora (bytes / bytesPerMs). */
    val queuedMs: Int
        get() = lock.withLock { queuedBytes / bytesPerMs }

    val stats: Stats
        get() = lock.withLock { Stats(received, lost, dropped, underruns) }

    /**
     * Vuelve a «acumulando» tras un corte real de la reproducción (el AudioTrack se quedó sin datos): conviene juntar
     * [prebufferMs] otra vez antes de reanudar, o el audio sonaría a golpes. Cuenta un underrun.
     */
    fun rebuffer() {
        lock.withLock {
            playing = false
            underruns++
        }
    }

    /** Debe llamarse con el lock tomado. */
    private fun takeLocked(): AudioChunk? {
        if (closed || !playing || queue.isEmpty()) return null
        val chunk = queue.removeFirst()
        queuedBytes -= chunk.pcm.size
        return chunk
    }
}
