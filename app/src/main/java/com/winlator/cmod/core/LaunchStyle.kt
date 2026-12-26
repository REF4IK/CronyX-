package com.winlator.cmod.core

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import com.winlator.cmod.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal enum class LaunchStyle(val id: Int, val title: Int, val background: Color, val accent: Color) {
    FLOW(2, R.string.launch_flow, Color(0xFF031516), Color(0xFF56FCD2)),
    AURORA(3, R.string.launch_aurora, Color(0xFF090923), Color(0xFFB3A4FF)),
    CUBE(4, R.string.launch_cube, Color(0xFF100E10), Color(0xFFFFBD68)),
    PIXEL(9, R.string.launch_pixel, Color(0xFF111A2A), Color(0xFFBAFF63)),
    WINE(57, R.string.launch_wine_particles, Color(0xFF070B19), Color(0xFFFF829D));

    companion object {
        const val KEY = "game_launch_style"
        fun read(prefs: SharedPreferences): LaunchStyle {
            val id = prefs.getInt(KEY, WINE.id)
            return values().firstOrNull { it.id == id } ?: WINE
        }
    }
}

@Composable
internal fun AnimatedLaunchScene(style: LaunchStyle) {
    val seconds = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { seconds.floatValue = (it - start) / 1_000_000_000f }
    }
    if (style == LaunchStyle.WINE) {
        WineParticles(seconds)
        return
    }
    if (style == LaunchStyle.AURORA) {
        AuroraBackdrop(seconds)
        return
    }
    val scene = remember(style) { LaunchDrawing(style) }
    Canvas(Modifier.fillMaxSize()) { scene.draw(this, seconds.floatValue) }
}

