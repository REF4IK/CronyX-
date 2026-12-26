package com.winlator.cmod.core

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

private class WineDot(val index: Int, val source: Offset?, val target: Offset, val red: Boolean, val light: Float) {
    val start = .75f + ((index * .618034) % 1).toFloat() * .67f
    val finalColor = Color.hsl(350f, if (red) .96f else .12f, light)
}

private fun wineDots(): List<WineDot> {
    val android = buildList {
        for (row in 0..20) {
            var x = (row % 2) * 2.5f
            val y = 30f - row * 4.4f
            while (x * x + (y - 30) * (y - 30) <= 89 * 89) {
                if ((x - 37) * (x - 37) + (y + 3) * (y + 3) > 81) {
                    add(Offset(x, y))
                    if (x > 0) add(Offset(-x, y))
                }
                x += 5f
            }
        }
        for (k in 0..6) for (side in intArrayOf(1, -1)) add(Offset(side * (44 + k * 2.5f), -50 - k * 4.2f))
    }
    // Hexagonal scanlines sampled from the gallery's glass: first column, dot count.
    val glass = intArrayOf(
        15,3, 9,11, 7,14, 5,16, 3,19, 2,19, 1,21, 1,21, 1,21, 1,21,
        2,21, 2,21, 2,21, 2,21, 3,21, 2,22, 3,21, 3,21, 4,21, 3,21,
        4,21, 4,21, 5,20, 4,21, 5,20, 5,20, 6,20, 6,19, 6,20, 6,19,
        7,19, 7,18, 8,18, 8,17, 9,16, 9,16, 10,15, 10,14, 11,13, 11,12,
        12,11, 12,10, 14,8, 15,6, 17,5, 17,4, 18,3, 18,3, 19,3, 19,2,
        20,2, 19,2, 20,2, 20,2, 20,3, 20,2, 21,2, 20,3, 21,4, 20,5,
        20,15, 19,16, 18,18, 15,20, 14,20, 12,19, 12,17, 12,13, 15,5
    )
    val liquid = arrayOf(
        18..21, 18..22, 17..21, 17..22, 16..22, 15..23, 14..22, 14..23, 11..22,
        5..23, 5..23, 5..24, 5..23, 6..24, 6..23, 6..24, 6..24, 7..24, 7..24,
        8..24, 8..24, 8..24, 8..23, 9..24, 9..23, 10..23, 10..22, 11..22, 12..21,
        13..22, 13..21, 15..21, 16..19, 18..19
    )
    return buildList {
        for (row in 0 until glass.size / 2) {
            val y = 85 + row * 25.98f
            repeat(glass[2 * row + 1]) { offset ->
                val column = glass[2 * row] + offset
                val x = 120f + row % 2 * 15 + column * 30
                val red = liquid.getOrNull(row - 11)?.contains(column) == true || (row == 19 && column == 4)
                val dx = (x - 237 - .00031f * y * y) / 57
                val dy = (y - 610) / 337
                val shine = exp(-dx * dx - dy * dy)
                val light = if (red) .36f + .48f * shine + .06f * cos((x - 540) / 155)
                    else .86f + .12f * shine + .05f * cos((x - 490) / 155)
                val target = Offset(x - 637, y - 970) * .179f
                add(WineDot(size, android.getOrNull(size), target, red, light.coerceIn(0f, 1f)))
            }
        }
    }
}

private fun smooth(value: Float): Float {
    val x = value.coerceIn(0f, 1f)
    return x * x * (3 - 2 * x)
}

@Composable
internal fun WineParticles(seconds: State<Float>) {
    val dots = remember { wineDots() }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f; textAlign = Paint.Align.CENTER } }
    val green = remember { Brush.radialGradient(listOf(Color(0x510F9C91), Color.Transparent), Offset.Zero, 425f) }
    val pink = remember { Brush.radialGradient(listOf(Color(0x61B12471), Color.Transparent), Offset.Zero, 410f) }
    Canvas(Modifier.fillMaxSize()) {
        val t = seconds.value % 5.6f
        val fade = smooth(t / .42f) * (1 - smooth((t - 4.79f) / .81f))
        val p = smooth((t - 1) / 2.35f)
        val unit = minOf(size.width / 760f, size.height / 540f)
        translate(center.x, center.y) {
            scale(unit, unit, pivot = Offset.Zero) {
                translate(left = -130 * (1 - p)) { drawCircle(green, 425f, Offset.Zero, alpha = fade * (1 - p)) }
                translate(left = 140 * (1 - p)) { drawCircle(pink, 410f, Offset.Zero, alpha = fade * p) }
                translate(top = -16f) {
                    for (dot in dots) {
                        val elapsed = t - dot.start
                        val alpha = if (dot.source == null) fade * smooth((elapsed - .62f) / .55f) else fade
                        if (alpha == 0f) continue
                        val d = smooth(elapsed / 1.78f)
                        if (d == 1f) {
                            drawCircle(dot.finalColor, 2.33f, dot.target, alpha)
                            continue
                        }
                        val burst = sin(PI.toFloat() * d)
                        val angle = dot.index * 2.42f + t
                        val pos = (dot.source ?: dot.target) * (1 - d) + dot.target * d +
                            Offset(310 * cos(angle), 155 * sin(angle)) * burst
                        val saturation = if (dot.red) .96f else .96f - .84f * d
                        val light = .65f + (dot.light - .65f) * d + .16f * burst
                        val color = Color.hsl(154 + 196 * d, saturation, light.coerceIn(0f, 1f))
                        drawCircle(color, 1.85f + .48f * d + .85f * burst, pos, alpha)
                    }
                    paint.color = 0xFFCAFFEB.toInt()
                    paint.alpha = (255 * fade * (1 - p)).toInt()
                    drawContext.canvas.nativeCanvas.drawText("Android", 0f, 223 + 18 * p, paint)
                    paint.color = 0xFFFFE1EF.toInt()
                    paint.alpha = (255 * fade * p).toInt()
                    drawContext.canvas.nativeCanvas.drawText("Wine", 0f, 205 + 18 * p, paint)
                }
            }
        }
    }
}
