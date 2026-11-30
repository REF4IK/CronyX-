package com.winlator.cmod.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.inputcontrols.Binding

private data class KeyboardKey(
    val binding: Binding?,
    val label: String,
    val x: Float,
    val row: Float,
    val units: Float = 1f,
)

// Общая сетка ANSI TKL: основной блок 15u, зазор 0.5u, навигация 3u.
// null — физическая клавиша без поддержки в текущем движке ввода.
private val keyboardKeys = listOf(
    KeyboardKey(Binding.KEY_ESC, "Esc", 0f, 0f),
    KeyboardKey(Binding.KEY_F1, "F1", 2f, 0f),
    KeyboardKey(Binding.KEY_F2, "F2", 3f, 0f),
    KeyboardKey(Binding.KEY_F3, "F3", 4f, 0f),
    KeyboardKey(Binding.KEY_F4, "F4", 5f, 0f),
    KeyboardKey(Binding.KEY_F5, "F5", 6.5f, 0f),
    KeyboardKey(Binding.KEY_F6, "F6", 7.5f, 0f),
    KeyboardKey(Binding.KEY_F7, "F7", 8.5f, 0f),
    KeyboardKey(Binding.KEY_F8, "F8", 9.5f, 0f),
    KeyboardKey(Binding.KEY_F9, "F9", 11f, 0f),
    KeyboardKey(Binding.KEY_F10, "F10", 12f, 0f),
    KeyboardKey(Binding.KEY_F11, "F11", 13f, 0f),
    KeyboardKey(Binding.KEY_F12, "F12", 14f, 0f),
    KeyboardKey(Binding.KEY_PRTSCN, "PrtSc", 15.5f, 0f),
    KeyboardKey(Binding.KEY_SCROLL_LOCK, "Scroll\nLock", 16.5f, 0f),
    KeyboardKey(null, "Pause", 17.5f, 0f),

    KeyboardKey(Binding.KEY_GRAVE, "`", 0f, 1.35f),
    KeyboardKey(Binding.KEY_1, "1", 1f, 1.35f),
    KeyboardKey(Binding.KEY_2, "2", 2f, 1.35f),
    KeyboardKey(Binding.KEY_3, "3", 3f, 1.35f),
    KeyboardKey(Binding.KEY_4, "4", 4f, 1.35f),
    KeyboardKey(Binding.KEY_5, "5", 5f, 1.35f),
    KeyboardKey(Binding.KEY_6, "6", 6f, 1.35f),
    KeyboardKey(Binding.KEY_7, "7", 7f, 1.35f),
    KeyboardKey(Binding.KEY_8, "8", 8f, 1.35f),
    KeyboardKey(Binding.KEY_9, "9", 9f, 1.35f),
    KeyboardKey(Binding.KEY_0, "0", 10f, 1.35f),
    KeyboardKey(Binding.KEY_MINUS, "−", 11f, 1.35f),
    KeyboardKey(Binding.KEY_EQUAL, "+\n=", 12f, 1.35f),
    KeyboardKey(Binding.KEY_BKSP, "Backspace", 13f, 1.35f, 2f),
    KeyboardKey(Binding.KEY_INSERT, "Insert", 15.5f, 1.35f),
    KeyboardKey(Binding.KEY_HOME, "Home", 16.5f, 1.35f),
    KeyboardKey(Binding.KEY_PG_UP, "PgUp", 17.5f, 1.35f),

    KeyboardKey(Binding.KEY_TAB, "Tab", 0f, 2.35f, 1.5f),
    KeyboardKey(Binding.KEY_Q, "Q", 1.5f, 2.35f),
    KeyboardKey(Binding.KEY_W, "W", 2.5f, 2.35f),
    KeyboardKey(Binding.KEY_E, "E", 3.5f, 2.35f),
    KeyboardKey(Binding.KEY_R, "R", 4.5f, 2.35f),
    KeyboardKey(Binding.KEY_T, "T", 5.5f, 2.35f),
    KeyboardKey(Binding.KEY_Y, "Y", 6.5f, 2.35f),
    KeyboardKey(Binding.KEY_U, "U", 7.5f, 2.35f),
    KeyboardKey(Binding.KEY_I, "I", 8.5f, 2.35f),
    KeyboardKey(Binding.KEY_O, "O", 9.5f, 2.35f),
    KeyboardKey(Binding.KEY_P, "P", 10.5f, 2.35f),
    KeyboardKey(Binding.KEY_BRACKET_LEFT, "[", 11.5f, 2.35f),
    KeyboardKey(Binding.KEY_BRACKET_RIGHT, "]", 12.5f, 2.35f),
    KeyboardKey(Binding.KEY_BACKSLASH, "\\", 13.5f, 2.35f, 1.5f),
    KeyboardKey(Binding.KEY_DEL, "Delete", 15.5f, 2.35f),
    KeyboardKey(Binding.KEY_END, "End", 16.5f, 2.35f),
    KeyboardKey(Binding.KEY_PG_DOWN, "PgDn", 17.5f, 2.35f),

    KeyboardKey(Binding.KEY_CAPS_LOCK, "Caps Lock", 0f, 3.35f, 1.75f),
    KeyboardKey(Binding.KEY_A, "A", 1.75f, 3.35f),
    KeyboardKey(Binding.KEY_S, "S", 2.75f, 3.35f),
    KeyboardKey(Binding.KEY_D, "D", 3.75f, 3.35f),
    KeyboardKey(Binding.KEY_F, "F", 4.75f, 3.35f),
    KeyboardKey(Binding.KEY_G, "G", 5.75f, 3.35f),
    KeyboardKey(Binding.KEY_H, "H", 6.75f, 3.35f),
    KeyboardKey(Binding.KEY_J, "J", 7.75f, 3.35f),
    KeyboardKey(Binding.KEY_K, "K", 8.75f, 3.35f),
    KeyboardKey(Binding.KEY_L, "L", 9.75f, 3.35f),
    KeyboardKey(Binding.KEY_SEMICOLON, ";", 10.75f, 3.35f),
    KeyboardKey(Binding.KEY_APOSTROPHE, "'", 11.75f, 3.35f),
    KeyboardKey(Binding.KEY_ENTER, "Enter", 12.75f, 3.35f, 2.25f),

    KeyboardKey(Binding.KEY_SHIFT_L, "L Shift", 0f, 4.35f, 2.25f),
    KeyboardKey(Binding.KEY_Z, "Z", 2.25f, 4.35f),
    KeyboardKey(Binding.KEY_X, "X", 3.25f, 4.35f),
    KeyboardKey(Binding.KEY_C, "C", 4.25f, 4.35f),
    KeyboardKey(Binding.KEY_V, "V", 5.25f, 4.35f),
    KeyboardKey(Binding.KEY_B, "B", 6.25f, 4.35f),
    KeyboardKey(Binding.KEY_N, "N", 7.25f, 4.35f),
    KeyboardKey(Binding.KEY_M, "M", 8.25f, 4.35f),
    KeyboardKey(Binding.KEY_COMMA, ",", 9.25f, 4.35f),
    KeyboardKey(Binding.KEY_PERIOD, ".", 10.25f, 4.35f),
    KeyboardKey(Binding.KEY_SLASH, "/", 11.25f, 4.35f),
    KeyboardKey(Binding.KEY_SHIFT_R, "R Shift", 12.25f, 4.35f, 2.75f),
    KeyboardKey(Binding.KEY_UP, "↑", 16.5f, 4.35f),

    KeyboardKey(Binding.KEY_CTRL_L, "L Ctrl", 0f, 5.35f, 1.25f),
    KeyboardKey(null, "Win", 1.25f, 5.35f, 1.25f),
    KeyboardKey(Binding.KEY_ALT_L, "L Alt", 2.5f, 5.35f, 1.25f),
    KeyboardKey(Binding.KEY_SPACE, "Space", 3.75f, 5.35f, 6.25f),
    KeyboardKey(Binding.KEY_ALT_R, "R Alt", 10f, 5.35f, 1.25f),
    KeyboardKey(null, "Win", 11.25f, 5.35f, 1.25f),
    KeyboardKey(null, "Fn", 12.5f, 5.35f, 1.25f),
    KeyboardKey(Binding.KEY_CTRL_R, "R Ctrl", 13.75f, 5.35f, 1.25f),
    KeyboardKey(Binding.KEY_LEFT, "←", 15.5f, 5.35f),
    KeyboardKey(Binding.KEY_DOWN, "↓", 16.5f, 5.35f),
    KeyboardKey(Binding.KEY_RIGHT, "→", 17.5f, 5.35f),
)

