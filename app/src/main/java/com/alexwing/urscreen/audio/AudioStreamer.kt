package com.alexwing.urscreen.audio

import android.util.Log
import com.alexwing.urscreen.net.UrAuthException
import com.alexwing.urscreen.net.UrConnection
import com.alexwing.urscreen.net.UrSession
import com.alexwing.urscreen.protocol.UrMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.SocketTimeoutException

/** Lo que ve la interfaz del audio. */
sealed interface AudioState {
    data object Off : AudioState
    data object Starting : AudioState
    data object On : AudioState

    /** No se pudo (o se dejó de poder) recibir audio; [reason] se le enseña al usuario. */
    data class Unavailable(val reason: String) : AudioState
}

/**
 * Recibe el audio del PC del complemento `URScreen.Audio` y lo reproduce. Usa una conexión propia con otro
 * identificador de dispositivo: la de los fotogramas tiene un único lector y el servidor trata cada identificador
 * como una sesión distinta, así que las dos no se estorban.
 *
 * [onState] se llama desde un hilo de fondo.
 */
class AudioStreamer(
    private val host: String,
    private val port: Int,
    private val deviceId: String,
    private val password: String,
    private val username: String?,
    private val scope: CoroutineScope,
    private val onState: (AudioState) -> Unit,
) {
    private var job: Job? = null

    @Volatile
    private var connection: UrConnection? = null

    @Volatile
    private var stopped = false

    fun start() {
        if (job?.isActive == true) return
        stopped = false
        onState(AudioState.Starting)
        job = scope.launch(Dispatchers.IO) { run() }
    }

    /** Para el audio. El socket se cierra desde aquí porque la lectura bloqueante no responde a la cancelación. */
    fun stop() {
        stopped = true
        val conn = connection
        val j = job
        // Avisa al PC para que pare su captura sin esperar al tiempo de espera; si no llega, la captura para sola.
        scope.launch(Dispatchers.IO) {
            if (conn != null) runCatching { conn.send(UrMessages.audioStop(deviceId)) }
            conn?.close()
            j?.cancel()
        }
    }

    private suspend fun run() {
        var player: PcmPlayer? = null
        val conn = UrConnection(host, port, connectTimeoutMs = 5_000, readTimeoutMs = READ_TIMEOUT_MS)
        connection = conn
        var loaded = false
        try {
            conn.open()
            // Sin el complemento el servidor apunta el error en su log y no contesta: aquí se sale por tiempo de espera.
            UrSession(conn, deviceId, password, username, UrMessages.AUDIO_REMOTE).connect()
            loaded = true
            conn.send(UrMessages.audioStart(deviceId))
            val startedAt = System.nanoTime()

            var queue: JitterQueue? = null
            val window = Window()
            while (scope.isActive && !stopped) {
                val packet = conn.receive()
                val now = System.nanoTime()
                if (queue == null && now - startedAt > FORMAT_WAIT_NS) {
                    // El latido llega cada segundo, pero el formato no: el capturador no ha arrancado.
                    throw NoCaptureException()
                }
                UrMessages.parseAudioFormat(packet)?.let { fmt ->
                    if (queue == null) {
                        val q = JitterQueue(fmt.sampleRate * fmt.channels * 2 / 1000, PREBUFFER_MS, MAX_QUEUE_MS)
                        queue = q
                        player = PcmPlayer(fmt, q).also { it.start() }
                        onState(AudioState.On)
                        Log.i(TAG, "formato ${fmt.sampleRate} Hz, ${fmt.channels} canales")
                    }
                }
                val blob = UrMessages.parseAudio(packet) ?: continue
                val q = queue ?: continue
                val chunks = AudioChunks.parse(blob.data)
                window.onPacket(now, blob.data.size, chunks.size, blob.count)
                for (c in chunks) q.offer(c)
                window.report(now, q, player)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!stopped) {
                Log.w(TAG, "audio detenido: $e")
                onState(AudioState.Unavailable(describe(e, loaded)))
            }
        } finally {
            player?.shutdown()
            conn.close()
            connection = null
            if (stopped) onState(AudioState.Off)
        }
    }

    private class NoCaptureException : Exception()

    private fun describe(e: Exception, loaded: Boolean): String = when {
        e is UrAuthException -> "El servidor no aceptó la conexión de audio: ${e.message}"
        e is SocketTimeoutException && !loaded ->
            "Este PC no tiene el complemento de audio de UR Screen. Instálalo (carpeta server/URScreenAudio del " +
                "proyecto) y reinicia el servidor de Unified Remote."
        e is NoCaptureException ->
            "El PC no empezó a capturar audio. Comprueba que tiene un dispositivo de salida de sonido activo."
        e is SocketTimeoutException -> "El PC dejó de mandar audio."
        else -> "Se cortó el audio: ${e.message ?: e.javaClass.simpleName}"
    }

    /** Cuentas que se escriben en el log cada pocos segundos para ver cómo llega el audio. */
    private class Window {
        private var windowStart = 0L
        private var packets = 0
        private var bytes = 0L
        private var chunks = 0
        private var declared = 0
        private var lastArrival = 0L
        private var maxGapMs = 0L

        fun onPacket(now: Long, size: Int, chunkCount: Int, declaredCount: Int) {
            if (windowStart == 0L) windowStart = now
            if (lastArrival != 0L) maxGapMs = maxOf(maxGapMs, (now - lastArrival) / 1_000_000)
            lastArrival = now
            packets++
            bytes += size
            chunks += chunkCount
            declared += declaredCount
        }

        fun report(now: Long, queue: JitterQueue, player: PcmPlayer?) {
            val elapsed = now - windowStart
            if (elapsed < REPORT_NS) return
            val s = queue.stats
            Log.d(
                TAG,
                "%.1f paq/s, %.0f KB/s, %.1f trozos/s (declarados %d), hueco máx %d ms | en cola %d ms, perdidos %d, descartados %d, subdesbordes %d (pista %d)"
                    .format(
                        packets * 1e9 / elapsed, bytes / 1024.0 * 1e9 / elapsed, chunks * 1e9 / elapsed, declared, maxGapMs,
                        queue.queuedMs, s.lost, s.dropped, s.underruns, player?.underruns ?: 0,
                    ),
            )
            windowStart = now
            packets = 0; bytes = 0; chunks = 0; declared = 0; maxGapMs = 0
        }
    }

    private companion object {
        const val TAG = "URAudio"

        /** El complemento manda un latido cada segundo: más de 4 s sin nada es que el audio se ha perdido. */
        const val READ_TIMEOUT_MS = 4_000
        /**
         * Lo que se junta antes de empezar a sonar y tras un corte, y lo más que se deja acumular. El audio llega a
         * rachas de 2-3 trozos con huecos de hasta ~130 ms, así que con menos de ~100 ms de margen se corta; y todo
         * lo que pase de MAX se tira, porque el retraso acumulado no se recupera solo.
         */
        const val PREBUFFER_MS = 80
        const val MAX_QUEUE_MS = 140
        const val REPORT_NS = 5_000_000_000L

        /** Lo que se espera al capturador del PC desde que se le pide arrancar hasta que anuncia el formato. */
        const val FORMAT_WAIT_NS = 8_000_000_000L
    }
}
