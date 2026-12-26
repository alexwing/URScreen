package com.alexwing.urscreen.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

private val LoupeRadius = 56.dp
private val LoupeGap = 40.dp
private const val LOUPE_ZOOM = 1.6f

/** Centro de la lupa: encima del dedo en [finger]; si no cabe, a un lado (el que tenga más sitio). Siempre dentro de la vista. */
internal fun loupeCenter(finger: Offset, viewWidth: Float, viewHeight: Float, radius: Float, gap: Float): Offset {
    val away = radius + gap
    val above = finger.y - away
    val maxX = (viewWidth - radius).coerceAtLeast(radius)
    val maxY = (viewHeight - radius).coerceAtLeast(radius)
    if (above >= radius) return Offset(finger.x.coerceIn(radius, maxX), above)
    val side = if (finger.x < viewWidth / 2) finger.x + away else finger.x - away
    return Offset(side.coerceIn(radius, maxX), finger.y.coerceIn(radius, maxY))
}

/** Lo que tapa el dedo mientras agarra o arrastra algo, ampliado y con el punto exacto marcado. */
@Composable
fun DragLoupe(image: ImageBitmap, transform: ViewTransform, finger: Offset, viewSize: IntSize) {
    if (viewSize.width <= 0 || viewSize.height <= 0) return
    Canvas(Modifier.fillMaxSize()) {
        val radius = LoupeRadius.toPx()
        val center = loupeCenter(finger, size.width, size.height, radius, LoupeGap.toPx())
        val fit = minOf(size.width / image.width, size.height / image.height)
        val v = transform.toView(finger.x, finger.y)
        // Punto de la imagen que hay bajo el dedo.
        val px = (v.x - (size.width - image.width * fit) / 2f) / fit
        val py = (v.y - (size.height - image.height * fit) / 2f) / fit
        val scale = fit * transform.zoom * LOUPE_ZOOM

        val circle = Path().apply { addOval(Rect(center, radius)) }
        clipPath(circle) {
            drawRect(Color.Black)
            withTransform({
                translate(center.x - px * scale, center.y - py * scale)
                scale(scale, scale, Offset.Zero)
            }) { drawImage(image) }
        }
        drawCircle(Color.White, radius, center, style = Stroke(2.dp.toPx()))
        val arm = 7.dp.toPx()
        for ((color, width) in listOf(Color.Black to 3.dp.toPx(), Color.White to 1.dp.toPx())) {
            drawLine(color, center - Offset(arm, 0f), center + Offset(arm, 0f), width)
            drawLine(color, center - Offset(0f, arm), center + Offset(0f, arm), width)
        }
    }
}
