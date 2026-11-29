package com.alexwing.urscreen.ui

import android.app.Application
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alexwing.urscreen.audio.AudioState
import com.alexwing.urscreen.audio.AudioStreamer
import com.alexwing.urscreen.net.UrConnection
import com.alexwing.urscreen.net.UrSession
import com.alexwing.urscreen.net.UrUserRequiredException
import com.alexwing.urscreen.protocol.UrObject
import com.alexwing.urscreen.security.credentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale
import kotlin.random.Random

sealed interface ConnectionState {
    data object Idle : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(val serverName: String) : ConnectionState
    data class Failed(val message: String) : ConnectionState
}

/** Fotograma ya decodificado, con lo necesario para convertir un toque en coordenadas del escritorio. */
class ScreenFrame(
    val image: ImageBitmap,
    val originX: Int,
    val originY: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
)

data class Stats(
    val fps: Float = 0f,
    val kbPerFrame: Int = 0,
    /** Tiempo de servicio de un fotograma: pedirlo, capturarlo y recibirlo entero. */
    val roundTripMs: Long = 0,
    /** Tiempo medio de decodificar el JPEG en el móvil. */
    val decodeMs: Long = 0,
)

class ViewerViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("urscreen", 0)

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state

    private val _frame = MutableStateFlow<ScreenFrame?>(null)
    val frame: StateFlow<ScreenFrame?> = _frame

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats

    private val _monitor = MutableStateFlow(0)

    /** Monitor que se está viendo (empieza en 0). */
    val monitor: StateFlow<Int> = _monitor

    private val _monitorCount = MutableStateFlow(1)

    /** Cuántos monitores tiene el PC, según el servidor. */
    val monitorCount: StateFlow<Int> = _monitorCount

    var lastHost: String
        get() = prefs.getString("host", "") ?: ""
        private set(value) = prefs.edit().putString("host", value).apply()

    var lastPort: Int
        get() = prefs.getInt("port", UrConnection.DEFAULT_PORT)
        private set(value) = prefs.edit().putInt("port", value).apply()

    var lastUser: String
        get() = prefs.getString("user", "") ?: ""
        private set(value) = prefs.edit().putString("user", value).apply()

    private val _needsUser = MutableStateFlow(false)

    /** El servidor pidió un nombre de usuario (modo «usuarios»): el formulario muestra ese campo. */
    val needsUser: StateFlow<Boolean> = _needsUser

    /** Contraseña guardada, cifrada con el Keystore del sistema. Sus métodos no lanzan. */
    private val credentials = credentialStore(app)

    /**
     * La contraseña recordada (vacía si no hay), para rellenar el formulario. Se actualiza al guardar una nueva: si no,
     * en la primera sesión tras instalar el formulario seguiría mostrando la que había al arrancar (ninguna) después
     * de «Salir» y habría que escribirla otra vez.
     */
    var savedPassword: String = credentials.loadPassword()
        private set

    private val _rememberFailed = MutableStateFlow(false)

    /** La contraseña aceptada por el servidor no se pudo guardar en este dispositivo (fallo del Keystore). */
    val rememberFailed: StateFlow<Boolean> = _rememberFailed

    private var autoConnectTried = false

    private val _audio = MutableStateFlow<AudioState>(AudioState.Off)

    /** Estado del audio del PC: apagado, arrancando, sonando, o no disponible con su motivo. */
    val audio: StateFlow<AudioState> = _audio

    private var audioStreamer: AudioStreamer? = null

    /** Cada arranque del audio lleva un número: lo que avise un streamer ya parado no debe pisar al nuevo. */
    private var audioGeneration = 0

    /** Con qué datos se abrió la conexión actual: el audio abre otra igual. Solo en memoria. */
    private class Endpoint(val host: String, val port: Int, val password: String, val username: String?)

    private var endpoint: Endpoint? = null

    /**
     * Ritmo de envío del ratón. El cursor de cada fotograma confirma los movimientos ya ejecutados, y con eso se
     * adapta a la velocidad del servidor. Solo se toca desde el hilo principal.
     */
    val moveThrottle = MoveThrottle(fastIntervalMs = 16, clock = SystemClock::uptimeMillis)

    /**
     * Al abrir la app, prueba la conexión con lo guardado (dirección, puerto, usuario y contraseña). Si es correcta se
     * entra directamente al escritorio; si falla se queda el formulario, ya relleno, con el motivo. Solo se intenta
     * una vez por arranque: tras «Salir» no se vuelve a conectar solo.
     */
    fun autoConnect() {
        if (autoConnectTried) return
        autoConnectTried = true
        val host = lastHost
        if (host.isEmpty() || _state.value !is ConnectionState.Idle) return
        connect(host, lastPort, savedPassword, lastUser)
    }

    private val deviceId: String = prefs.getString("device", null) ?: newDeviceId().also {
        prefs.edit().putString("device", it).apply()
    }

    /** Identificador de la conexión del audio: el del dispositivo con la última cifra cambiada, para que el servidor las trate como sesiones distintas. */
    private val audioDeviceId: String =
        deviceId.dropLast(1) + Character.forDigit(Character.digit(deviceId.last(), 16) xor 1, 16)

    private var job: Job? = null
    private var connection: UrConnection? = null
    private var session: UrSession? = null
    private var closedByUser = false

    /** Cola única de salida: la entrada (clics, teclas, rueda) sale por aquí, en orden y sin intercalarse. */
    private var input: Channel<List<UrObject>>? = null

    /** Teclas que este cliente ha dejado pulsadas en el PC, para soltarlas al salir. Solo se toca desde el hilo principal. */
    private val held = LinkedHashSet<String>()

    /**
     * Teclas que pudieron quedar pulsadas en el PC al perderse la conexión: el servidor no las suelta al cortarse el
     * enlace y siguen repitiéndose hasta que otra conexión manda `KeyUp`. Se sueltan en cuanto se vuelve a conectar.
     */
    private val staleHeld = LinkedHashSet<String>()

    /** Botones del ratón que este cliente ha dejado pulsados en el PC; mismo trato que las teclas ([held], [staleHeld]). */
    private val buttons = HeldButtons()

    /**
     * Conecta. La contraseña no se guarda en el móvil; el usuario solo se usa si el servidor trabaja con usuarios
     * (en ese caso [needsUser] pasa a `true` y el formulario lo pide).
     */
    fun connect(host: String, port: Int, password: String = "", username: String = "") {
        if (job?.isActive == true) return
        closedByUser = false
        lastHost = host
        lastPort = port
        lastUser = username
        _state.value = ConnectionState.Connecting
        _frame.value = null
        _monitor.value = 0
        _monitorCount.value = 1
        endpoint = Endpoint(host, port, password, username.trim().ifEmpty { null })

        job = viewModelScope.launch {
            val conn = UrConnection(host, port)
            connection = conn
            try {
                conn.open()
                val s = UrSession(conn, deviceId, password, username.trim().ifEmpty { null })
                s.connect()
                _needsUser.value = false
                // Solo se recuerda una contraseña que el servidor ha aceptado. Se relee para comprobar que se puede
                // recuperar: hay Keystores que cifran pero no descifran, y el usuario lo notaría al día siguiente.
                credentials.savePassword(password)
                savedPassword = credentials.loadPassword()
                _rememberFailed.value = password.isNotEmpty() && savedPassword != password
                session = s
                cursorAt = null // sesión nueva: no se sabe dónde está el cursor del PC
                moveThrottle.reset()
                val stale = staleHeld.map { s.keyUpPacket(it) } + buttons.staleButtons.map { s.mouseUpPacket(it) }
                if (stale.isNotEmpty()) {
                    s.sendAll(stale)
                    staleHeld.clear()
                    buttons.clearStale()
                }
                _state.value = ConnectionState.Connected(s.serverName ?: host)

                coroutineScope {
                    val sender = Channel<List<UrObject>>(Channel.UNLIMITED)
                    input = sender
                    // Un fallo de envío corta la conexión entera: es lo que se quiere, el bucle de fotogramas también va a fallar.
                    launch { for (batch in sender) s.sendAll(batch) }
                    collectFrames(s)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is UrUserRequiredException) _needsUser.value = true
                val stuck = held.isNotEmpty() || staleHeld.isNotEmpty() || buttons.anyStuck
                _state.value = if (closedByUser) ConnectionState.Idle
                else ConnectionState.Failed(
                    (e.message ?: e.javaClass.simpleName) +
                        if (stuck) "\nHabía teclas o botones del ratón pulsados en el PC: se soltarán al reconectar." else "",
                )
            } finally {
                stopAudio()
                if (!closedByUser) staleHeld += held // el servidor no las suelta solo
                if (closedByUser) buttons.releaseAll() else buttons.connectionLost()
                input?.close()
                input = null
                held.clear()
                conn.close()
                connection = null
                session = null
                if (_state.value is ConnectionState.Connected || closedByUser) _state.value = ConnectionState.Idle
            }
        }
    }

    private suspend fun collectFrames(s: UrSession) {
        var windowStart = System.nanoTime()
        var framesInWindow = 0
        var bytesInWindow = 0L
        var decodeNanosInWindow = 0L
        s.frames(monitor = { _monitor.value }).collect { timed ->
            if (timed.monitor != _monitor.value) return@collect // llegó tarde, tras cambiar de pantalla
            val cx = timed.frame.cursorX
            val cy = timed.frame.cursorY
            if (cx != null && cy != null) moveThrottle.onCursor(cx, cy) // antes de decodificar: no depende de la imagen
            val jpeg = timed.frame.jpeg
            val decodeStart = System.nanoTime()
            val bitmap = withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            } ?: return@collect
            decodeNanosInWindow += System.nanoTime() - decodeStart
            if (timed.monitor != _monitor.value) return@collect
            _monitorCount.value = s.monitorCount.value ?: 1
            _frame.value = ScreenFrame(
                bitmap.asImageBitmap(),
                timed.frame.x, timed.frame.y, timed.frame.width, timed.frame.height,
            )
            framesInWindow++
            bytesInWindow += jpeg.size
            val elapsed = System.nanoTime() - windowStart
            if (elapsed >= 1_000_000_000L) {
                _stats.value = Stats(
                    fps = framesInWindow * 1e9f / elapsed,
                    kbPerFrame = (bytesInWindow / framesInWindow / 1024).toInt(),
                    roundTripMs = timed.roundTripMs,
                    decodeMs = decodeNanosInWindow / framesInWindow / 1_000_000,
                )
                windowStart = System.nanoTime()
                framesInWindow = 0
                bytesInWindow = 0
                decodeNanosInWindow = 0
            }
        }
    }

    /** Cambia de monitor. El índice debe estar entre 0 y [monitorCount] - 1: el servidor no contesta a los demás. */
    fun selectMonitor(index: Int) {
        if (index == _monitor.value || index !in 0 until _monitorCount.value) return
        _monitor.value = index
        _frame.value = null
        moveThrottle.reset() // los MoveTo enviados eran de otro monitor: su cursor no coincidiría
    }

    private fun enqueue(build: (UrSession) -> List<UrObject>) {
        val s = session ?: return
        val packets = build(s)
        if (packets.isEmpty()) return // p. ej. un movimiento que no cambia la posición
        s.noteActivity() // el escritorio va a cambiar: fotogramas a ritmo máximo
        input?.trySend(packets)
    }

    /**
     * Primer plano o no. En segundo plano no se piden fotogramas: cada uno le cuesta al servidor un objeto gráfico que
     * no libera, y nadie los está viendo.
     */
    fun setForeground(foreground: Boolean) {
        session?.setPaused(!foreground)
        if (!foreground) stopAudio() // sin la app delante Android puede cortar la red en cualquier momento: mejor apagarlo
    }

    /** Enciende el audio si está apagado o falló, y lo apaga si está sonando o arrancando. */
    fun toggleAudio() {
        if (_audio.value is AudioState.Starting || _audio.value is AudioState.On) stopAudio() else startAudio()
    }

    private fun startAudio() {
        val e = endpoint ?: return
        if (_state.value !is ConnectionState.Connected) return
        audioStreamer?.stop()
        val generation = ++audioGeneration
        val streamer = AudioStreamer(
            e.host, e.port, audioDeviceId, e.password, e.username, viewModelScope,
        ) { state -> if (generation == audioGeneration) _audio.value = state }
        audioStreamer = streamer
        _audio.value = AudioState.Starting
        streamer.start()
    }

    private fun stopAudio() {
        audioGeneration++
        audioStreamer?.stop()
        audioStreamer = null
        _audio.value = AudioState.Off
    }

    /** Clic izquierdo en (x, y), en píxeles del monitor que se está viendo. */
    fun tap(x: Int, y: Int) = enqueue { movePackets(it, x, y) + it.clickPacket("Left") }

    /** Mueve el cursor del PC a (x, y), en píxeles del monitor que se está viendo, sin hacer clic. */
    fun moveCursor(x: Int, y: Int) = enqueue { movePackets(it, x, y, onlyIfChanged = true) }

    /** Clic derecho en (x, y), en píxeles del monitor que se está viendo. */
    fun rightClick(x: Int, y: Int) = enqueue { movePackets(it, x, y) + it.clickPacket("Right") }

    private data class Spot(val x: Int, val y: Int, val monitor: Int)

    /** Dónde dejamos el cursor del PC la última vez, para no repetir un movimiento que no cambia nada. */
    private var cursorAt: Spot? = null

    /**
     * El movimiento a (x, y), o nada si el cursor ya está ahí y `onlyIfChanged`. Cada acción cuesta ~40 ms al servidor
     * (ver [MoveThrottle]): con el ratón parado, un clic o un giro de rueda no deben ir precedidos de otro `MoveTo`.
     */
    private fun movePackets(s: UrSession, x: Int, y: Int, onlyIfChanged: Boolean = false): List<UrObject> {
        val spot = Spot(x, y, _monitor.value)
        if (onlyIfChanged && cursorAt == spot) return emptyList()
        cursorAt = spot
        moveThrottle.recordSent(x, y)
        return listOf(s.moveToPacket(x, y, spot.monitor))
    }

    /** Rueda del ratón: pasos enteros, positivos hacia arriba (cada uno son 120 unidades de rueda). */
    fun scroll(notches: Int) {
        if (notches != 0) enqueue { listOf(it.scrollPacket(notches)) }
    }

    /** Pulsa [button] ("Left", "Right" o "Middle") en (x, y) y lo deja pulsado hasta [mouseUp]: así salen clic, doble clic y arrastre. */
    fun mouseDown(button: String, x: Int, y: Int) {
        if (buttons.down(button)) enqueue { movePackets(it, x, y, onlyIfChanged = true) + it.mouseDownPacket(button) }
    }

    /** Suelta [button] en (x, y), la posición final del arrastre. */
    fun mouseUp(button: String, x: Int, y: Int) {
        if (buttons.up(button)) enqueue { movePackets(it, x, y, onlyIfChanged = true) + it.mouseUpPacket(button) }
    }

    /** Suelta los botones del ratón que haya pulsados, donde esté el cursor del PC. */
    fun releaseMouseButtons() {
        val s = session
        val names = buttons.releaseAll()
        if (s == null || names.isEmpty()) return
        input?.trySend(names.map { s.mouseUpPacket(it) })
    }

    /** Pulsa una tecla y la deja pulsada hasta [keyUp]; Windows la repite sola mientras tanto. */
    fun keyDown(name: String) {
        if (held.add(name)) enqueue { listOf(it.keyDownPacket(name)) }
    }

    fun keyUp(name: String) {
        if (held.remove(name)) enqueue { listOf(it.keyUpPacket(name)) }
    }

    /** Suelta todas las teclas que haya pulsadas. */
    fun releaseAllKeys() {
        val s = session
        if (s == null || held.isEmpty()) {
            held.clear()
            return
        }
        val packets = held.map { s.keyUpPacket(it) }
        held.clear()
        input?.trySend(packets)
    }

    fun disconnect() {
        closedByUser = true
        val s = session
        val conn = connection
        val heldNames = held.toList()
        val buttonNames = buttons.releaseAll()
        val release = if (s != null) heldNames.map { s.keyUpPacket(it) } + buttonNames.map { s.mouseUpPacket(it) } else emptyList()
        held.clear()
        viewModelScope.launch {
            // Antes de cortar, se sueltan las teclas y los botones: si no, el PC las dejaría pulsadas.
            if (s != null && release.isNotEmpty()) {
                val sent = runCatching { withTimeout(1_000) { s.sendAll(release) } }
                if (sent.isFailure) {
                    staleHeld += heldNames
                    buttons.addStale(buttonNames)
                }
            }
            // La lectura bloqueante no responde a la cancelación: hay que cerrar el socket.
            conn?.close()
            job?.cancel()
        }
    }

    override fun onCleared() {
        audioStreamer?.stop()
        connection?.close()
        job?.cancel()
    }

    private fun newDeviceId(): String =
        "android-" + Random.nextBytes(8).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
}
