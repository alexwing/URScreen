package com.alexwing.urscreen.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alexwing.urscreen.audio.AudioState
import com.alexwing.urscreen.clipboard.ClipboardState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Cuánto hay que arrastrar los dedos para que la rueda avance un paso. */
private val ScrollPerNotch = 24.dp

/** Franja junto al borde en la que, al arrastrar con zoom, la vista se desplaza sola, y lo que avanza por paso. */
private val EdgePanMargin = 48.dp
private val EdgePanStep = 9.dp
private const val EDGE_PAN_MS = 16L

/** Zoom de la lupa la primera vez que se toca; después, el último que se usó. */
private const val DEFAULT_ZOOM = 2f


@Composable
fun ViewerScreen(vm: ViewerViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val autoConnecting by vm.autoConnecting.collectAsStateWithLifecycle()

    // Primer plano o no, desde aquí y no desde el visor: el visor solo existe con la conexión establecida, y la app
    // puede pasar a segundo plano (y Android cortarle la red) justo al abrirla, antes de que llegue a componerse.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.setForeground(true)
                Lifecycle.Event.ON_STOP -> vm.setForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Conectado y reconectando son el mismo escritorio: una sola llamada, para que el zoom, el teclado y la barra no se
    // pierdan en el cambio de uno a otro.
    val serverName = (state as? ConnectionState.Connected)?.serverName ?: (state as? ConnectionState.Reconnecting)?.serverName
    when {
        serverName != null -> ViewerContent(vm, serverName, reconnecting = state is ConnectionState.Reconnecting)
        // Al abrir la app con una conexión guardada no se enseña el formulario mientras se prueba.
        autoConnecting && state is ConnectionState.Connecting -> ConnectingScreen(vm.lastHost)
        else -> ConnectForm(vm, state)
    }
}

@Composable
private fun ConnectingScreen(host: String) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text("Conectando con $host…", color = Color.White.copy(alpha = 0.8f))
        }
    }
}

