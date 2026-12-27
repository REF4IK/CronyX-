package com.winlator.cmod.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassIsDark

@Composable
internal fun ContainerCreationDialog(title: String, name: String) {
    val dark = glassIsDark()
    val accent = if (dark) Color(0xFFDDDDDD) else Color(0xFF285FD5)
    val ink = if (dark) Color(0xFFF5F5F5) else Color(0xFF161922)
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 380.dp).fillMaxWidth(0.88f),
            shape = RoundedCornerShape(GlassTokens.CardRadius),
            color = if (dark) Color(0xED202020) else Color(0xECF4FAFF),
            border = BorderStroke(1.dp, Color.White.copy(alpha = if (dark) 0.22f else 1f)),
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Canvas(Modifier.size(80.dp)) {
                    val unit = size.minDimension / 48f
                    fun face(color: Color, vararg points: Int) {
                        val path = Path().apply {
                            moveTo(points[0] * unit, points[1] * unit)
                            for (i in 2 until points.size step 2) lineTo(points[i] * unit, points[i + 1] * unit)
                            close()
                        }
                        drawPath(path, color)
                    }
                    face(accent.copy(alpha = 0.18f), 24, 2, 44, 13, 24, 24, 4, 13)
                    face(accent.copy(alpha = 0.55f), 3, 16, 22, 27, 22, 47, 3, 36)
                    face(accent, 45, 16, 26, 27, 26, 47, 45, 36)
                }
                Spacer(Modifier.height(14.dp))
                Text(title, color = ink, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, textAlign = TextAlign.Center)
                if (name.isNotBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(name, color = ink.copy(alpha = 0.76f), fontSize = 14.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

