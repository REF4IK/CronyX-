package com.winlator.cmod.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.core.SpatialUpscalerConfig
import com.winlator.cmod.ui.components.GlassSwitch
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassTitleColor

/** Edits the requested mode; the panel commits it through Activity only on OK. */
@Composable
internal fun SpatialUpscalerControls(
    mode: Int,
    supported: Boolean,
    blockedByNeuralScale: Boolean,
    onModeChange: (Int) -> Unit,
) {
    val checked = mode == SpatialUpscalerConfig.MODE_SGSR1
    val canEnable = supported && !blockedByNeuralScale
    // A saved request remains visible, and can still be turned off in a blocked session.
    val enabled = canEnable || checked
    val onCheckedChange: (Boolean) -> Unit = { requested ->
        if (!requested || canEnable) {
            onModeChange(if (requested) SpatialUpscalerConfig.MODE_SGSR1 else SpatialUpscalerConfig.MODE_OFF)
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GameSectionTitle(stringResource(R.string.spatial_upscaler_title))
        Row(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = enabled) { onCheckedChange(!checked) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.spatial_upscaler_sgsr1),
                color = glassTitleColor().copy(alpha = if (enabled) 1f else 0.38f),
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            GlassSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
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
