package com.winlator.cmod.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.winlator.cmod.R
import com.winlator.cmod.XServerDisplayActivity
import com.winlator.cmod.core.Fsr4NpuManager
import com.winlator.cmod.ui.components.GlassPill
import com.winlator.cmod.ui.components.GlassSolidPill
import com.winlator.cmod.ui.components.GlassSwitch
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassSliderColors
import com.winlator.cmod.ui.components.glassTitleColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private data class NeuralScaleLiveControls(
    val status: Fsr4NpuManager.LiveStatus,
    val enabled: Boolean,
    val engine: String,
    val npuSync: String,
    val sharpnessPct: Int,
    val antiThrottle: Boolean,
    val savedPower: String,
)

/**
 * Activity owns live control writes and shortcut/container persistence.
 * Power is a launch-time environment setting: get/setFsr4NpuSavedPower never
 * claims to change the power profile of the running process.
 */
@Composable
fun XPanelNeuralScale(activity: XServerDisplayActivity, onDismiss: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var controls by remember(activity) { mutableStateOf<NeuralScaleLiveControls?>(null) }
    var readFailed by remember(activity) { mutableStateOf(false) }
    var writeFailed by remember(activity) { mutableStateOf(false) }
    var controlRevision by remember(activity) { mutableIntStateOf(0) }
    var sharpnessDraft by remember(activity) { mutableFloatStateOf(0f) }
    var editingSharpness by remember(activity) { mutableStateOf(false) }

    LaunchedEffect(activity, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val revision = controlRevision
                try {
                    // No status-file reads on the UI thread; poll only while this panel is visible.
                    val current = withContext(Dispatchers.IO) {
                        NeuralScaleLiveControls(
                            status = activity.getFsr4NpuLiveStatus(),
                            enabled = activity.isFsr4NpuLiveEnabled(),
                            engine = Fsr4NpuManager.normalizeEngine(activity.getFsr4NpuLiveEngine()),
                            npuSync = Fsr4NpuManager.normalizeNpuSync(activity.getFsr4NpuLiveNpuSync()),
                            sharpnessPct = activity.getFsr4NpuLiveSharpnessPct().coerceIn(0, 100),
                            antiThrottle = activity.getFsr4NpuLiveAntiThrottle(),
                            savedPower = Fsr4NpuManager.normalizePower(activity.getFsr4NpuSavedPower()),
                        )
                    }
                    // A read started before a live change must not restore the previous value.
                    if (revision == controlRevision) {
                        controls = current
                        readFailed = false
                        if (!editingSharpness) sharpnessDraft = current.sharpnessPct.toFloat()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    readFailed = true
                }
                delay(1000L)
            }
        }
    }

    fun applyChange(
        update: (NeuralScaleLiveControls) -> NeuralScaleLiveControls,
        write: () -> Unit,
    ) {
        val current = controls ?: return
        controlRevision++
        try {
            // Activity setters also notify the game/HUD and therefore run on the UI thread.
            write()
            controls = update(current)
            writeFailed = false
        } catch (_: Exception) {
            writeFailed = true
            editingSharpness = false
            sharpnessDraft = current.sharpnessPct.toFloat()
        }
    }

    val current = controls
    val status = current?.status?.takeUnless { readFailed }
    val canEdit = current != null && !readFailed
    val canControlLive = canEdit && status?.configured == true
    val backendOptions = listOf(
        Fsr4NpuManager.BACKEND_AUTO to stringResource(R.string.neuralscale_game_auto),
        Fsr4NpuManager.BACKEND_FSR4_1_LITE_NPU to "FSR 4.1.2 Lite (NPU)",
        Fsr4NpuManager.BACKEND_FSR4_1_LITE_GPU to "FSR 4.1.2 Lite (GPU)",
        Fsr4NpuManager.BACKEND_FSR3_GPU to "FSR 3.1 (GPU)",
        Fsr4NpuManager.BACKEND_SGSR2_GPU to "SGSR 2 (GPU)",
    )
    val syncOptions = listOf(
        Fsr4NpuManager.SYNC_ASYNC to stringResource(R.string.neuralscale_game_async),
        Fsr4NpuManager.SYNC_SYNC to stringResource(R.string.neuralscale_game_sync),
    )
    val powerOptions = listOf(
        Fsr4NpuManager.POWER_BALANCED to stringResource(R.string.neuralscale_game_power_balanced),
        Fsr4NpuManager.POWER_LOW to stringResource(R.string.neuralscale_game_power_low),
        Fsr4NpuManager.POWER_BURST to stringResource(R.string.neuralscale_game_power_burst),
        Fsr4NpuManager.POWER_TURBO to stringResource(R.string.neuralscale_game_power_turbo),
    )

    GamePanelShell(
        footer = {
            GlassSolidPill(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        },
    ) { bottomPadding ->
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GameSectionTitle(stringResource(R.string.neuralscale_game_title))
            NeuralScaleNote(stringResource(R.string.neuralscale_game_live_hint))
            if (writeFailed) {
                Text(
                    stringResource(R.string.neuralscale_game_write_failed),
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                )
            }
            if (status != null && !status.configured) {
                NeuralScaleNote(stringResource(R.string.neuralscale_game_launch_required))
            }

            NeuralScaleSwitch(
                label = stringResource(R.string.neuralscale_game_enabled),
                checked = current?.enabled == true,
                enabled = canControlLive,
                onCheckedChange = { value ->
                    applyChange({ it.copy(enabled = value) }) { activity.setFsr4NpuLiveEnabled(value) }
                },
            )
            NeuralScaleChoice(
                label = stringResource(R.string.neuralscale_game_backend),
                options = backendOptions,
                selected = current?.engine,
                enabled = canControlLive,
                onSelected = { value ->
                    applyChange({ it.copy(engine = value) }) { activity.setFsr4NpuLiveEngine(value) }
                },
            )
            NeuralScaleChoice(
                label = stringResource(R.string.neuralscale_game_npu_sync),
                options = syncOptions,
                selected = current?.npuSync,
                enabled = canControlLive,
                onSelected = { value ->
                    applyChange({ it.copy(npuSync = value) }) { activity.setFsr4NpuLiveNpuSync(value) }
                },
            )
            NeuralScaleNote(stringResource(R.string.neuralscale_game_npu_sync_hint))

            Column(Modifier.fillMaxWidth()) {
                NeuralScaleValue(
                    label = stringResource(R.string.neuralscale_game_sharpness),
                    value = current?.let { "${sharpnessDraft.roundToInt()}%" } ?: "—",
                )
                Slider(
                    value = sharpnessDraft,
                    onValueChange = {
                        editingSharpness = true
                        sharpnessDraft = it
                    },
                    onValueChangeFinished = {
                        val value = sharpnessDraft.roundToInt().coerceIn(0, 100)
                        applyChange({ it.copy(sharpnessPct = value) }) {
                            activity.setFsr4NpuLiveSharpnessPct(value)
                        }
                        editingSharpness = false
                    },
                    enabled = canControlLive,
                    valueRange = 0f..100f,
                    colors = glassSliderColors(),
                )
            }
            NeuralScaleSwitch(
                label = stringResource(R.string.neuralscale_game_antithrottle),
                checked = current?.antiThrottle == true,
                enabled = canControlLive,
                onCheckedChange = { value ->
                    applyChange({ it.copy(antiThrottle = value) }) { activity.setFsr4NpuLiveAntiThrottle(value) }
                },
            )
            NeuralScaleNote(stringResource(R.string.neuralscale_game_antithrottle_hint))

            GameSectionTitle(stringResource(R.string.neuralscale_game_next_launch))
            NeuralScaleChoice(
                label = stringResource(R.string.neuralscale_game_power),
                options = powerOptions,
                selected = current?.savedPower,
                enabled = canEdit,
                onSelected = { value ->
                    applyChange({ it.copy(savedPower = value) }) { activity.setFsr4NpuSavedPower(value) }
                },
            )
            NeuralScaleNote(stringResource(R.string.neuralscale_game_power_restart))

            GameSectionTitle(stringResource(R.string.neuralscale_game_status))
            val stateLabel = when {
                readFailed -> stringResource(R.string.neuralscale_game_unavailable)
                status == null -> stringResource(R.string.neuralscale_game_loading)
                !status.configured -> stringResource(R.string.neuralscale_game_not_configured)
                current?.enabled != true -> stringResource(R.string.neuralscale_game_disabled)
                status.active -> stringResource(R.string.neuralscale_game_active)
                else -> stringResource(R.string.neuralscale_game_standby)
            }
            NeuralScaleValue(stringResource(R.string.neuralscale_game_status), stateLabel)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_active_backend), status?.backendTag)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_reason), status?.reason, diagnostic = true)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_api), status?.api)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_quality), status?.quality)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_render_resolution), status?.renderRes)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_output_resolution), status?.outputRes)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_driver), status?.driverName)
            NeuralScaleValue(stringResource(R.string.neuralscale_game_npu_state), status?.npuState, diagnostic = true)
            val measurementsActive = status?.active == true && current?.enabled == true
            NeuralScaleValue(stringResource(R.string.neuralscale_game_gpu_ms), neuralScaleMs(status?.gpuUs, measurementsActive))
            NeuralScaleValue(
                stringResource(R.string.neuralscale_game_npu_ms),
                neuralScaleMs(status?.htpUs, measurementsActive && status?.npuActive == true),
            )
            NeuralScaleNote(stringResource(R.string.neuralscale_game_metrics_hint))
        }
    }
}

