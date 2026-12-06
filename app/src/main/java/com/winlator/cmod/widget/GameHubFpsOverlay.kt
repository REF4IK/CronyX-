package com.winlator.cmod.widget

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

internal data class GameHubMetric(val label: String, val value: String, val color: Color)

/** Компактная панель с общей для счётчика настройкой ориентации. */
@Composable
internal fun GameHubFpsOverlay(
    metrics: List<GameHubMetric>,
    frameTimeHistory: List<Float>,
    historyStartIndex: () -> Int,
    horizontalLayout: Boolean,
    showGraph: Boolean,
    backgroundOpacity: Int,
    whiteFonts: Boolean,
    modifier: Modifier = Modifier,
) {
    if (metrics.isEmpty() && !showGraph) return

    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xFF101012).copy(alpha = (backgroundOpacity / 255f).coerceIn(0f, 1f)))
            .border(0.75.dp, Color(0xFF424247).copy(alpha = 0.7f), shape)
            .padding(horizontal = 7.dp, vertical = 4.dp),
    ) {
        // Сначала измеряем естественную ширину содержимого, затем вписываем без обрезки.
        // Масштаб самого FrameRating и его перетаскивание остаются общими для всех стилей.
        Layout(content = {
            if (horizontalLayout) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    metrics.forEachIndexed { index, metric ->
                        if (index > 0) GameHubSeparator()
                        GameHubMetricText(metric, whiteFonts)
                    }
                    if (showGraph) {
                        if (metrics.isNotEmpty()) GameHubSeparator()
                        GameHubFrameTimeGraph(frameTimeHistory, historyStartIndex)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    metrics.forEach { metric -> GameHubMetricText(metric, whiteFonts) }
                    if (showGraph) GameHubFrameTimeGraph(frameTimeHistory, historyStartIndex)
                }
            }
        }) { measurables, constraints ->
            val row = measurables.single().measure(Constraints())
            val fit = minOf(1f, constraints.maxWidth.toFloat() / row.width.coerceAtLeast(1))
            val width = constraints.constrainWidth(ceil(row.width * fit).toInt())
            val height = constraints.constrainHeight(ceil(row.height * fit).toInt())
            layout(width, height) {
                row.placeWithLayer(0, 0) {
                    scaleX = fit
                    scaleY = fit
                    transformOrigin = TransformOrigin(0f, 0f)
                }
            }
        }
    }
}

@Composable
private fun GameHubMetricText(metric: GameHubMetric, whiteFonts: Boolean) {
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = if (whiteFonts) Color.White else metric.color)) {
                append(metric.label)
            }
            if (metric.label.isNotEmpty() && metric.value.isNotEmpty()) append(' ')
            val valueColor = when {
                whiteFonts -> Color.White
                metric.label.isEmpty() -> metric.color
                else -> Color(0xFFCCCCD0)
            }
            withStyle(SpanStyle(color = valueColor)) { append(metric.value) }
        },
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun GameHubSeparator() {
    Spacer(
        Modifier
            .padding(horizontal = 5.dp)
            .size(width = 1.dp, height = 14.dp)
            .background(Color(0xFF505055).copy(alpha = 0.8f)),
    )
}

@Composable
private fun GameHubFrameTimeGraph(frameTimeHistory: List<Float>, historyStartIndex: () -> Int) {
    Canvas(Modifier.size(width = 68.dp, height = 16.dp)) {
        val count = frameTimeHistory.size
        if (count < 2) return@Canvas

        val lineWidth = 1.5.dp.toPx()
        val inset = lineWidth / 2
        val graphWidth = (size.width - lineWidth).coerceAtLeast(0f)
        val graphHeight = (size.height - lineWidth).coerceAtLeast(0f)
        val ceiling = maxOf(50f, frameTimeHistory.maxOrNull() ?: 50f) * 1.1f
        val step = graphWidth / (count - 1)
        // Чтение индекса внутри Canvas обновляет только график, без пересборки текста на каждый кадр.
        val start = historyStartIndex()
        val path = Path()
        repeat(count) { index ->
            val frameTimeMs = frameTimeHistory[(start + index) % count]
            val point = Offset(
                x = inset + index * step,
                y = inset + graphHeight * (1f - (frameTimeMs / ceiling).coerceIn(0f, 1f)),
            )
            if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
        }
        drawPath(
            path = path,
            color = Color(0xFF19E533),
            style = Stroke(width = lineWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
