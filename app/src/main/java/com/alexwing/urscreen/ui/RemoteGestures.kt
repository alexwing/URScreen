package com.alexwing.urscreen.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Qué hacer con cada gesto sobre la pantalla remota. Todas las posiciones son de la vista, en píxeles. */
interface RemoteGestureHandler {
    /** Un dedo, toque corto. */
    fun onTap(position: Offset, viewSize: IntSize)

    /** Un dedo que se desliza sin haber esperado: desplaza la vista (si tiene zoom). [delta] es lo movido en este evento. */
    fun onPan(delta: Offset, viewSize: IntSize)

    /** El dedo lleva quieto [RemoteGestures.HOLD_MS]: ya «agarra». Moverlo ahora arrastra; soltarlo es clic derecho. */
    fun onHold(position: Offset, viewSize: IntSize)

    /** Se suelta sin moverse tras [onHold]: clic derecho. */
    fun onLongPress(position: Offset, viewSize: IntSize)

    /** Empieza a arrastrar lo que hay en [start], donde se apoyó el dedo (no donde está ahora, que ya se ha movido). */
    fun onDragStart(start: Offset, viewSize: IntSize)
    fun onDragMove(position: Offset, viewSize: IntSize)
    fun onDragEnd(position: Offset, viewSize: IntSize)

    /** Se acaba lo que empezó en [onHold], de la forma que sea (también si el gesto se cancela a medias). */
    fun onHoldFinished()

    /** Pellizco: `zoom` es el factor respecto al evento anterior, `pan` el desplazamiento del centro. */
    fun onPinchPan(centroid: Offset, zoom: Float, pan: Offset, viewSize: IntSize)

    /** Se empieza a hacer rueda; `centroid` es el centro de los dedos. La rueda actúa sobre lo que hay bajo el cursor del PC. */
    fun onScrollStart(centroid: Offset, viewSize: IntSize)

    /** Rueda (dos dedos o más): desplazamiento vertical del centro en este evento (positivo = hacia abajo). */
    fun onScroll(deltaY: Float, viewSize: IntSize)

    /** Ratón físico: el puntero se mueve, con o sin botón pulsado. */
    fun onMouseMove(position: Offset, viewSize: IntSize)

    /** Ratón físico: [button] ("Left", "Right" o "Middle") se pulsa o se suelta con el puntero en [position]. */
    fun onMouseButton(button: String, pressed: Boolean, position: Offset, viewSize: IntSize)

    /** Ratón físico: rueda en [position]; `deltaY` es el `scrollDelta.y` de Compose (positivo = hacia abajo). */
    fun onMouseWheel(position: Offset, deltaY: Float, viewSize: IntSize)

    /** Se acaba la escucha del ratón (Compose cancela el gesto o sale de pantalla): hay que soltar lo que siga pulsado. */
    fun onMouseCancel()
}

object RemoteGestures {
    /** Tiempo con el dedo quieto para «agarrar» (arrastrar o clic derecho). */
    const val HOLD_MS = 400L

    /** Cuántos umbrales de toque debe cambiar la separación de dos dedos para que sea un pellizco. */
    const val PINCH_SLOPS = 3f

    /** Y cuánto más que el centro de los dedos: al hacer rueda la separación baila, pero el centro se mueve más. */
    const val PINCH_DOMINANCE = 1.5f
}

private enum class Phase { Pending, Tap, Pan, Multi }

/**
 * Reconoce los gestos de control del escritorio:
 * - un dedo: toque = clic; deslizar = desplazar la vista con zoom; mantener [RemoteGestures.HOLD_MS] y mover =
 *   arrastrar con el botón izquierdo; mantener y soltar = clic derecho;
 * - dos dedos o más: rueda, con zoom o sin él. Solo un pellizco claro ([classifyTwoFingers]) hace zoom.
 *
 * Una vez elegido el modo se mantiene hasta que se levantan todos los dedos.
 *
 * Un ratón físico ([PointerType.Mouse]) va por su propia ruta ([trackMouse]) y el reconocedor táctil lo ignora.
 */
