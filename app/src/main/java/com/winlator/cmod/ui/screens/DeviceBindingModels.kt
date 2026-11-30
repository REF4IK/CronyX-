package com.winlator.cmod.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.inputcontrols.Binding

private val modelBody = Color(0xff252a34)
private val modelOutline = Color(0xff697384)
private val modelControl = Color(0xff363e4c)
private val modelAccent = Color(0xff11a9ef)

private val mouseLeftShape = GenericShape { size, _ ->
    moveTo(0f, size.height)
    lineTo(size.width, size.height)
    lineTo(size.width, 0f)
    cubicTo(size.width * 0.25f, 0f, 0f, size.height * 0.28f, 0f, size.height * 0.8f)
    close()
}
private val mouseRightShape = GenericShape { size, _ ->
    moveTo(0f, 0f)
    cubicTo(size.width * 0.75f, 0f, size.width, size.height * 0.28f, size.width, size.height * 0.8f)
    lineTo(size.width, size.height)
    lineTo(0f, size.height)
    close()
}

private data class ModelControl(
    val binding: Binding,
    val label: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val shape: Shape = RoundedCornerShape(7.dp),
    val color: Color = modelControl,
    val descriptionRes: Int? = null,
)

// Координаты корпуса и интерактивных зон используют одну систему: 420 × 300.
private val mouseControls = listOf(
    ModelControl(Binding.MOUSE_LEFT_BUTTON, "LMB", 106f, 25f, 82f, 110f,
        shape = mouseLeftShape, descriptionRes = R.string.mouse_left_button_short),
    ModelControl(Binding.MOUSE_RIGHT_BUTTON, "RMB", 232f, 25f, 82f, 110f,
        shape = mouseRightShape, descriptionRes = R.string.mouse_right_button_short),
    ModelControl(Binding.MOUSE_SCROLL_UP, "↑", 192f, 44f, 36f, 30f,
        descriptionRes = R.string.mouse_scroll_up_short),
    ModelControl(Binding.MOUSE_MIDDLE_BUTTON, "MMB", 192f, 76f, 36f, 36f,
        descriptionRes = R.string.mouse_middle_button_short),
    ModelControl(Binding.MOUSE_SCROLL_DOWN, "↓", 192f, 114f, 36f, 30f,
        descriptionRes = R.string.mouse_scroll_down_short),
    ModelControl(Binding.MOUSE_MOVE_UP, "↑", 190f, 150f, 40f, 36f,
        shape = CircleShape, descriptionRes = R.string.move_up_short),
    ModelControl(Binding.MOUSE_MOVE_LEFT, "←", 148f, 188f, 40f, 36f,
        shape = CircleShape, descriptionRes = R.string.move_left_short),
    ModelControl(Binding.MOUSE_MOVE_RIGHT, "→", 232f, 188f, 40f, 36f,
        shape = CircleShape, descriptionRes = R.string.move_right_short),
    ModelControl(Binding.MOUSE_MOVE_DOWN, "↓", 190f, 226f, 40f, 36f,
        shape = CircleShape, descriptionRes = R.string.move_down_short),
)

// Вид сверху: плечевые кнопки, крестовина, ABXY, два стика с направлениями и L3/R3.
private val gamepadControls = listOf(
    ModelControl(Binding.GAMEPAD_BUTTON_L2, "LT", 95f, 12f, 100f, 30f),
    ModelControl(Binding.GAMEPAD_BUTTON_L1, "LB", 82f, 46f, 126f, 30f),
    ModelControl(Binding.GAMEPAD_BUTTON_R2, "RT", 445f, 12f, 100f, 30f),
    ModelControl(Binding.GAMEPAD_BUTTON_R1, "RB", 432f, 46f, 126f, 30f),
    ModelControl(Binding.GAMEPAD_DPAD_UP, "↑", 130f, 86f, 34f, 34f),
    ModelControl(Binding.GAMEPAD_DPAD_LEFT, "←", 94f, 121f, 34f, 34f),
    ModelControl(Binding.GAMEPAD_DPAD_RIGHT, "→", 166f, 121f, 34f, 34f),
    ModelControl(Binding.GAMEPAD_DPAD_DOWN, "↓", 130f, 156f, 34f, 34f),
    ModelControl(Binding.GAMEPAD_BUTTON_SELECT, "SELECT", 264f, 111f, 48f, 30f),
    ModelControl(Binding.GAMEPAD_BUTTON_START, "START", 328f, 111f, 48f, 30f),
    ModelControl(Binding.GAMEPAD_BUTTON_Y, "Y", 473f, 85f, 40f, 40f,
        shape = CircleShape, color = Color(0xffd9b936)),
    ModelControl(Binding.GAMEPAD_BUTTON_X, "X", 433f, 125f, 40f, 40f,
        shape = CircleShape, color = Color(0xff3487cf)),
    ModelControl(Binding.GAMEPAD_BUTTON_B, "B", 513f, 125f, 40f, 40f,
        shape = CircleShape, color = Color(0xffd25159)),
    ModelControl(Binding.GAMEPAD_BUTTON_A, "A", 473f, 165f, 40f, 40f,
        shape = CircleShape, color = Color(0xff57a76a)),
    ModelControl(Binding.GAMEPAD_BUTTON_L3, "L3", 224f, 206f, 36f, 36f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_LEFT_THUMB_UP, "↑", 226f, 172f, 32f, 30f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_LEFT_THUMB_LEFT, "←", 190f, 208f, 30f, 32f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_LEFT_THUMB_RIGHT, "→", 264f, 208f, 30f, 32f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_LEFT_THUMB_DOWN, "↓", 226f, 246f, 32f, 30f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_BUTTON_R3, "R3", 380f, 206f, 36f, 36f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_RIGHT_THUMB_UP, "↑", 382f, 172f, 32f, 30f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_RIGHT_THUMB_LEFT, "←", 346f, 208f, 30f, 32f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_RIGHT_THUMB_RIGHT, "→", 420f, 208f, 30f, 32f, shape = CircleShape),
    ModelControl(Binding.GAMEPAD_RIGHT_THUMB_DOWN, "↓", 382f, 246f, 32f, 30f, shape = CircleShape),
)