// Gallery coordinates: 1200 x 540. Keep the central artwork proportional on wider displays.
private class LaunchDrawing(private val style: LaunchStyle) {
    private val accent = style.accent
    private val path = androidx.compose.ui.graphics.Path()
    private val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.5f)
    private val glow = Brush.radialGradient(listOf(accent, accent.copy(alpha = 0f)), Offset.Zero, 1f)
    private val sky = Brush.verticalGradient(listOf(style.background, Color(0xFF254344)), -270f, 270f)

    fun draw(scope: DrawScope, time: Float) = with(scope) {
        val unit = minOf(size.width / 700f, size.height / 540f)
        val halfWidth = size.width / (2 * unit)
        val halfHeight = size.height / (2 * unit)
        translate(center.x, center.y) {
            scale(unit, unit, pivot = Offset.Zero) {
                if (style == LaunchStyle.PIXEL) pixel(time, halfWidth, halfHeight)
                else {
                    for (n in 1..104) {
                        val x = (n * 797 % 1200 - 600) * halfWidth / 600
                        val y = (n * n * 43 % 540 - 270) * halfHeight / 270
                        drawCircle(accent, 1f, Offset(x, y), alpha = .33f + .25f * sin(time + n))
                    }
                    if (style == LaunchStyle.FLOW) flow(time) else cube(time, halfWidth)
                }
            }
        }
    }

    private fun DrawScope.light(x: Float, y: Float, radius: Float, opacity: Float) {
        translate(x, y) {
            scale(radius, radius, pivot = Offset.Zero) { drawCircle(glow, 1f, Offset.Zero, alpha = opacity) }
        }
    }

    private fun DrawScope.block(x: Float, y: Float, w: Float, h: Float, color: Color, radius: Float = 0f) {
        drawRoundRect(color, Offset(x, y), androidx.compose.ui.geometry.Size(w, h), androidx.compose.ui.geometry.CornerRadius(radius))
    }

    private fun DrawScope.flow(t: Float) {
        for (n in -4..4) {
            val pulse = ((t * .55f + n * .123f + 2f) % 1f * 100).toInt()
            path.reset()
            for (step in 0..100) {
                val x = step * 3f - 150f
                val y = n * (5f + 11f * x * x / 22500f) + sin(x / 35f + t * 2) * 9
                if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                if (step == pulse) {
                    light(x, y, 19f, .7f)
                    block(x - 4f, y - 1.5f, 9f, 3f, Color(0xFFCAFFFF), 2f)
                }
            }
            drawPath(path, Color(0x3B77FFF5), style = stroke)
        }
        for (side in -1..1 step 2) {
            val x = side * 218f
            light(x, 0f, 270f, .21f)
            block(x - 72, -72f, 144f, 144f, Color(0x5985FFF9), 32f)
            block(x - 71, -71f, 142f, 142f, Color(0xFF0C242E), 31f)
        }
        translate(left = -218f) { windowsMark(.86f) }
        val frame = Color(0xFFA1FFF1)
        block(175f, -33f, 86f, 61f, frame, 6f)
        block(179f, -29f, 78f, 53f, Color(0xFF063943), 3f)
        light(218f, 0f, 52f, .6f)
        block(166f, 31f, 104f, 6f, frame, 3f)
    }

    private fun DrawScope.windowsMark(k: Float) {
        for (side in -1..1 step 2) for (row in -1..1 step 2) {
            path.reset()
            path.moveTo(side * 2 * k, row * 2 * k)
            path.lineTo(side * 42 * k, row * 2 * k)
            path.lineTo(side * 42 * k, row * (40 + side * 6) * k)
            path.lineTo(side * 2 * k, row * 40 * k)
            path.close()
            drawPath(path, accent)
        }
    }

    private fun DrawScope.cube(t: Float, width: Float) {
        light(0f, 0f, 330f, .1f)
        for (a in -1..1 step 2) for (b in -1..1 step 2) for (n in 0..6) {
            val y = 18f * n + 14f
            val x = 170f + n * 29f
            path.reset()
            path.moveTo(a * 70f, b * y)
            path.lineTo(a * x, b * y)
            path.lineTo(a * (x + 65), b * (y + 65))
            path.lineTo(a * width, b * (y + 65))
            drawPath(path, Color(0x3DFFAD44), style = stroke)
            light(a * (x + 65 + ((t * .43f + n * .31f) % 1f) * 220), b * (y + 65), 10f, .8f)
        }
        for (j in 3 downTo 0) {
            val y = (j - 1.5f) * (28 + 14 * sin(t * 2)) - 12
            light(0f, y, 137f, .17f)
            path.reset()
            path.moveTo(-112f, y)
            path.lineTo(0f, y + 60)
            path.lineTo(112f, y)
            path.lineTo(112f, y + 11)
            path.lineTo(0f, y + 71)
            path.lineTo(-112f, y + 11)
            path.close()
            drawPath(path, Color(0xFF582604))
            drawPath(path, accent, style = stroke)
            path.reset()
            path.moveTo(0f, y - 60)
            path.lineTo(112f, y)
            path.lineTo(0f, y + 60)
            path.lineTo(-112f, y)
            path.close()
            drawPath(path, Color(0xFF271C14))
            drawPath(path, accent, style = stroke)
            if (j == 0) translate(top = y) {
                scale(.7f, .38f, pivot = Offset.Zero) {
                    rotate(45f, pivot = Offset.Zero) { windowsMark(1f) }
                }
            }
        }
    }

    private fun DrawScope.pixel(t: Float, width: Float, height: Float) {
        drawRect(sky, Offset(-width, -height), androidx.compose.ui.geometry.Size(2 * width, 2 * height))
        for (n in 0..69) block((n * 137 % 1200 - 600) * width / 600, (n * n * 71 % 285) - 270f, 4f, 4f, Color(0x90CEF6C6))
        val tiles = (2 * width / 42).toInt() + 3
        for (j in 0..1) for (n in 0 until tiles) {
            val x = width + 42 - (n * 42 + t * (19 + j * 30)) % (tiles * 42)
            val h = 32f + (n * 71 + j * 39) % 160 - j * 46
            block(x, 116 - h, 43f, h + 60, if (j == 0) Color(0xFF223C45) else Color(0xFF142833))
            for (k in 0..3) block(x + 8, 130 - h + k * 24, 6f, 9f, Color(0x28BAFF63))
        }
        block(-width, 116f, 2 * width, height, Color(0xFF0C161E))
        block(-width, 116f, 2 * width, 6f, accent)
        for (n in 0 until tiles) block(width + 42 - (n * 42 + t * 320) % (tiles * 42), 126f, 26f, 8f, Color(0xFF638E47))
        val x = width + 40 - (t * 320) % (2 * width + 80)
        path.reset()
        path.moveTo(x, 65f)
        path.lineTo(x + 16, 91f)
        path.lineTo(x, 115f)
        path.lineTo(x - 16, 91f)
        path.close()
        drawPath(path, Color(0xFFFFB65B))
        val jump = (1 - x * x / 19600f).coerceAtLeast(0f) * 115
        val step = sin(t * 18) * 9
        translate(top = -jump - 3 * abs(cos(t * 9))) {
            block(-33f, 19f, 68f, 51f, accent)
            block(-10f, 31f, 48f, 27f, Color(0xFF102630))
            block(5f, 37f, 7f, 13f, Color.White)
            block(24f, 37f, 7f, 13f, Color.White)
            block(-24f, 74f, 45f, 22f, Color(0xFFECFFE4))
            block(-37f, 75f, 14f, 14f, accent)
            for (k in -1..1 step 2) block(k * (15 + step) - 9, if (k * step > 0) 89f else 96f, 19f, 17f, accent)
        }
    }
}