fun Modifier.remoteGestures(handler: RemoteGestureHandler): Modifier = this
    .pointerInput(handler) {
        awaitPointerEventScope { trackMouse(handler) }
    }
    .pointerInput(handler) { trackTouch(handler) }

/** Ratón físico: movimiento, botones y rueda se pasan al [handler] tal cual; la lógica de clic y arrastre está en él. */
private suspend fun AwaitPointerEventScope.trackMouse(handler: RemoteGestureHandler) {
    val buttons = MouseButtonTracker()
    try {
        while (true) {
            val event = awaitPointerEvent()
            val mouse = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
            if (event.type == PointerEventType.Scroll) {
                handler.onMouseWheel(mouse.position, mouse.scrollDelta.y, size)
                continue
            }
            if (event.type == PointerEventType.Exit) continue
            val changes = buttons.update(
                event.buttons.isPrimaryPressed, event.buttons.isSecondaryPressed, event.buttons.isTertiaryPressed,
            )
            if (changes.isEmpty()) handler.onMouseMove(mouse.position, size)
            else changes.forEach { handler.onMouseButton(it.button, it.pressed, mouse.position, size) }
        }
    } finally {
        // Si Compose cancela el gesto con un botón pulsado, el PC no debe quedarse con él pulsado.
        handler.onMouseCancel()
    }
}

private suspend fun PointerInputScope.trackTouch(handler: RemoteGestureHandler) {
    awaitEachGesture {
        val down = awaitTouchDown()
        val slop = viewConfiguration.touchSlop
        var phase = Phase.Pending

        // Fase 1: un dedo apoyado. Termina en toque, deslizamiento, más dedos, o se queda quieto y agarra.
        val finished = withTimeoutOrNull(RemoteGestures.HOLD_MS) {
            while (phase == Phase.Pending) {
                val event = awaitPointerEvent()
                val pressed = event.changes.count { it.pressed }
                when {
                    pressed == 0 -> phase = Phase.Tap
                    pressed >= 2 -> phase = Phase.Multi
                    else -> {
                        val own = event.changes.firstOrNull { it.id == down.id }
                        if (own != null && (own.position - down.position).getDistance() > slop) phase = Phase.Pan
                    }
                }
            }
        }
        if (finished == null) {
            trackHold(handler, down, size, slop)
            awaitAllUp()
            return@awaitEachGesture
        }

        // Un dedo que se desliza mueve la vista; si se le une otro pasa a ser un gesto de varios dedos.
        if (phase == Phase.Pan) phase = trackPan(handler, size)

        when (phase) {
            Phase.Tap -> handler.onTap(down.position, size)
            Phase.Multi -> trackMultiTouch(handler, size, slop)
            else -> Unit
        }
        awaitAllUp()
    }
}

/** El dedo ya ha agarrado: si se mueve, arrastra hasta que se levanta; si se levanta sin moverse, clic derecho. */
private suspend fun AwaitPointerEventScope.trackHold(
    handler: RemoteGestureHandler,
    down: PointerInputChange,
    viewSize: IntSize,
    slop: Float,
) {
    var dragging = false
    try {
        handler.onHold(down.position, viewSize)
        while (true) {
            val event = awaitPointerEvent()
            val own = event.changes.firstOrNull { it.id == down.id } ?: return
            if (!own.pressed) {
                if (dragging) handler.onDragEnd(own.position, viewSize) else handler.onLongPress(down.position, viewSize)
                return
            }
            if (!dragging) {
                // Otro dedo antes de empezar a mover: no está claro qué se quería, mejor no hacer nada.
                if (event.changes.count { it.pressed } >= 2) return
                if ((own.position - down.position).getDistance() > slop) {
                    dragging = true
                    handler.onDragStart(down.position, viewSize)
                }
            }
            if (dragging) handler.onDragMove(own.position, viewSize)
            event.changes.forEach { it.consume() }
        }
    } finally {
        handler.onHoldFinished()
    }
}