@Composable
internal fun MouseBindingModel(current: Binding, onClick: (Binding) -> Unit, modifier: Modifier = Modifier) {
    DeviceBindingModel(current, onClick, mouseControls, 420f, 300f, modifier) { drawMouseBody() }
}

@Composable
internal fun GamepadBindingModel(current: Binding, onClick: (Binding) -> Unit, modifier: Modifier = Modifier) {
    DeviceBindingModel(current, onClick, gamepadControls, 640f, 340f, modifier) { drawGamepadBody() }
}

@Composable
private fun DeviceBindingModel(
    current: Binding,
    onClick: (Binding) -> Unit,
    controls: List<ModelControl>,
    designWidth: Float,
    designHeight: Float,
    modifier: Modifier,
    drawBody: DrawScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val modelWidth = minOf(maxWidth, maxHeight * (designWidth / designHeight))
        val unit = modelWidth / designWidth
        Box(Modifier.align(Alignment.Center).size(modelWidth, unit * designHeight)) {
            Canvas(Modifier.matchParentSize()) {
                withTransform({
                    scale(size.width / designWidth, size.height / designHeight, pivot = Offset.Zero)
                }) { drawBody() }
            }
            controls.forEach { control ->
                val accent = control.binding == current
                val description = control.descriptionRes?.let { stringResource(it) } ?: control.binding.toString()
                val fontSize = (minOf(control.width, control.height) * unit.value * 0.38f)
                    .coerceIn(9f, if (control.label.length > 2) 11f else 16f).sp
                Box(
                    modifier = Modifier
                        .absoluteOffset(x = unit * control.x, y = unit * control.y)
                        .size(unit * control.width, unit * control.height)
                        .clip(control.shape)
                        .background(if (accent) modelAccent else control.color)
                        .border(if (accent) 2.dp else 1.dp,
                            if (accent) Color(0xff9ae9ff) else modelOutline, control.shape)
                        .semantics {
                            contentDescription = description
                            selected = accent
                        }
                        .clickable(role = Role.Button) { onClick(control.binding) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = control.label,
                        color = if (control.binding == Binding.GAMEPAD_BUTTON_Y && !accent) Color(0xff20242c) else Color.White,
                        fontSize = fontSize,
                        lineHeight = fontSize * 1.1f,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawMouseBody() {
    val body = Path().apply {
        moveTo(210f, 14f)
        cubicTo(145f, 14f, 100f, 50f, 100f, 118f)
        lineTo(100f, 198f)
        cubicTo(100f, 258f, 145f, 286f, 210f, 286f)
        cubicTo(275f, 286f, 320f, 258f, 320f, 198f)
        lineTo(320f, 118f)
        cubicTo(320f, 50f, 275f, 14f, 210f, 14f)
        close()
    }
    drawLine(modelOutline, Offset(210f, 0f), Offset(210f, 14f), strokeWidth = 4f)
    drawPath(body, modelBody)
    drawPath(body, modelOutline, style = Stroke(2f))
    drawLine(modelOutline, Offset(106f, 141f), Offset(187f, 141f), strokeWidth = 1.5f)
    drawLine(modelOutline, Offset(233f, 141f), Offset(314f, 141f), strokeWidth = 1.5f)
    drawCircle(modelOutline, radius = 8f, center = Offset(210f, 206f), style = Stroke(1.5f))
}

private fun DrawScope.drawGamepadBody() {
    val body = Path().apply {
        moveTo(170f, 74f)
        cubicTo(125f, 50f, 76f, 62f, 58f, 97f)
        cubicTo(38f, 149f, 18f, 212f, 14f, 280f)
        cubicTo(10f, 320f, 28f, 334f, 50f, 326f)
        cubicTo(76f, 315f, 112f, 270f, 147f, 235f)
        cubicTo(213f, 315f, 427f, 315f, 493f, 235f)
        cubicTo(528f, 270f, 564f, 315f, 590f, 326f)
        cubicTo(612f, 334f, 630f, 320f, 626f, 280f)
        cubicTo(622f, 212f, 602f, 149f, 582f, 97f)
        cubicTo(564f, 62f, 515f, 50f, 470f, 74f)
        cubicTo(410f, 92f, 230f, 92f, 170f, 74f)
        close()
    }
    drawPath(body, modelBody)
    drawPath(body, modelOutline, style = Stroke(2f))
    drawCircle(Color(0xff1b2028), radius = 62f, center = Offset(147f, 138f))
    drawRect(modelControl, topLeft = Offset(127f, 118f), size = Size(40f, 40f))
    drawCircle(Color(0xff1b2028), radius = 64f, center = Offset(493f, 145f))
    for (x in listOf(242f, 398f)) {
        drawCircle(Color(0xff171c24), radius = 57f, center = Offset(x, 224f))
        drawCircle(modelOutline, radius = 57f, center = Offset(x, 224f), style = Stroke(2f))
    }
    drawCircle(modelOutline, radius = 12f, center = Offset(320f, 174f), style = Stroke(2f))
    drawCircle(modelAccent, radius = 3f, center = Offset(320f, 174f))
}
