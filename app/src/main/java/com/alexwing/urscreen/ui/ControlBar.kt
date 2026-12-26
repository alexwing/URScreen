package com.alexwing.urscreen.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alexwing.urscreen.audio.AudioState
import com.alexwing.urscreen.clipboard.ClipboardState
import java.util.Locale
import kotlin.math.exp
import kotlin.math.roundToInt

private val ButtonWidth = 36.dp
private val ButtonHeight = 34.dp
private val IconSize = 20.dp

/** Lo que hay que deslizar sobre la lupa para multiplicar el zoom por e (~2,7). */
private val ZoomDragDistance = 110.dp

private val IdleIcon = Color.White.copy(alpha = 0.9f)
private val ActiveIcon = Color(0xFF8FBBFF)
private val ErrorIcon = Color(0xFFFF8A80)

/**
 * Barra de controles compacta: solo iconos, centrada y pegada arriba, y se puede mover agarrándola por el asa de la
 * izquierda (los puntos y los fps). [offset] se mide desde su posición por defecto (arriba, centrada).
 */
@Composable
fun ControlBar(
    fps: Float,
    monitor: Int,
    monitorCount: Int,
    keyboardOpen: Boolean,
    zoom: Float,
    audio: AudioState,
    clipboard: ClipboardState,
    offset: Offset,
    onOffsetChange: (Offset) -> Unit,
    viewSize: IntSize,
    onMonitor: (Int) -> Unit,
    onToggleKeyboard: () -> Unit,
    onToggleZoom: () -> Unit,
    onZoomBy: (Float) -> Unit,
    onToggleAudio: () -> Unit,
    onToggleClipboard: () -> Unit,
    onSendFiles: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var barSize by remember { mutableStateOf(IntSize.Zero) }
    val currentOffset by rememberUpdatedState(offset)
    val currentViewSize by rememberUpdatedState(viewSize)
    val currentOnOffsetChange by rememberUpdatedState(onOffsetChange)

    Row(
        modifier
            .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
            .onSizeChanged { barSize = it }
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x99000000))
            // Los toques sobre la barra no deben llegar al escritorio.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Asa: arrastrar para mover la barra.
        Row(
            Modifier
                .height(ButtonHeight)
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        currentOnOffsetChange(
                            clampBarOffset(
                                currentOffset + drag,
                                barSize.width.toFloat(), barSize.height.toFloat(),
                                currentViewSize.width.toFloat(), currentViewSize.height.toFloat(),
                            ),
                        )
                    }
                }
                .semantics { contentDescription = "Mover barra" }
                .padding(start = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GripIcon()
            Spacer(Modifier.width(6.dp))
            Text(
                text = String.format(Locale.ROOT, "%.0f fps", fps),
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 10.sp,
            )
        }
        if (monitorCount > 1) MonitorButton(monitor, monitorCount, onMonitor)
        ZoomButton(zoom, onToggleZoom, onZoomBy)
        BarButton("Teclado", onClick = onToggleKeyboard) {
            KeyboardIcon(if (keyboardOpen) ActiveIcon else IdleIcon)
        }
        BarButton(
            when (audio) {
                AudioState.Off -> "Activar el audio del PC"
                AudioState.Starting -> "Activando el audio del PC"
                AudioState.On -> "Silenciar el audio del PC"
                is AudioState.Unavailable -> "Audio del PC no disponible: reintentar"
            },
            onClick = onToggleAudio,
        ) {
            when (audio) {
                AudioState.Off -> SpeakerIcon(IdleIcon, waves = false, crossed = true)
                AudioState.Starting -> SpeakerIcon(ActiveIcon.copy(alpha = 0.5f), waves = true, crossed = false)
                AudioState.On -> SpeakerIcon(ActiveIcon, waves = true, crossed = false)
                is AudioState.Unavailable -> SpeakerIcon(ErrorIcon, waves = false, crossed = true)
            }
        }
        BarButton(
            when (clipboard) {
                ClipboardState.Off -> "Activar la sincronización del portapapeles"
                ClipboardState.Starting -> "Activando la sincronización del portapapeles"
                ClipboardState.On -> "Desactivar la sincronización del portapapeles"
                is ClipboardState.Unavailable -> "Portapapeles no disponible: reintentar"
            },
            onClick = onToggleClipboard,
        ) {
            when (clipboard) {
                ClipboardState.Off -> ClipboardIcon(IdleIcon, crossed = true)
                ClipboardState.Starting -> ClipboardIcon(ActiveIcon.copy(alpha = 0.5f), crossed = false)
                ClipboardState.On -> ClipboardIcon(ActiveIcon, crossed = false)
                is ClipboardState.Unavailable -> ClipboardIcon(ErrorIcon, crossed = true)
            }
        }
        BarButton("Mandar archivos al PC", onClick = onSendFiles) {
            UploadIcon(if (clipboard is ClipboardState.On) ActiveIcon else IdleIcon)
        }
        BarButton("Salir", onClick = onDisconnect) { PowerIcon(IdleIcon) }
    }
}

