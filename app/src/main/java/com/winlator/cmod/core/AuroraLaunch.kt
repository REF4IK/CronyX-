package com.winlator.cmod.core

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun AuroraBackdrop(seconds: State<Float>) {
    Spacer(Modifier.fillMaxSize().drawWithCache {
        // The preview uses a 1200 × 540 canvas. Keep the mark square on other aspect ratios.
        val unit = minOf(size.width / 760f, size.height / 540f)
        val step = size.width / 120f
        val mark = Path().apply {
            val k = 1.1f * unit
            for (side in listOf(-1, 1)) for (row in listOf(-1, 1)) {
                moveTo(side * 2 * k, row * 2 * k)
                lineTo(side * 42 * k, row * 2 * k)
                lineTo(side * 42 * k, row * (40 + side * 6) * k)
                lineTo(side * 2 * k, row * 40 * k)
                close()
            }
        }
        fun glow(color: Color, radius: Float, at: Offset) = Brush.radialGradient(
            listOf(color, color.copy(alpha = 0f)), center = at, radius = radius * unit
        )
        val origin = Offset(size.width / 2, size.height / 2)
        val violet = glow(Color(0x885836DB), 500f, origin + Offset(-210f, 70f) * unit)
        val teal = glow(Color(0x88195369), 400f, origin + Offset(280f, -40f) * unit)
        val shade = glow(Color(0xDD090923), 155f, Offset.Zero)
        val halo = glow(Color(0x66B097FF), 95f, Offset.Zero)
        val waves = Array(3) { Path() }
        val colors = listOf(Color(0xFF7750FF), Color(0xFF64C0FF), Color(0xFF3BFFCE))
        val stroke = Stroke(width = 3.2f * unit)
        val opacity = FloatArray(38) { n ->
            val a = n / 38f
            .005f + .13f * a * a * a * a
        }
        onDrawBehind {
            val t = seconds.value
            for (n in 1..104) {
                val pos = Offset((n * 797 % 1200) * size.width / 1200, (n * n * 43 % 540) * size.height / 540)
                drawRect(Color(0xFFB3A4FF), pos, Size(1f, 1f) * ((1 + n % 2) * unit), alpha = .33f + .25f * sin(t + n))
            }
            drawRect(violet)
            drawRect(teal)
            // Calculate each curve once per frame and reuse it for the translucent ribbons.
            waves.forEachIndexed { j, path ->
                path.reset()
                for (index in -61..61) {
                    val x = index * 10f
                    val y = 80f * sin(x * .006f + t * .6f + j * .95f) + 42f * cos(x * .01f - t * .65f + j)
                    val px = center.x + index * step
                    val py = center.y + (y - 74f) * unit
                    if (index == -61) path.moveTo(px, py) else path.lineTo(px, py)
                }
                for (n in opacity.indices) {
                    translate(top = n * 3f * unit) {
                        drawPath(path, colors[j], alpha = opacity[n], style = stroke)
                    }
                }
            }
            translate(center.x, center.y + (-12f + 7f * sin(t * 1.5f)) * unit) {
                drawCircle(shade, 155f * unit, Offset.Zero)
                drawCircle(halo, 95f * unit, Offset.Zero)
                drawPath(mark, Color.White)
            }
        }
    })
}

@Composable
internal fun LaunchTrail(modifier: Modifier, light: Color) {
    val slide = rememberInfiniteTransition(label = "Aurora trail").animateFloat(
        initialValue = -.18f, targetValue = .73f,
        animationSpec = infiniteRepeatable(tween(2000, easing = CubicBezierEasing(.42f, 0f, .58f, 1f)), RepeatMode.Reverse),
        label = "Light position"
    )
    Spacer(modifier.clipToBounds().drawWithCache {
        val edge = light.copy(alpha = 0f)
        val width = size.width * .45f
        val brush = Brush.horizontalGradient(listOf(edge, light, edge), endX = width)
        onDrawBehind {
            drawRoundRect(Color(0x21FFFFFF), cornerRadius = CornerRadius(size.height / 2))
            translate(left = slide.value * size.width) { drawRect(brush, size = Size(width, size.height)) }
        }
    })
}