private fun neuralScaleMs(microseconds: Number?, active: Boolean): String? {
    if (!active) return null
    val us = microseconds?.toDouble() ?: return null
    if (!us.isFinite() || us <= 0.0) return null
    val ms = us / 1000.0
    return if (ms < 0.001) "<0.001" else String.format(Locale.ENGLISH, "%.3f", ms)
        .trimEnd('0').trimEnd('.')
}

@Composable
private fun NeuralScaleNote(text: String) {
    Text(text, color = glassDescColor(), fontSize = 12.sp)
}

@Composable
private fun NeuralScaleSwitch(label: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = glassTitleColor(), fontSize = 13.sp, modifier = Modifier.weight(1f))
        GlassSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun NeuralScaleChoice(
    label: String,
    options: List<Pair<String, String>>,
    selected: String?,
    enabled: Boolean,
    onSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = glassTitleColor(), fontSize = 13.sp)
        Box(Modifier.fillMaxWidth()) {
            GlassPill(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        options.firstOrNull { it.first == selected }?.second ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
            }
            DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
                options.forEach { (value, title) ->
                    DropdownMenuItem(
                        text = { Text(title) },
                        onClick = {
                            expanded = false
                            if (value != selected) onSelected(value)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun NeuralScaleValue(label: String, value: String?, diagnostic: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = glassDescColor(), fontSize = 12.sp)
        Text(
            value?.takeIf { it.isNotBlank() } ?: "—",
            color = glassTitleColor(),
            fontSize = 13.sp,
            fontFamily = if (diagnostic) FontFamily.Monospace else FontFamily.Default,
            softWrap = true,
        )
    }
}