@Composable
private fun MonitorButton(monitor: Int, monitorCount: Int, onMonitor: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarButton("Pantalla ${monitor + 1}", onClick = { open = true }, width = 50.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonitorIcon(IdleIcon)
                Spacer(Modifier.width(3.dp))
                Text("${monitor + 1}", color = IdleIcon, fontSize = 12.sp)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (i in 0 until monitorCount) {
                DropdownMenuItem(
                    text = { Text("Pantalla ${i + 1}") },
                    onClick = {
                        open = false
                        onMonitor(i)
                    },
                )
            }
        }
    }
}

/** Lupa: un toque amplía o vuelve a la vista completa; deslizar el dedo en horizontal sobre ella ajusta el zoom. */
@Composable
private fun ZoomButton(zoom: Float, onToggle: () -> Unit, onZoomBy: (Float) -> Unit) {
    val currentOnZoomBy by rememberUpdatedState(onZoomBy)
    val zoomed = zoom > 1.001f
    BarButton(
        if (zoomed) "Ver la pantalla completa" else "Ampliar",
        onClick = onToggle,
        // Ancho fijo: si creciera al ampliar, la barra se movería bajo el dedo que está ajustando.
        width = 62.dp,
        modifier = Modifier.pointerInput(Unit) {
            detectHorizontalDragGestures { change, dx ->
                change.consume()
                currentOnZoomBy(exp(dx / ZoomDragDistance.toPx()))
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ZoomIcon(if (zoomed) ActiveIcon else IdleIcon)
            Spacer(Modifier.width(3.dp))
            Text(String.format(Locale.ROOT, "%.1fx", zoom), color = if (zoomed) ActiveIcon else IdleIcon, fontSize = 11.sp)
        }
    }
}

/** Lupa con un signo más. */
@Composable
private fun ZoomIcon(color: Color) {
    Canvas(Modifier.size(IconSize)) {
        val u = size.width / 20f
        val w = 1.6f * u
        drawCircle(color, 5.8f * u, Offset(8.5f * u, 8.5f * u), style = Stroke(w))
        drawLine(color, Offset(13f * u, 13f * u), Offset(17.5f * u, 17.5f * u), 2f * u, StrokeCap.Round)
        drawLine(color, Offset(6f * u, 8.5f * u), Offset(11f * u, 8.5f * u), w, StrokeCap.Round)
        drawLine(color, Offset(8.5f * u, 6f * u), Offset(8.5f * u, 11f * u), w, StrokeCap.Round)
    }
}

@Composable
private fun BarButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: androidx.compose.ui.unit.Dp = ButtonWidth,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .size(width, ButtonHeight)
            .clickable(onClickLabel = description, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
        content = content,
    )
}

@Composable
private fun GripIcon() {
    Canvas(Modifier.size(8.dp, 14.dp)) {
        val r = 1.1.dp.toPx()
        for (x in listOf(0.25f, 0.75f)) {
            for (y in listOf(0.15f, 0.5f, 0.85f)) {
                drawCircle(Color.White.copy(alpha = 0.5f), r, Offset(size.width * x, size.height * y))
            }
        }
    }
}

/** Pantalla: un monitor con su pie. Las medidas van en una cuadrícula de 20 x 20. */
@Composable
private fun MonitorIcon(color: Color) {
    Canvas(Modifier.size(IconSize)) {
        val u = size.width / 20f
        val w = 1.6f * u
        drawRoundRect(color, Offset(1.5f * u, 2.5f * u), Size(17f * u, 11f * u), CornerRadius(2f * u), style = Stroke(w))
        drawLine(color, Offset(10f * u, 13.5f * u), Offset(10f * u, 17f * u), w, StrokeCap.Round)
        drawLine(color, Offset(6f * u, 17.5f * u), Offset(14f * u, 17.5f * u), w, StrokeCap.Round)
    }
}

