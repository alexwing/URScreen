package com.alexwing.urscreen.clipboard

import android.util.Log
import com.alexwing.urscreen.net.UrAuthException
import com.alexwing.urscreen.net.UrConnection
import com.alexwing.urscreen.net.UrSession
import com.alexwing.urscreen.protocol.UrMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

/** Lo que ve la interfaz de la sincronización del portapapeles. */
sealed interface ClipboardState {
    data object Off : ClipboardState
    data object Starting : ClipboardState
    data object On : ClipboardState

    /** No se pudo (o se dejó de poder) sincronizar; [reason] se le enseña al usuario. */
    data class Unavailable(val reason: String) : ClipboardState
}

/**
 * Pasa el portapapeles entre el dispositivo y el PC usando el complemento `URScreen.Clipboard`. Usa una conexión
 * propia con otro identificador de dispositivo (la de los fotogramas tiene un único lector y el servidor trata cada
 * identificador como una sesión distinta), igual que el audio. El protocolo está en `server/URScreenClipboard/PROTOCOLO.md`.
 *
 * [onState], [onReceived] y [onNotice] se llaman desde un hilo de fondo.
 */
class ClipboardSync(
    private val host: String,
    private val port: Int,
    private val deviceId: String,
    private val password: String,
    private val username: String?,
    private val scope: CoroutineScope,
    private val maxMb: Int = ClipLimits.DEFAULT_MAX_MB,
    private val onState: (ClipboardState) -> Unit,
    private val onReceived: (ClipItem) -> Unit,
    private val onSent: (ClipItem, Boolean) -> Unit,
    private val onNotice: (String) -> Unit,
) {
    private var job: Job? = null

    @Volatile
    private var connection: UrConnection? = null

    @Volatile
    private var stopped = false

    /** Lo último que hay que mandar al PC: si llega algo nuevo antes de empezar a mandar lo anterior, manda lo nuevo. */
    private val outbox = Channel<ClipItem>(Channel.CONFLATED)
    private val nextId = AtomicLong(1)

    fun start() {
        if (job?.isActive == true) return
        stopped = false
        onState(ClipboardState.Starting)
        job = scope.launch(Dispatchers.IO) { run() }
    }

    /** Para la sincronización. El socket se cierra desde aquí porque la lectura bloqueante no responde a la cancelación. */
    fun stop() {
        stopped = true
        val conn = connection
        val j = job
        outbox.close()
        scope.launch(Dispatchers.IO) {
            if (conn != null) runCatching { conn.send(UrMessages.clipStop(deviceId)) }
            conn?.close()
            j?.cancel()
        }
    }

    /** Manda [item] al PC (se pondrá en su portapapeles). Si todavía no está listo, queda a la espera. */
    fun send(item: ClipItem) {
        outbox.trySend(item)
    }

    private suspend fun run() {
        val conn = UrConnection(host, port, connectTimeoutMs = 5_000, readTimeoutMs = READ_TIMEOUT_MS)
        connection = conn
        var loaded = false
        var sender: Job? = null
        var pinger: Job? = null
        try {
            conn.open()
            // Sin el complemento el servidor apunta el error en su log y no contesta: aquí se sale por tiempo de espera.
            UrSession(conn, deviceId, password, username, UrMessages.CLIPBOARD_REMOTE).connect()
            loaded = true
            conn.send(UrMessages.clipStart(deviceId, ClipLimits.DEFAULT_CHUNK_KB, PER_TICK, maxMb))
            val startedAt = System.nanoTime()
            // El complemento no manda latidos (ver su remote.lua): es la app la que avisa cada segundo.
            pinger = scope.launch(Dispatchers.IO) { pingLoop(conn) }
            val assembler = ClipAssembler(maxMb * 1024L * 1024L)
            var ready = false
            while (scope.isActive && !stopped) {
                val packet = try {
                    conn.receive()
                } catch (e: SocketTimeoutException) {
                    // Hasta que el PC avisa de que está listo, un rato sin nada es normal; pasado el límite, es que no arranca.
                    if (!ready && System.nanoTime() - startedAt > READY_WAIT_NS) throw NotReadyException()
                    continue
                }
                if (!ready) {
                    if (UrMessages.isClipReady(packet)) {
                        ready = true
                        // Desde aquí el PC solo manda cuando hay algo copiado: esperar sin límite es lo normal.
                        conn.setReadTimeout(0)
                        sender = scope.launch(Dispatchers.IO) { sendLoop(conn) }
                        onState(ClipboardState.On)
                    } else if (System.nanoTime() - startedAt > READY_WAIT_NS) {
                        throw NotReadyException()
                    }
                    continue
                }
                val head = UrMessages.parseClipHead(packet)
                val event = if (head != null) assembler.onHead(head)
                else UrMessages.parseClipChunk(packet)?.let { assembler.onChunk(it.id, it.index, it.data) }
                when (event) {
                    is ClipEvent.Item -> {
                        Log.i(TAG, "recibido ${event.item.kind.wire}, ${event.item.bytes.size} bytes, ${event.item.hash.take(8)}")
                        onReceived(event.item)
                    }
                    is ClipEvent.Skipped -> skippedNotice(event)?.let(onNotice)
                    is ClipEvent.Corrupt -> {
                        Log.w(TAG, "elemento ${event.id} descartado: ${event.why}")
                        onNotice("Lo que se copió en el PC llegó incompleto y se descartó.")
                    }
                    null -> {}
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!stopped) {
                Log.w(TAG, "portapapeles detenido: $e")
                onState(ClipboardState.Unavailable(describe(e, loaded)))
            }
        } finally {
            sender?.cancel()
            pinger?.cancel()
            conn.close()
            connection = null
            if (stopped) onState(ClipboardState.Off)
        }
    }

    /**
     * Avisa al complemento cada segundo de que la app sigue ahí. Si un aviso no sale, la conexión está muerta: se cierra
     * para que el bucle de recepción, que espera sin límite, se entere y lo diga.
     */
    private suspend fun pingLoop(conn: UrConnection) {
        while (true) {
            delay(PING_MS)
            try {
                conn.send(UrMessages.clipPing(deviceId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "no se pudo avisar al PC: $e")
                conn.close()
                return
            }
        }
    }

    /** Manda los elementos de la bandeja de salida, de uno en uno y trozo a trozo, por la misma conexión que lee el bucle de recepción. */
    private suspend fun sendLoop(conn: UrConnection) {
        for (item in outbox) {
            val id = nextId.getAndIncrement()
            val chunks = ClipChunker.split(item.bytes, ClipLimits.DEFAULT_CHUNK_KB)
            Log.i(TAG, "enviando ${item.kind.wire}, ${item.bytes.size} bytes, ${chunks.size} trozos, ${item.hash.take(8)}")
            try {
                for ((i, data) in chunks.withIndex()) {
                    conn.send(UrMessages.clipPut(deviceId, id, item.kind.wire, i, chunks.size, item.hash, data))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Si la conexión se rompe, el bucle de recepción lo notará y lo dirá.
                Log.w(TAG, "no se pudo mandar al PC: $e")
                onSent(item, false)
                return
            }
            onSent(item, true)
        }
    }

    private fun skippedNotice(e: ClipEvent.Skipped): String? = when (e.reason) {
        "empty" -> null
        "toolarge" -> "Lo que se copió en el PC (${megabytes(e.bytes)}) es demasiado grande: el tope es $maxMb MB."
        else -> "No se pudo leer lo que se copió en el PC."
    }

    private fun describe(e: Exception, loaded: Boolean): String = when {
        e is UrAuthException -> "El servidor no aceptó la conexión del portapapeles: ${e.message}"
        e is SocketTimeoutException && !loaded ->
            "Este PC no tiene el complemento de portapapeles de UR Screen. Instálalo (carpeta server/URScreenClipboard " +
                "del proyecto) y reinicia el servidor de Unified Remote."
        e is NotReadyException ->
            "El PC no pudo abrir su portapapeles. Comprueba que el complemento está bien instalado."
        e is SocketTimeoutException -> "El PC dejó de responder: se paró la sincronización del portapapeles."
        else -> "Se cortó la sincronización del portapapeles: ${e.message ?: e.javaClass.simpleName}"
    }

    private class NotReadyException : Exception()

    private companion object {
        const val TAG = "URClip"

        /** Espera máxima por una respuesta mientras se carga el remote y se arranca el programa auxiliar del PC. */
        const val READ_TIMEOUT_MS = 4_000

        /** Cada cuánto se avisa al complemento de que la app sigue ahí (él espera como mucho 6 s). */
        const val PING_MS = 1_000L

        /** Trozos que el complemento manda cada 30 ms al app. */
        const val PER_TICK = 2

        /** Lo que se espera al programa auxiliar del PC desde que se le pide arrancar hasta que avisa de que está listo. */
        const val READY_WAIT_NS = 8_000_000_000L

        fun megabytes(bytes: Long): String = "%.1f MB".format(bytes / 1048576.0)
    }
}
