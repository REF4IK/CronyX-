package com.winlator.cmod.widget

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

internal data class PulseContourMetric(val label: String, val value: String)

private val Lime = Color(0xFFB6FA69)
private val Cyan = Color(0xFF69E5FF)
private val Divider = Color(0x30FFFFFF)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PulseContourOverlay(
    pulse: Boolean,
    fps: String?,
    frameTime: String?,
    frameHistory: () -> List<Float>,
    metrics: List<PulseContourMetric>,
    horizontal: Boolean,
    backgroundOpacity: Int,
    whiteFonts: Boolean,
    modifier: Modifier = Modifier,
) {
    val hasHeader = fps != null || frameTime != null
    if (!hasHeader && metrics.isEmpty()) return

    val opacity = (backgroundOpacity / 255f).coerceIn(0f, 1f)
    val shape = RoundedCornerShape(14.dp)
    val panel = if (pulse) Modifier
        .background(Color(0xFF0B1114).copy(alpha = opacity), shape)
        .border(1.dp, Color.White.copy(alpha = opacity * 0.32f), shape)
        .padding(horizontal = 12.dp, vertical = 7.dp)
    else Modifier.padding(3.dp)
    // У «Контура» вместо сплошной подложки затемняется обводка самих символов.
    val outline = if (pulse) null else Color(0xFF03111E).copy(alpha = opacity)
    val labelColor = when {
        whiteFonts -> Color.White
        pulse -> Color(0xFFB0BBC7)
        else -> Cyan
    }

    // Измеряем все строки до масштабирования: ядра и NeuralScale могут занять всю высоту.
    Layout(modifier = modifier, content = {
        Column(panel, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (hasHeader) {
                if (pulse) {
                    PulseHeader(fps, frameTime, frameHistory, whiteFonts, metrics.isNotEmpty())
                } else {
                    ContourHeader(fps, frameTime, frameHistory, labelColor, outline)
                }
            }
            if (metrics.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    maxItemsInEachRow = if (horizontal) 3 else 1,
                ) {
                    metrics.forEach { metric ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Readout(metric.label, 11, labelColor, outline)
                            Readout(metric.value, 12, Color.White, outline)
                            if (pulse && metric.value.endsWith('%')) {
                                val load = metric.value.dropLast(1).toFloatOrNull()
                                if (load != null) LoadBar(load, if (metric.label == "CPU") Cyan else Lime)
                            }
                        }
                    }
                }
            }
        }
    }) { measurables, constraints ->
        val width = constraints.maxWidth.coerceIn(300.dp.roundToPx(), 440.dp.roundToPx())
        val panelSize = measurables.single().measure(Constraints(maxWidth = width))
        val fit = minOf(1f, constraints.maxWidth.toFloat() / panelSize.width.coerceAtLeast(1),
            constraints.maxHeight.toFloat() / panelSize.height.coerceAtLeast(1))
        layout(
            constraints.constrainWidth(ceil(panelSize.width * fit).toInt()),
            constraints.constrainHeight(ceil(panelSize.height * fit).toInt()),
        ) {
            panelSize.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = fit
                scaleY = fit
            }
        }
    }
}

@Composable
private fun PulseHeader(
    fps: String?, frameTime: String?, frameHistory: () -> List<Float>, whiteFonts: Boolean, divider: Boolean,
) {
    val modifier = if (!divider) Modifier else Modifier.drawBehind {
        drawLine(Divider, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
    }.padding(bottom = 4.dp)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (fps != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Readout(fps, if ('→' in fps) 18 else 36, if (whiteFonts) Color.White else Lime, number = true)
                Readout("F P S", 10, if (whiteFonts) Color.White else Color(0xFFDAEBDF))
            }
        }
        if (frameTime != null) {
            if (fps != null) Spacer(Modifier.size(1.dp, 43.dp).background(Divider))
            Column {
                Readout(frameTime, 12, Color.White)
                HistoryGraph(frameHistory, Lime, grid = true, Modifier.width(119.dp))
            }
        }
    }
}

@Composable
private fun ContourHeader(
    fps: String?, frameTime: String?, frameHistory: () -> List<Float>, accent: Color, outline: Color?,
) {
    Column(Modifier.width(IntrinsicSize.Max)) {
        Row(
            Modifier.widthIn(min = if (frameTime != null) 166.dp else 0.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (fps != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Readout(fps, if ('→' in fps) 19 else 30, Color.White, outline, number = true)
                    Readout("FPS", 13, Color.White, outline)
                    if (frameTime != null) Spacer(Modifier.width(3.dp))
                }
            }
            if (frameTime != null) {
                Readout(frameTime, 13, accent, outline)
            }
        }
        if (frameTime != null) HistoryGraph(frameHistory, Cyan, grid = false, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Readout(text: String, size: Int, color: Color, outline: Color? = null, number: Boolean = false) {
    val style = TextStyle(
        fontFamily = if (number) FontFamily.SansSerif else FontFamily.Monospace,
        fontWeight = if (number) FontWeight.ExtraBold else FontWeight.Bold,
        fontSize = size.sp,
        lineHeight = (size + 2).sp,
    )
    Box {
        if (outline != null) {
            val stroke = with(LocalDensity.current) { 2.dp.toPx() }
            Text(text, color = outline, modifier = Modifier.clearAndSetSemantics {}, style = style.copy(
                drawStyle = Stroke(stroke, join = StrokeJoin.Round),
                shadow = Shadow(outline, Offset(0f, stroke / 2), stroke),
            ))
        }
        Text(text, color = color, style = style)
    }
}

@Composable
private fun LoadBar(percent: Float, color: Color) {
    val shape = RoundedCornerShape(50)
    Box(Modifier.size(28.dp, 4.dp).background(Color(0x26FFFFFF), shape)) {
        Spacer(Modifier.fillMaxHeight().fillMaxWidth((percent / 100f).coerceIn(0f, 1f)).background(color, shape))
    }
}

@Composable
private fun HistoryGraph(frameHistory: () -> List<Float>, color: Color, grid: Boolean, modifier: Modifier) {
    val path = remember { Path() }
    val gradient = remember(color) { Brush.verticalGradient(listOf(color.copy(alpha = 0.5f), Color.Transparent)) }
    Canvas(modifier.height(29.dp)) {
        if (grid) repeat(3) { i ->
            val y = size.height * (i + 1) / 3f
            drawLine(Color(0x19FFFFFF), Offset(0f, y), Offset(size.width, y), 0.8.dp.toPx())
        }
        val samples = frameHistory()
        if (samples.size < 2) return@Canvas
        val radius = 2.2.dp.toPx()
        val step = (size.width - 2 * radius).coerceAtLeast(0f) / samples.lastIndex
        val ceiling = (samples.maxOrNull() ?: 0f).coerceIn(24f, 100f) * 1.1f
        path.reset()
        var lastY = 0f
        samples.forEachIndexed { i, ms ->
            lastY = radius + (size.height - 2 * radius) * (1f - (ms / ceiling).coerceIn(0f, 1f))
            if (i == 0) path.moveTo(radius, lastY) else path.lineTo(radius + step * i, lastY)
        }
        val end = Offset(size.width - radius, lastY)
        if (!grid) drawPath(path, Color(0x9903111E), style = Stroke(3.dp.toPx(), join = StrokeJoin.Round))
        drawPath(path, color, style = Stroke(1.7.dp.toPx(), join = StrokeJoin.Round))
        path.lineTo(end.x, size.height)
        path.lineTo(radius, size.height)
        path.close()
        drawPath(path, gradient)
        drawCircle(color, radius, end)
    }
}