/** Teclado: la caja con dos filas de teclas y la barra espaciadora. */
@Composable
private fun KeyboardIcon(color: Color) {
    Canvas(Modifier.size(IconSize)) {
        val u = size.width / 20f
        drawRoundRect(color, Offset(1f * u, 4f * u), Size(18f * u, 12f * u), CornerRadius(2.2f * u), style = Stroke(1.6f * u))
        for (i in 0..3) {
            drawCircle(color, 0.95f * u, Offset((5f + i * 3.3f) * u, 8f * u))
            drawCircle(color, 0.95f * u, Offset((5f + i * 3.3f) * u, 11f * u))
        }
        drawLine(color, Offset(6.5f * u, 13.6f * u), Offset(13.5f * u, 13.6f * u), 1.3f * u, StrokeCap.Round)
    }
}

/** Altavoz: la caja con su cono; con ondas suena, tachado está apagado o no disponible. */
@Composable
private fun SpeakerIcon(color: Color, waves: Boolean, crossed: Boolean) {
    Canvas(Modifier.size(IconSize)) {
        val u = size.width / 20f
        val body = Path().apply {
            moveTo(2.5f * u, 7.5f * u)
            lineTo(6f * u, 7.5f * u)
            lineTo(10.5f * u, 3.8f * u)
            lineTo(10.5f * u, 16.2f * u)
            lineTo(6f * u, 12.5f * u)
            lineTo(2.5f * u, 12.5f * u)
            close()
        }
        drawPath(body, color)
        if (waves) {
            for (r in listOf(4f, 7f)) {
                drawArc(
                    color, startAngle = -42f, sweepAngle = 84f, useCenter = false,
                    topLeft = Offset((10.5f - r) * u, (10f - r) * u), size = Size(2 * r * u, 2 * r * u),
                    style = Stroke(1.6f * u, cap = StrokeCap.Round),
                )
            }
        }
        if (crossed) {
            drawLine(color, Offset(13.5f * u, 7.5f * u), Offset(18.5f * u, 12.5f * u), 1.7f * u, StrokeCap.Round)
            drawLine(color, Offset(18.5f * u, 7.5f * u), Offset(13.5f * u, 12.5f * u), 1.7f * u, StrokeCap.Round)
        }
    }
}

/** Portapapeles: la tablilla con su pinza y dos líneas de texto; tachada está apagada o no disponible. */
@Composable
private fun ClipboardIcon(color: Color, crossed: Boolean) {
    Canvas(Modifier.size(IconSize)) {
        val u = size.width / 20f
        val w = 1.6f * u
        drawRoundRect(color, Offset(3.5f * u, 4f * u), Size(13f * u, 14f * u), CornerRadius(2f * u), style = Stroke(w))
        drawRoundRect(color, Offset(7f * u, 2f * u), Size(6f * u, 4f * u), CornerRadius(1.2f * u))
        drawLine(color, Offset(6.5f * u, 10f * u), Offset(13.5f * u, 10f * u), 1.3f * u, StrokeCap.Round)
        drawLine(color, Offset(6.5f * u, 13.5f * u), Offset(11f * u, 13.5f * u), 1.3f * u, StrokeCap.Round)
        if (crossed) drawLine(color, Offset(2.5f * u, 17.5f * u), Offset(17.5f * u, 3f * u), 1.7f * u, StrokeCap.Round)
    }
}

/** Mandar archivos: una flecha hacia arriba saliendo de una bandeja. */
@Composable
private fun UploadIcon(color: Color) {
    Canvas(Modifier.size(IconSize)) {
        val u = size.width / 20f
        val w = 1.7f * u
        drawLine(color, Offset(10f * u, 12.5f * u), Offset(10f * u, 3f * u), w, StrokeCap.Round)
        drawLine(color, Offset(6f * u, 7f * u), Offset(10f * u, 3f * u), w, StrokeCap.Round)
        drawLine(color, Offset(14f * u, 7f * u), Offset(10f * u, 3f * u), w, StrokeCap.Round)
        val tray = Path().apply {
            moveTo(3f * u, 12f * u)
            lineTo(3f * u, 16.5f * u)
            lineTo(17f * u, 16.5f * u)
            lineTo(17f * u, 12f * u)
        }
        drawPath(tray, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Salir: el símbolo de apagado, un círculo abierto por arriba con una raya. */
@Composable
private fun PowerIcon(color: Color) {
    Canvas(Modifier.size(IconSize)) {
        val u = size.width / 20f
        val w = 1.7f * u
        drawArc(
            color, startAngle = -60f, sweepAngle = 300f, useCenter = false,
            topLeft = Offset(3.5f * u, 4.5f * u), size = Size(13f * u, 13f * u),
            style = Stroke(w, cap = StrokeCap.Round),
        )
        drawLine(color, Offset(10f * u, 2.5f * u), Offset(10f * u, 9.5f * u), w, StrokeCap.Round)
    }
}
