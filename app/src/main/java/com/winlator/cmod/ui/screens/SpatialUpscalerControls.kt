package com.winlator.cmod.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringArrayResource
import com.winlator.cmod.renderer.VulkanRenderer
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.core.SpatialUpscalerConfig
import com.winlator.cmod.ui.components.glassDescColor
import kotlin.math.roundToInt

/** Edits the requested mode; the panel commits it through Activity only on OK. */
@Composable
internal fun SpatialUpscalerControls(
    renderer: VulkanRenderer?,
    mode: Int,
    supported: Boolean,
    blockedByNeuralScale: Boolean,
    onModeChange: (Int) -> Unit,
    sharpness: Int, onSharpness: (Int) -> Unit,
) {
    val canEnable = supported && !blockedByNeuralScale
    val labels = listOf(stringResource(R.string.off), stringResource(R.string.spatial_upscaler_sgsr1),
        "Snapdragon GSR 1 HQ", "AMD FSR 1.0 (EASU + RCAS)", "NVIDIA Image Scaling (NIS)",
        "AMD RCAS", "AMD CAS")

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SpinnerRow(stringResource(R.string.spatial_upscaler_title),
            if (canEnable) labels else labels.take(1), labels[mode]) { onModeChange(labels.indexOf(it)) }
        if (canEnable && mode != SpatialUpscalerConfig.MODE_OFF) {
            var frame by remember(renderer, mode) { mutableStateOf<List<Int>?>(null) }
            LaunchedEffect(renderer, mode) {
                while (renderer != null) {
                    frame = renderer.spatialStatus()?.takeIf { it[0] == mode }?.toList()
                    delay(300)
                }
            }
            val info = frame
            val status = stringArrayResource(R.array.spatial_status)[info?.get(1) ?: 0]
            Text(status, color = glassDescColor(), fontSize = 13.sp)
            if (info != null && info[2] > 0 && info[3] > 0) {
                val x = info[4].toFloat() / info[2]
                val y = info[5].toFloat() / info[3]
                val scale = if (kotlin.math.abs(x-y) < 0.005f) "%.2f×".format(x) else "%.2f× / %.2f×".format(x,y)
                Text("${info[2]} × ${info[3]} → ${info[4]} × ${info[5]}   ·   $scale", color = glassDescColor(), fontSize = 12.sp)
            }
            if (mode == SpatialUpscalerConfig.MODE_FSR) {
                Text(stringResource(R.string.spatial_fsr), color = glassDescColor(), fontSize = 12.sp)
            }
            GameSliderRow(stringResource(R.string.spatial_sharpness), "$sharpness%", sharpness.toFloat(),
                { onSharpness(it.roundToInt()) })
        }
        if (!supported) {
            Text(
                text = stringResource(R.string.spatial_upscaler_requires_vulkan_x11),
                color = glassDescColor(),
                fontSize = 12.sp,
            )
        }
        if (blockedByNeuralScale) {
            Text(
                text = stringResource(R.string.spatial_upscaler_neuralscale_conflict),
                color = glassDescColor(),
                fontSize = 12.sp,
            )
        }
    }
}