@Composable
internal fun KeyboardBindingLayout(current: Binding, onClick: (Binding) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // На узком экране сохраняем форму клавиатуры и даём горизонтальную прокрутку.
        val keyboardWidth = maxOf(maxWidth, 640.dp)
        val keyPitch = keyboardWidth / 18.5f
        val rowPitch = (keyPitch * 0.85f).coerceIn(34.dp, 48.dp)
        val gap = 3.dp
        val shape = RoundedCornerShape(5.dp)

        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Box(Modifier.width(keyboardWidth).height(rowPitch * 6.35f)) {
                keyboardKeys.forEach { key ->
                    val binding = key.binding
                    val accent = binding != null && binding == current
                    Box(
                        modifier = Modifier
                            .absoluteOffset(x = keyPitch * key.x + gap / 2, y = rowPitch * key.row)
                            .size(width = keyPitch * key.units - gap, height = rowPitch - gap)
                            .clip(shape)
                            .background(if (accent) Color(0xff11a9ef) else Color(0xff353535))
                            .border(1.dp, if (accent) Color(0xff5bdcff) else Color(0xff444444), shape)
                            .semantics { selected = accent }
                            .clickable(enabled = binding != null, role = Role.Button) {
                                binding?.let(onClick)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = key.label,
                            color = Color.White.copy(alpha = if (binding != null) 1f else 0.35f),
                            fontSize = if (key.units == 1f && key.label.length > 4) 8.sp else 10.sp,
                            lineHeight = 11.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}