/** Como `awaitFirstDown`, pero sin contar el ratón: solo un toque de dedo (o lápiz) abre un gesto táctil. */
private suspend fun AwaitPointerEventScope.awaitTouchDown(): PointerInputChange {
    while (true) {
        val touches = awaitPointerEvent().changes.filter { it.type != PointerType.Mouse }
        if (touches.isNotEmpty() && touches.all { it.changedToDownIgnoreConsumed() }) return touches.first()
    }
}

/** Con un dedo deslizándose: mueve la vista hasta que se levanta (`Pan`) o llega otro dedo (`Multi`). */
private suspend fun AwaitPointerEventScope.trackPan(handler: RemoteGestureHandler, viewSize: IntSize): Phase {
    while (true) {
        val event = awaitPointerEvent()
        val pressed = event.changes.count { it.pressed }
        if (pressed == 0) return Phase.Pan
        if (pressed >= 2) return Phase.Multi
        handler.onPan(event.calculatePan(), viewSize)
        event.changes.forEach { it.consume() }
    }
}

/** Varios dedos: rueda, o zoom si es un pellizco claro. Ver [remoteGestures]. */
private suspend fun AwaitPointerEventScope.trackMultiTouch(
    handler: RemoteGestureHandler,
    viewSize: IntSize,
    slop: Float,
) {
    var mode: MultiMode? = null
    // El evento que nos trajo hasta aquí ya tiene dos dedos; no hay desplazamiento acumulado todavía.
    val startSpan = currentEvent.fingerSpan()
    var panAccumulated = Offset.Zero
    while (true) {
        val event = awaitPointerEvent()
        val pressed = event.changes.count { it.pressed }
        if (pressed == 0) return
        val pan = event.calculatePan()
        when (mode) {
            null -> {
                panAccumulated += pan
                mode = when {
                    pressed >= 3 -> MultiMode.Scroll
                    pressed == 2 -> classifyTwoFingers(event.fingerSpan() - startSpan, panAccumulated, slop)
                    else -> null
                }
                if (mode == MultiMode.Scroll) {
                    handler.onScrollStart(event.calculateCentroid(useCurrent = true), viewSize)
                    handler.onScroll(panAccumulated.y, viewSize)
                }
                // El zoom empieza desde aquí, sin aplicar de golpe lo que costó reconocerlo.
            }
            MultiMode.Pinch -> if (pressed >= 2) {
                handler.onPinchPan(event.calculateCentroid(useCurrent = true), event.calculateZoom(), pan, viewSize)
            }
            MultiMode.Scroll -> handler.onScroll(pan.y, viewSize)
        }
        event.changes.forEach { it.consume() }
    }
}

/** Separación entre los dos primeros dedos apoyados, en píxeles (0 si no hay dos). */
private fun PointerEvent.fingerSpan(): Float {
    val fingers = changes.filter { it.pressed }
    return if (fingers.size < 2) 0f else (fingers[0].position - fingers[1].position).getDistance()
}

internal enum class MultiMode { Pinch, Scroll }

/**
 * Qué son dos dedos cuya separación ha cambiado [spanChange] píxeles y cuyo centro se ha movido [pan] desde que se
 * juntaron; `null` mientras no está claro. En la duda gana la rueda, que es lo que se usa sin parar: para que sea un
 * pellizco la separación tiene que cambiar mucho y bastante más de lo que se mueve el centro (con un dedo quieto y el
 * otro moviéndose, el centro se mueve la mitad de lo que cambia la separación).
 */
internal fun classifyTwoFingers(spanChange: Float, pan: Offset, slop: Float): MultiMode? {
    val span = abs(spanChange)
    val moved = pan.getDistance()
    return when {
        span > RemoteGestures.PINCH_SLOPS * slop && span > RemoteGestures.PINCH_DOMINANCE * moved -> MultiMode.Pinch
        moved > slop && moved > span -> MultiMode.Scroll
        moved > RemoteGestures.PINCH_SLOPS * slop -> MultiMode.Scroll
        else -> null
    }
}

/** Espera a que no quede ningún dedo apoyado, para no reconocer a medias el siguiente gesto. */
private suspend fun AwaitPointerEventScope.awaitAllUp() {
    while (currentEvent.changes.any { it.pressed }) {
        awaitPointerEvent()
    }
}