@Composable
private fun ConnectForm(vm: ViewerViewModel, state: ConnectionState) {
    var host by rememberSaveable { mutableStateOf(vm.lastHost) }
    var port by rememberSaveable { mutableStateOf(vm.lastPort.toString()) }
    // La contraseña no va en rememberSaveable: así no se copia en claro al estado guardado de la actividad.
    var password by remember { mutableStateOf(vm.savedPassword) }
    var user by rememberSaveable { mutableStateOf(vm.lastUser) }
    val needsUser by vm.needsUser.collectAsStateWithLifecycle()
    val connecting = state is ConnectionState.Connecting
    val canConnect = host.isNotEmpty() && !connecting
    val connect = { vm.connect(host, port.toIntOrNull() ?: 9800, password, user) }

    // En horizontal el alto es poco: la dirección y el puerto van en la misma fila, y el formulario se desplaza si
    // el teclado le quita sitio.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("UR Screen", style = MaterialTheme.typography.headlineMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it.trim() },
                label = { Text("Dirección del PC") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter(Char::isDigit).take(5) },
                label = { Text("Puerto") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(120.dp),
            )
        }
        if (needsUser) {
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text("Usuario") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
            )
        }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Contraseña (si el servidor la tiene)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (canConnect) connect() }),
            modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
        )
        Button(
            onClick = { connect() },
            enabled = canConnect,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (connecting) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (connecting) "Conectando..." else "Conectar")
        }
        if (state is ConnectionState.Failed) {
            Text(state.message, color = MaterialTheme.colorScheme.error)
        }
        val rememberFailed by vm.rememberFailed.collectAsStateWithLifecycle()
        if (rememberFailed) {
            Text(
                "Este dispositivo no ha podido guardar la contraseña de forma segura: habrá que escribirla en cada arranque.",
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ViewerContent(vm: ViewerViewModel, serverName: String, reconnecting: Boolean) {
    val frame by vm.frame.collectAsStateWithLifecycle()
    val stats by vm.stats.collectAsStateWithLifecycle()
    val monitor by vm.monitor.collectAsStateWithLifecycle()
    val monitorCount by vm.monitorCount.collectAsStateWithLifecycle()
    val audio by vm.audio.collectAsStateWithLifecycle()

    // Si el audio no se puede dar, se dice por qué; el icono queda tachado en rojo hasta que se reintente.
    val context = LocalContext.current
    LaunchedEffect(audio) {
        (audio as? AudioState.Unavailable)?.let { Toast.makeText(context, it.reason, Toast.LENGTH_LONG).show() }
    }

    // Igual con el portapapeles, y además se enseñan sus avisos (algo que no se pudo pasar, tope de tamaño...).
    val clipboard by vm.clipboard.collectAsStateWithLifecycle()
    LaunchedEffect(clipboard) {
        (clipboard as? ClipboardState.Unavailable)?.let { Toast.makeText(context, it.reason, Toast.LENGTH_LONG).show() }
    }
    LaunchedEffect(Unit) {
        vm.clipboardNotices.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    // Android solo deja leer el portapapeles a la ventana que tiene el foco: al recuperarlo, lo copiado fuera de la
    // app se manda al PC.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) { vm.onWindowFocus(windowFocused) }

    // Selector de ficheros para mandarlos al PC.
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.sendFiles(uris)
    }

    val frameRef = rememberUpdatedState(frame)
    val transformState = remember { mutableStateOf(ViewTransform()) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var keyboardOpen by rememberSaveable { mutableStateOf(false) }
    var keyboardOffset by remember { mutableStateOf(Offset(48f, 160f)) }
    var barOffset by remember { mutableStateOf(Offset.Zero) }
    val keyboard = remember(vm) { KeyboardController(vm) }
    val scrollStep = with(LocalDensity.current) { ScrollPerNotch.toPx() }
    val scrollAccumulator = remember(scrollStep) { ScrollAccumulator(scrollStep) }
    val mouseScope = rememberCoroutineScope()
    val moveThrottle = vm.moveThrottle
    val wheel = remember { WheelScroll() }
    val haptic = LocalHapticFeedback.current
    val edgeMargin = with(LocalDensity.current) { EdgePanMargin.toPx() }
    val edgeStep = with(LocalDensity.current) { EdgePanStep.toPx() }
    // Dónde está el dedo mientras tiene algo agarrado (null si no): ahí se dibuja la lupa del arrastre.
    val grabState = remember { mutableStateOf<Offset?>(null) }
    // Último punto tocado: la lupa de la barra amplía alrededor de él, que es donde se estaba trabajando.
    val lastTouch = remember { mutableStateOf<Offset?>(null) }
    var lastZoom by rememberSaveable { mutableStateOf(DEFAULT_ZOOM) }
    fun zoomBy(factor: Float, center: Offset) {
        transformState.value = transformState.value.transformedBy(
            factor, center.x, center.y, 0f, 0f, viewSize.width.toFloat(), viewSize.height.toFloat(),
        )
        if (transformState.value.zoom > 1.1f) lastZoom = transformState.value.zoom
    }

    // Al cambiar de pantalla, vista completa.
    LaunchedEffect(monitor) { transformState.value = ViewTransform() }

    // No dejar teclas pulsadas en el PC: al cerrar el teclado, al pasar la app a segundo plano o al salir.
    LaunchedEffect(keyboardOpen) { if (!keyboardOpen) keyboard.releaseAll() }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, keyboard, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    keyboard.releaseAll()
                    vm.releaseMouseButtons()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            keyboard.releaseAll()
            vm.releaseMouseButtons()
        }
    }

    val gestures = remember(vm, scrollAccumulator, mouseScope, moveThrottle, wheel, haptic, edgeMargin, edgeStep) {
        object : RemoteGestureHandler {
            /** Envío diferido de la última posición del ratón; ver [MoveThrottle]. */
            private var trailingMove: Job? = null

            /** Desplaza la vista mientras se arrastra junto al borde. */
            private var edgePanJob: Job? = null

            /** Último punto del arrastre: si al soltar no se puede calcular otro, el botón se suelta ahí. */
            private var dragPoint: SourcePoint? = null

            private fun remotePoint(position: Offset, viewSize: IntSize, clamp: Boolean = false): SourcePoint? {
                val f = frameRef.value ?: return null
                val v = transformState.value.toView(position.x, position.y)
                return mapTapToSource(
                    v.x, v.y,
                    viewSize.width.toFloat(), viewSize.height.toFloat(),
                    f.image.width, f.image.height,
                    f.sourceWidth, f.sourceHeight,
                    f.originX, f.originY,
                    clamp,
                )
            }

            override fun onTap(position: Offset, viewSize: IntSize) {
                lastTouch.value = position
                remotePoint(position, viewSize)?.let { vm.tap(it.x, it.y) }
            }

            override fun onPan(delta: Offset, viewSize: IntSize) {
                transformState.value = transformState.value.transformedBy(
                    1f, 0f, 0f, delta.x, delta.y, viewSize.width.toFloat(), viewSize.height.toFloat(),
                )
            }

            override fun onHold(position: Offset, viewSize: IntSize) {
                if (remotePoint(position, viewSize) == null) return
                lastTouch.value = position
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                grabState.value = position
            }

            override fun onLongPress(position: Offset, viewSize: IntSize) {
                remotePoint(position, viewSize)?.let { vm.rightClick(it.x, it.y) }
            }

            override fun onDragStart(start: Offset, viewSize: IntSize) {
                // El botón se pulsa donde se apoyó el dedo: es lo que se quería agarrar.
                val p = remotePoint(start, viewSize) ?: return
                dragPoint = p
                moveThrottle.noteSent()
                vm.mouseDown("Left", p.x, p.y)
                edgePanJob = mouseScope.launch {
                    while (true) {
                        delay(EDGE_PAN_MS)
                        val at = grabState.value ?: continue
                        val before = transformState.value
                        onPan(
                            Offset(
                                edgePan(at.x, viewSize.width.toFloat(), edgeMargin, edgeStep),
                                edgePan(at.y, viewSize.height.toFloat(), edgeMargin, edgeStep),
                            ),
                            viewSize,
                        )
                        // El dedo no se ha movido, pero lo que tiene debajo sí.
                        if (transformState.value != before) dragTo(at, viewSize)
                    }
                }
            }

            override fun onDragMove(position: Offset, viewSize: IntSize) {
                if (dragPoint == null) return
                grabState.value = position
                dragTo(position, viewSize)
            }

            private fun dragTo(position: Offset, viewSize: IntSize) {
                val p = remotePoint(position, viewSize, clamp = true) ?: return
                dragPoint = p
                sendMove(p)
            }

            override fun onDragEnd(position: Offset, viewSize: IntSize) {
                val p = remotePoint(position, viewSize, clamp = true) ?: dragPoint ?: return
                if (dragPoint == null) return
                dragPoint = null
                moveThrottle.noteSent()
                vm.mouseUp("Left", p.x, p.y)
            }

            override fun onHoldFinished() {
                edgePanJob?.cancel()
                edgePanJob = null
                grabState.value = null
                // Sigue puesto solo si el gesto se canceló sin pasar por onDragEnd.
                if (dragPoint != null) vm.releaseMouseButtons()
                dragPoint = null
            }

            override fun onPinchPan(centroid: Offset, zoom: Float, pan: Offset, viewSize: IntSize) {
                transformState.value = transformState.value.transformedBy(
                    zoom, centroid.x, centroid.y, pan.x, pan.y,
                    viewSize.width.toFloat(), viewSize.height.toFloat(),
                )
                if (transformState.value.zoom > 1.1f) lastZoom = transformState.value.zoom
            }

            override fun onScrollStart(centroid: Offset, viewSize: IntSize) {
                // La rueda actúa sobre lo que hay bajo el cursor del PC: se lleva allí, sin hacer clic.
                remotePoint(centroid, viewSize)?.let { vm.moveCursor(it.x, it.y) }
                scrollAccumulator.reset()
            }

            override fun onScroll(deltaY: Float, viewSize: IntSize) {
                // Dedos hacia arriba = contenido hacia arriba = rueda hacia abajo (negativa), como en una pantalla táctil.
                vm.scroll(scrollAccumulator.add(deltaY))
            }

            override fun onMouseMove(position: Offset, viewSize: IntSize) {
                remotePoint(position, viewSize)?.let(::sendMove)
            }

            private fun sendMove(p: SourcePoint) {
                val now = moveThrottle.offer(p.x, p.y)
                if (now != null) {
                    vm.moveCursor(now.x, now.y)
                } else if (trailingMove?.isActive != true) {
                    // Lo recibido dentro del intervalo se envía al acabarlo: el cursor termina donde se paró el ratón.
                    trailingMove = mouseScope.launch {
                        while (true) {
                            delay(moveThrottle.waitMs() ?: break)
                            moveThrottle.due()?.let { vm.moveCursor(it.x, it.y) }
                        }
                    }
                }
            }

            override fun onMouseButton(button: String, pressed: Boolean, position: Offset, viewSize: IntSize) {
                val p = remotePoint(position, viewSize) ?: return
                moveThrottle.noteSent() // el botón lleva su posición; un movimiento pendiente llegaría ya viejo
                if (pressed) vm.mouseDown(button, p.x, p.y) else vm.mouseUp(button, p.x, p.y)
            }

            override fun onMouseWheel(position: Offset, deltaY: Float, viewSize: IntSize) {
                val notches = wheel.notches(deltaY)
                if (notches == 0) return
                // La rueda actúa bajo el cursor del PC: se asegura de que esté donde apunta el ratón.
                remotePoint(position, viewSize)?.let {
                    moveThrottle.noteSent()
                    vm.moveCursor(it.x, it.y)
                }
                vm.scroll(notches)
            }

            override fun onMouseCancel() = vm.releaseMouseButtons()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { viewSize = it },
    ) {
        // Capa de imagen y gestos; los controles y el teclado van por encima y no dejan pasar los toques.
        Box(Modifier.fillMaxSize().remoteGestures(gestures)) {
            val f = frame
            if (f != null) {
                Image(
                    bitmap = f.image,
                    contentDescription = "Pantalla de $serverName",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val t = transformState.value
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = t.zoom
                            scaleY = t.zoom
                            translationX = t.panX
                            translationY = t.panY
                        },
                )
            } else {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
        }

        ControlBar(
            fps = stats.fps,
            monitor = monitor,
            monitorCount = monitorCount,
            keyboardOpen = keyboardOpen,
            zoom = transformState.value.zoom,
            audio = audio,
            clipboard = clipboard,
            offset = barOffset,
            onOffsetChange = { barOffset = it },
            viewSize = viewSize,
            onMonitor = vm::selectMonitor,
            onToggleKeyboard = { keyboardOpen = !keyboardOpen },
            onToggleZoom = {
                if (transformState.value.zoom > 1.001f) transformState.value = ViewTransform()
                else zoomBy(lastZoom, lastTouch.value ?: Offset(viewSize.width / 2f, viewSize.height / 2f))
            },
            onZoomBy = { zoomBy(it, Offset(viewSize.width / 2f, viewSize.height / 2f)) },
            onToggleAudio = vm::toggleAudio,
            onToggleClipboard = vm::toggleClipboard,
            onSendFiles = { pickFiles.launch(arrayOf("*/*")) },
            onDisconnect = vm::disconnect,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        val grab = grabState.value
        val grabbedFrame = frame
        if (grab != null && grabbedFrame != null) DragLoupe(grabbedFrame.image, transformState.value, grab, viewSize)

        if (reconnecting) {
            // Se sigue viendo el último fotograma del escritorio; esto solo avisa de que se está recuperando la conexión.
            Row(
                Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xB3000000))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                Spacer(Modifier.width(10.dp))
                Text("Reconectando…", color = Color.White)
            }
        }

        if (keyboardOpen) {
            FloatingKeyboard(
                offset = keyboardOffset,
                onOffsetChange = { keyboardOffset = it },
                viewSize = viewSize,
                frame = frame,
                transform = transformState.value,
                latched = keyboard.latched,
                listener = keyboard,
                onClose = { keyboardOpen = false },
            )
        }
    }
}
