package io.cobalt.tv.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.LocalContentColor

/**
 * The app's few icons, drawn rather than shipped: each is a handful of
 * strokes on a square, so it is sharp at any size and takes the colour of
 * the text beside it.
 */
enum class Glyph { TV, GUIDE, LIBRARY, SEARCH, SETTINGS, LIST, PIN, PREVIOUS, NEXT, PLAY, PAUSE, STOP, BACK, REWIND, FORWARD, UP, DOWN, GRID }

@Composable
fun Icon(glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 22.dp, tint: Color = LocalContentColor.current) {
    Canvas(modifier.size(size)) { draw(glyph, tint) }
}

private fun DrawScope.draw(glyph: Glyph, tint: Color) {
    val s = size.minDimension
    val w = s / 11f
    val line = Stroke(width = w, cap = StrokeCap.Round)
    fun at(x: Float, y: Float) = Offset(x * s, y * s)
    fun stroke(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(tint, at(x1, y1), at(x2, y2), strokeWidth = w, cap = StrokeCap.Round)
    /** A filled shape through the points given as x, y, x, y… */
    fun fill(vararg xy: Float) {
        val path = Path()
        for (i in xy.indices step 2) {
            if (i == 0) path.moveTo(xy[i] * s, xy[i + 1] * s) else path.lineTo(xy[i] * s, xy[i + 1] * s)
        }
        path.close()
        drawPath(path, tint)
    }
    fun frame(x1: Float, y1: Float, x2: Float, y2: Float) =
        drawRoundRect(tint, at(x1, y1), Size((x2 - x1) * s, (y2 - y1) * s), CornerRadius(s * 0.1f), style = line)

    when (glyph) {
        Glyph.TV -> {
            frame(0.08f, 0.16f, 0.92f, 0.72f)
            stroke(0.34f, 0.88f, 0.66f, 0.88f)
        }
        Glyph.GUIDE -> listOf(0.24f, 0.5f, 0.76f).forEach { y ->
            drawCircle(tint, w * 0.75f, at(0.14f, y))
            stroke(0.34f, y, 0.9f, y)
        }
        Glyph.LIBRARY -> {
            frame(0.08f, 0.18f, 0.92f, 0.82f)
            fill(0.4f, 0.34f, 0.4f, 0.66f, 0.68f, 0.5f)
        }
        Glyph.SEARCH -> {
            drawCircle(tint, s * 0.27f, at(0.43f, 0.43f), style = line)
            stroke(0.64f, 0.64f, 0.88f, 0.88f)
        }
        Glyph.SETTINGS -> listOf(0.24f to 0.66f, 0.5f to 0.32f, 0.76f to 0.58f).forEach { (y, knob) ->
            stroke(0.1f, y, 0.9f, y)
            drawCircle(tint, w * 1.35f, at(knob, y))
        }
        Glyph.LIST -> listOf(0.26f, 0.5f, 0.74f).forEach { y -> stroke(0.14f, y, 0.86f, y) }
        Glyph.PIN -> {
            drawCircle(tint, s * 0.2f, at(0.5f, 0.3f))
            stroke(0.5f, 0.5f, 0.5f, 0.9f)
        }
        Glyph.PREVIOUS -> {
            stroke(0.22f, 0.24f, 0.22f, 0.76f)
            fill(0.82f, 0.2f, 0.82f, 0.8f, 0.34f, 0.5f)
        }
        Glyph.NEXT -> {
            stroke(0.78f, 0.24f, 0.78f, 0.76f)
            fill(0.18f, 0.2f, 0.18f, 0.8f, 0.66f, 0.5f)
        }
        Glyph.PLAY -> fill(0.28f, 0.16f, 0.28f, 0.84f, 0.84f, 0.5f)
        Glyph.PAUSE -> {
            drawRect(tint, at(0.24f, 0.18f), Size(0.18f * s, 0.64f * s))
            drawRect(tint, at(0.58f, 0.18f), Size(0.18f * s, 0.64f * s))
        }
        Glyph.STOP -> drawRoundRect(tint, at(0.24f, 0.24f), Size(0.52f * s, 0.52f * s), CornerRadius(s * 0.06f))
        Glyph.BACK -> {
            stroke(0.62f, 0.2f, 0.32f, 0.5f)
            stroke(0.32f, 0.5f, 0.62f, 0.8f)
        }
        Glyph.REWIND -> {
            fill(0.5f, 0.22f, 0.5f, 0.78f, 0.1f, 0.5f)
            fill(0.9f, 0.22f, 0.9f, 0.78f, 0.5f, 0.5f)
        }
        Glyph.FORWARD -> {
            fill(0.1f, 0.22f, 0.1f, 0.78f, 0.5f, 0.5f)
            fill(0.5f, 0.22f, 0.5f, 0.78f, 0.9f, 0.5f)
        }
        Glyph.UP -> {
            stroke(0.2f, 0.62f, 0.5f, 0.32f)
            stroke(0.5f, 0.32f, 0.8f, 0.62f)
        }
        Glyph.DOWN -> {
            stroke(0.2f, 0.38f, 0.5f, 0.68f)
            stroke(0.5f, 0.68f, 0.8f, 0.38f)
        }
        Glyph.GRID -> listOf(0.14f, 0.56f).forEach { y ->
            listOf(0.14f, 0.56f).forEach { x ->
                drawRoundRect(tint, at(x, y), Size(0.3f * s, 0.3f * s), CornerRadius(s * 0.05f))
            }
        }
    }
}
