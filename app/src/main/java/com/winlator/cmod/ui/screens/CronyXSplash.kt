package com.winlator.cmod.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.rotateRad
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun CronyXSplash(onFinished: () -> Unit) {
    val brand = ImageBitmap.imageResource(R.drawable.cronyx_splash)
    val clock = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        clock.animateTo(2.55f, tween(2550, easing = LinearEasing))
        onFinished()
    }
    Canvas(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = 1f - progress(clock.value, 2.23f, .32f) }
            .background(Color(0xFFF6F9FF))
            .pointerInput(Unit) {
                // Don't pass taps through to the menu while the splash covers it.
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
    ) {
        val time = clock.value
        val unit = minOf(size.width / 400f, size.height / 340f, 1.25.dp.toPx())
        translate(center.x, center.y - 24f * unit) {
            scale(unit, pivot = Offset.Zero) {
                // Four adjacent crops of the original 320 × 320 mark in log.png.
                for (i in 0..3) {
                    val p = progress(time, .09f + .11f * i, .79f)
                    if (p == 0f) continue
                    val column = i % 2
                    val row = i / 2
                    val x = (column * 80 - 40) * (1 + 4 * (1 - p))
                    val y = (row * 80 - 40) * (1 + 7 * (1 - p))
                    translate(x, y) {
                        rotateRad((1 - p) * (2 * column - 1), Offset.Zero) {
                            scale(p + .1f * sin(PI.toFloat() * p), pivot = Offset.Zero) {
                                drawImage(
                                    brand, IntOffset(144 + column * 160, 180 + row * 160), IntSize(160, 160),
                                    IntOffset(-40, -40), IntSize(80, 80), alpha = p
                                )
                            }
                        }
                    }
                }
                val reveal = progress(time, 1.28f, .61f)
                translate(top = 135f + 14f * (1 - reveal)) {
                    drawImage(
                        brand, IntOffset(504, 262), IntSize(768, 196),
                        IntOffset(-108, -28), IntSize(216, 55), alpha = reveal
                    )
                }
            }
        }
    }
}

private fun progress(time: Float, start: Float, duration: Float): Float {
    val x = ((time - start) / duration).coerceIn(0f, 1f)
    return x * x * (3 - 2 * x)
}
