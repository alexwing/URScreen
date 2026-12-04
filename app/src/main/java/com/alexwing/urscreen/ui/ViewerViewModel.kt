package com.alexwing.urscreen.ui

import android.app.Application
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alexwing.urscreen.audio.AudioState
import com.alexwing.urscreen.audio.AudioStreamer
import com.alexwing.urscreen.clipboard.ApplyResult
import com.alexwing.urscreen.clipboard.ClipHash
import com.alexwing.urscreen.clipboard.ClipItem
import com.alexwing.urscreen.clipboard.ClipKind
import com.alexwing.urscreen.clipboard.ClipLimits
import com.alexwing.urscreen.clipboard.ClipRead
import com.alexwing.urscreen.clipboard.ClipboardState
import com.alexwing.urscreen.clipboard.ClipboardSync
import com.alexwing.urscreen.clipboard.DeviceClipboard
import com.alexwing.urscreen.net.UrAuthException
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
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

    /** La conexión se cortó (p. ej. Android la cortó con la app en segundo plano) y se está recuperando: se sigue enseñando el escritorio. */
    data class Reconnecting(val serverName: String) : ConnectionState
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

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle).also { flow ->
        // Solo el nombre del estado (nada del servidor ni de la pantalla): para ver en el log qué pasó con la conexión.
        viewModelScope.launch { flow.collect { Log.i("URView", "estado: ${it::class.simpleName}") } }
    }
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

    private val deviceClipboard = DeviceClipboard(app)

    private val _clipboard = MutableStateFlow<ClipboardState>(ClipboardState.Off)

    /** Estado de la sincronización del portapapeles con el PC: apagada, arrancando, activa, o no disponible con su motivo. */
    val clipboard: StateFlow<ClipboardState> = _clipboard

    private val _clipboardNotices = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Avisos de la sincronización del portapapeles para enseñar al usuario (algo recibido, algo que no se pudo copiar). */
    val clipboardNotices: SharedFlow<String> = _clipboardNotices

    /** El usuario la quiere encendida: se recuerda entre ejecuciones y se reactiva sola al conectar y al volver a la app. */
    private var clipboardWanted = prefs.getBoolean("clipboard_sync", false)

    private var clipSync: ClipboardSync? = null
    private var clipGeneration = 0

    /** Marca temporal del portapapeles del dispositivo la última vez que se miró (o que se escribió desde el PC). */
    private var lastDeviceStamp = 0L

    /** Hash de lo último que se mandó al PC y de lo último que llegó de él: sirven para no repetir ni devolver el eco. */
    private var lastSentHash: String? = null
    private var lastAppliedHash: String? = null

    /** Se pidió mirar el portapapeles del dispositivo antes de que la sincronización (o la ventana) estuviera lista. */
    private var pendingDeviceSync = false

    /** La ventana de la app tiene el foco: solo entonces Android deja leer el portapapeles. */
    private var windowFocused = false

    /** Ficheros ya leídos (del selector) que esperan a que la sincronización esté lista para mandarse. */
    private var pendingOutgoing: ClipItem? = null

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
        _autoConnecting.value = true
        connect(host, lastPort, savedPassword, lastUser)
    }

    private val deviceId: String = prefs.getString("device", null) ?: newDeviceId().also {
        prefs.edit().putString("device", it).apply()
    }

    /** Identificador de la conexión del audio: el del dispositivo con la última cifra cambiada, para que el servidor las trate como sesiones distintas. */
    private val audioDeviceId: String =
        deviceId.dropLast(1) + Character.forDigit(Character.digit(deviceId.last(), 16) xor 1, 16)

    /** Igual para el portapapeles, con otra cifra distinta de la del audio. */
    private val clipboardDeviceId: String =
        deviceId.dropLast(1) + Character.forDigit(Character.digit(deviceId.last(), 16) xor 2, 16)

    private var job: Job? = null
    private var connection: UrConnection? = null
    private var session: UrSession? = null
    private var closedByUser = false

    /** La conexión estaba establecida y se cortó sin que el usuario saliera. Solo se toca desde el hilo principal. */
    private var connectionLost = false

    /** Nombre del servidor de la última conexión establecida: es lo que se sigue enseñando mientras se reconecta. */
    private var lastServerName = ""

    /** Pantalla que se quiere ver y que hasta el primer fotograma no se sabe si existe (ver el comentario en [connect]). */
    private var pendingMonitor: Int? = null

    private val _autoConnecting = MutableStateFlow(false)

    /** Se está probando la conexión guardada al abrir la app: la pantalla enseña «Conectando…» y no el formulario. */
    val autoConnecting: StateFlow<Boolean> = _autoConnecting
    private var foreground = true
    private var foregroundAt = 0L
    private var backgroundAt = 0L

    /** Reintentos automáticos que quedan tras la última vuelta a primer plano. */
    private var reconnectBudget = RECONNECT_ATTEMPTS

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
    fun connect(host: String, port: Int, password: String = "", username: String = "", reconnect: Boolean = false) {
        if (job?.isActive == true) return
        closedByUser = false
        lastHost = host
        lastPort = port
        lastUser = username
        if (reconnect) {
            // Reconexión tras un corte: se sigue en el mismo escritorio, con la última imagen y la misma pantalla.
            _state.value = ConnectionState.Reconnecting(lastServerName)
        } else {
            _state.value = ConnectionState.Connecting
            _frame.value = null
            // Con el mismo PC se vuelve a la pantalla que se estaba viendo (también tras salir de la app).
            _monitor.value = if (host == prefs.getString("monitor_host", null)) prefs.getInt("monitor_index", 0) else 0
            _monitorCount.value = 1
        }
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
                // La pantalla que se estaba viendo puede no existir ya (otro PC, o menos monitores): se vuelve a la primera.
                val monitors = s.monitorCount.value
                Log.i("URView", "monitores al conectar: $monitors, pantalla ${_monitor.value}")
                pendingMonitor = null
                if (monitors != null) {
                    if (_monitor.value >= monitors) _monitor.value = 0
                } else if (_monitor.value != 0) {
                    // Aún no se sabe cuántos monitores hay y el servidor no contesta a un índice que no existe: se pide la
                    // pantalla 0 y, cuando llega su primer fotograma (con el número de monitores), se pasa a la que se quería.
                    pendingMonitor = _monitor.value
                    _monitor.value = 0
                }
                lastServerName = s.serverName ?: host
                _state.value = ConnectionState.Connected(lastServerName)
                _autoConnecting.value = false
                connectionLost = false
                if (clipboardWanted) startClipboard()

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
                _autoConnecting.value = false
                // Una conexión que estaba establecida (o que ya se está reintentando) y se corta no manda al formulario:
                // Android corta la red de las apps en segundo plano, y lo que se espera es volver al mismo escritorio.
                // Un fallo de credenciales sí es de verdad.
                val wasEstablished = _state.value is ConnectionState.Connected || _state.value is ConnectionState.Reconnecting
                val retryable = wasEstablished && !closedByUser && e !is UrUserRequiredException && e !is UrAuthException
                val stuck = held.isNotEmpty() || staleHeld.isNotEmpty() || buttons.anyStuck
                val reconnecting = retryable && (!foreground || reconnectBudget > 0)
                _state.value = when {
                    closedByUser -> ConnectionState.Idle
                    reconnecting -> ConnectionState.Reconnecting(lastServerName)
                    else -> ConnectionState.Failed(
                        (e.message ?: e.javaClass.simpleName) +
                            if (stuck) "\nHabía teclas o botones del ratón pulsados en el PC: se soltarán al reconectar." else "",
                    )
                }
                if (reconnecting) {
                    connectionLost = true
                    // En primer plano se reintenta enseguida; en segundo plano, al volver (setForeground).
                    if (foreground) {
                        viewModelScope.launch {
                            delay(RECONNECT_DELAY_MS)
                            reconnectIfLost()
                        }
                    }
                } else {
                    connectionLost = false
                }
            } finally {
                stopAudio()
                stopClipboard()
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
            val wanted = pendingMonitor
            if (wanted != null) {
                pendingMonitor = null
                if (wanted in 1 until _monitorCount.value) {
                    // Este fotograma era solo para saber cuántos monitores hay: la pantalla que se quería es otra.
                    _monitor.value = wanted
                    moveThrottle.reset()
                    return@collect
                }
            }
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
        prefs.edit().putString("monitor_host", lastHost).putInt("monitor_index", index).apply()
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
        this.foreground = foreground
        if (foreground) {
            foregroundAt = SystemClock.elapsedRealtime()
            reconnectBudget = RECONNECT_ATTEMPTS
            reconnectIfLost()
        }
        session?.setPaused(!foreground)
        if (!foreground) stopAudio() // sin la app delante Android puede cortar la red en cualquier momento: mejor apagarlo
        // Lo mismo con el portapapeles: se para con la red todavía viva, para que el complemento del PC cierre su sesión
        // él solo y no se encuentre con una conexión muerta. Al volver se reactiva (si el usuario lo tenía encendido).
        if (!foreground) {
            backgroundAt = SystemClock.elapsedRealtime()
            stopClipboard()
        }
        if (foreground && clipboardWanted && _clipboard.value.let { it is ClipboardState.Off || it is ClipboardState.Unavailable }) {
            if (SystemClock.elapsedRealtime() - backgroundAt < STALE_AFTER_MS) {
                startClipboard()
            } else {
                // Tras un buen rato fuera, la conexión principal suele estar muerta (Android la corta) y se va a reconectar
                // sola en un momento: abrir ya la del portapapeles solo dejaría una sesión huérfana en el PC.
                viewModelScope.launch {
                    delay(STALE_GRACE_MS)
                    if (clipboardWanted && this@ViewerViewModel.foreground &&
                        _state.value is ConnectionState.Connected && _clipboard.value is ClipboardState.Off
                    ) {
                        startClipboard()
                    }
                }
            }
        }
    }

    /** Reconecta una vez, con lo mismo que la última conexión, si se perdió estando establecida y no fue el usuario quien salió. */
    private fun reconnectIfLost() {
        val e = endpoint ?: return
        if (!connectionLost || closedByUser || !foreground || reconnectBudget <= 0) return
        if (_state.value !is ConnectionState.Reconnecting || job?.isActive == true) return
        reconnectBudget--
        connect(e.host, e.port, e.password, e.username.orEmpty(), reconnect = true)
    }

    /** Enciende la sincronización del portapapeles si está apagada o falló, y la apaga si está activa o arrancando. */
    fun toggleClipboard() {
        if (_clipboard.value is ClipboardState.Starting || _clipboard.value is ClipboardState.On) {
            clipboardWanted = false
            prefs.edit().putBoolean("clipboard_sync", false).apply()
            stopClipboard()
        } else {
            clipboardWanted = true
            prefs.edit().putBoolean("clipboard_sync", true).apply()
            pendingDeviceSync = true
            startClipboard()
        }
    }

    private fun startClipboard() {
        val e = endpoint ?: return
        if (_state.value !is ConnectionState.Connected) return
        clipSync?.stop()
        val generation = ++clipGeneration
        val sync = ClipboardSync(
            e.host, e.port, clipboardDeviceId, e.password, e.username, viewModelScope,
            onState = { state ->
                if (generation == clipGeneration) {
                    _clipboard.value = state
                    if (state is ClipboardState.On) {
                        viewModelScope.launch {
                            pendingOutgoing?.let { item ->
                                pendingOutgoing = null
                                announceSending(item)
                                clipSync?.send(item)
                            }
                            if (pendingDeviceSync) syncFromDevice()
                        }
                    }
                }
            },
            onReceived = { item -> if (generation == clipGeneration) viewModelScope.launch { applyFromPc(item) } },
            onSent = { item, ok ->
                if (generation == clipGeneration) viewModelScope.launch {
                    if (ok) {
                        lastSentHash = item.hash
                        if (item.kind != ClipKind.TEXT) {
                            val what = if (item.kind == ClipKind.IMAGE) "Imagen" else "Archivos"
                            _clipboardNotices.tryEmit("$what mandados al PC (${formatSize(item.bytes.size.toLong())}): pégalos allí.")
                        }
                    } else {
                        // No llegó: se vuelve a mirar el portapapeles en cuanto haya conexión.
                        lastDeviceStamp = 0L
                        pendingDeviceSync = true
                    }
                }
            },
            onNotice = { text -> if (generation == clipGeneration) _clipboardNotices.tryEmit(text) },
        )
        clipSync = sync
        // Al volver a estar lista hay que mirar lo que se haya copiado en el dispositivo mientras tanto.
        pendingDeviceSync = true
        _clipboard.value = ClipboardState.Starting
        sync.start()
    }

    private fun stopClipboard() {
        clipGeneration++
        clipSync?.stop()
        clipSync = null
        pendingDeviceSync = false
        _clipboard.value = ClipboardState.Off
    }

    /**
     * La ventana de la app gana o pierde el foco. Android 10+ solo deja leer el portapapeles a la ventana que lo tiene, así
     * que al ganarlo es cuando se mira lo copiado en otra app y se manda al PC.
     */
    fun onWindowFocus(focused: Boolean) {
        windowFocused = focused
        if (focused) syncFromDevice()
    }

    /** Manda al PC lo copiado en el dispositivo si es nuevo (y reciente). Si ahora no se puede mirar, queda pendiente. */
    private fun syncFromDevice() {
        if (!clipboardWanted) return
        val sync = clipSync
        if (sync == null || _clipboard.value !is ClipboardState.On || !windowFocused) {
            pendingDeviceSync = true
            return
        }
        pendingDeviceSync = false
        val stamp = deviceClipboard.stamp()
        if (stamp != 0L && stamp == lastDeviceStamp) return
        lastDeviceStamp = stamp
        if (stamp != 0L && System.currentTimeMillis() - stamp > DEVICE_CLIP_MAX_AGE_MS) return
        val generation = clipGeneration
        viewModelScope.launch {
            // Leer imágenes y ficheros es E/S (y puede tardar): fuera del hilo principal.
            val read = withContext(Dispatchers.IO) { deviceClipboard.read(CLIP_MAX_BYTES) }
            if (generation != clipGeneration) return@launch
            when (read) {
                is ClipRead.Found -> {
                    val hash = read.item.hash
                    // Sin marca temporal no se sabe si es nuevo: se compara con lo último que llegó del PC o se mandó.
                    if (hash == lastSentHash || (stamp == 0L && hash == lastAppliedHash)) return@launch
                    announceSending(read.item)
                    sync.send(read.item)
                }
                is ClipRead.TooLarge -> _clipboardNotices.tryEmit(tooLargeNotice(read.bytes))
                ClipRead.Nothing -> {}
            }
        }
    }

    /**
     * Manda al PC los ficheros elegidos con el selector (se quedan en su portapapeles, listos para pegar en el Explorador).
     * Hace falta la sincronización activa: es el mismo canal.
     */
    fun sendFiles(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        if (!clipboardWanted) {
            _clipboardNotices.tryEmit("Activa antes la sincronización del portapapeles (el icono de la tablilla) para mandar archivos al PC.")
            return
        }
        viewModelScope.launch {
            // Se lee ya, mientras los permisos del selector siguen vigentes; el selector saca a la app de primer plano y
            // la sincronización puede estar reconectándose, así que el envío espera a que esté lista.
            val read = withContext(Dispatchers.IO) { deviceClipboard.readUris(uris, CLIP_MAX_BYTES) }
            when (read) {
                is ClipRead.Found -> {
                    val sync = clipSync
                    if (sync != null && _clipboard.value is ClipboardState.On) {
                        announceSending(read.item)
                        sync.send(read.item)
                    } else {
                        pendingOutgoing = read.item
                    }
                }
                is ClipRead.TooLarge -> _clipboardNotices.tryEmit(tooLargeNotice(read.bytes))
                ClipRead.Nothing -> _clipboardNotices.tryEmit("No se pudo leer lo que se eligió.")
            }
        }
    }

    private fun tooLargeNotice(bytes: Long) =
        "Lo copiado en el dispositivo (${formatSize(bytes)}) es demasiado grande para mandarlo al PC: el tope es " +
            "${ClipLimits.DEFAULT_MAX_MB} MB (1 MB si es texto)."

    private fun announceSending(item: ClipItem) {
        if (item.bytes.size >= BIG_TRANSFER_BYTES) {
            _clipboardNotices.tryEmit("Mandando al PC (${formatSize(item.bytes.size.toLong())})…")
        }
    }

    private fun applyFromPc(item: ClipItem) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { deviceClipboard.apply(item) }
            when (result) {
                is ApplyResult.Done -> result.notice?.let { _clipboardNotices.tryEmit(it) }
                ApplyResult.Unsupported, ApplyResult.Failed -> {
                    _clipboardNotices.tryEmit("Lo que se copió en el PC no se puede pasar a este dispositivo.")
                    return@launch
                }
            }
            lastDeviceStamp = deviceClipboard.stamp()
            lastSentHash = null // algo nuevo manda: lo que se copie después aquí, aunque sea igual a lo anterior, hay que mandarlo
            lastAppliedHash = ClipHash.sha256Hex(
                if (item.kind == ClipKind.TEXT) DeviceClipboard.normalizeText(item.bytes) else item.bytes,
            )
        }
    }

    private fun formatSize(bytes: Long): String =
        if (bytes >= 1_048_576) String.format(Locale.getDefault(), "%.1f MB", bytes / 1_048_576.0)
        else String.format(Locale.getDefault(), "%d KB", maxOf(1L, bytes / 1024))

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
        connectionLost = false
        // Reconectando no hay conexión que cerrar: solo se deja de reintentar y se vuelve al formulario.
        if (_state.value is ConnectionState.Reconnecting && job?.isActive != true) _state.value = ConnectionState.Idle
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
        clipSync?.stop()
        connection?.close()
        job?.cancel()
    }

    private companion object {
        /** Intentos de reconexión automática tras cada vuelta a primer plano (la red puede tardar un momento en volver). */
        const val RECONNECT_ATTEMPTS = 3

        /** Espera entre un intento fallido de reconexión y el siguiente. */
        const val RECONNECT_DELAY_MS = 1_200L

        /** Pasado este tiempo en segundo plano se da por hecho que Android ha cortado la conexión principal. */
        const val STALE_AFTER_MS = 5_000L

        /** Lo que se espera a ver si la conexión principal se reconecta antes de abrir la del portapapeles. */
        const val STALE_GRACE_MS = 1_800L

        /** Tope de tamaño de imágenes y ficheros (en bytes) que se mandan al PC; el mismo que se le pide al complemento. */
        const val CLIP_MAX_BYTES = ClipLimits.DEFAULT_MAX_MB * 1024L * 1024L

        /** Desde este tamaño se avisa de que se está mandando algo. */
        const val BIG_TRANSFER_BYTES = 2 * 1024 * 1024

        /** Lo copiado en el dispositivo hace más que esto no se manda al PC al volver a la app: ya no es «lo que acabo de copiar». */
        const val DEVICE_CLIP_MAX_AGE_MS = 5 * 60_000L
    }

    private fun newDeviceId(): String =
        "android-" + Random.nextBytes(8).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
}
