package com.winlator.cmod.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.container.Container
import com.winlator.cmod.core.Fsr4NpuManager
import com.winlator.cmod.ui.components.GlassSwitchRow
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassAccent
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassSliderColors
import org.json.JSONObject
import kotlin.math.roundToInt

internal val NEURAL_SCALE_EXTRA_KEYS = listOf(
    "fsr4NpuMode", "fsr4NpuEngine", "fsr4NpuPower", "fsr4NpuSync",
    "fsr4Sharpness", "fsr4AntiThrottle",
)

/** Значения и ключи совпадают с исходным API NeuralScale 5.0. */
internal data class NeuralScaleSettingsValues(
    val mode: String,
    val engine: String,
    val power: String,
    val npuSync: String,
    val sharpness: Int,
    val antiThrottle: Boolean,
) {
    fun withOverrides(extras: Map<String, String>): NeuralScaleSettingsValues = copy(
        mode = extras["fsr4NpuMode"]?.takeIf { it.isNotEmpty() }
            ?.let(Fsr4NpuManager::normalizeMode) ?: mode,
        engine = extras["fsr4NpuEngine"]?.takeIf { it.isNotEmpty() }
            ?.let(Fsr4NpuManager::normalizeEngine) ?: engine,
        power = extras["fsr4NpuPower"]?.takeIf { it.isNotEmpty() }
            ?.let(Fsr4NpuManager::normalizePower) ?: power,
        npuSync = extras["fsr4NpuSync"]?.takeIf { it.isNotEmpty() }
            ?.let(Fsr4NpuManager::normalizeNpuSync) ?: npuSync,
        sharpness = extras["fsr4Sharpness"]?.trim()?.toIntOrNull()
            ?.let(Fsr4NpuManager::normalizeSharpnessPct) ?: sharpness,
        antiThrottle = extras["fsr4AntiThrottle"]?.takeIf { it.isNotEmpty() }
            ?.let { it.trim() == "1" || it.trim().equals("true", ignoreCase = true) } ?: antiThrottle,
    )

    fun toExtras(): Map<String, String> = linkedMapOf(
        "fsr4NpuMode" to Fsr4NpuManager.normalizeMode(mode),
        "fsr4NpuEngine" to Fsr4NpuManager.normalizeEngine(engine),
        "fsr4NpuPower" to Fsr4NpuManager.normalizePower(power),
        "fsr4NpuSync" to Fsr4NpuManager.normalizeNpuSync(npuSync),
        "fsr4Sharpness" to Fsr4NpuManager.normalizeSharpnessPct(sharpness).toString(),
        "fsr4AntiThrottle" to if (antiThrottle) "1" else "0",
    )

    fun writeTo(extras: JSONObject) {
        toExtras().forEach { (key, value) -> extras.put(key, value) }
    }

    fun applyTo(container: Container) {
        container.setFsr4NpuMode(mode)
        container.setFsr4NpuEngine(engine)
        container.setFsr4NpuPower(power)
        container.setFsr4NpuSync(npuSync)
        container.setFsr4Sharpness(sharpness)
        container.setFsr4AntiThrottle(antiThrottle)
    }

    companion object {
        fun fromContainer(container: Container?): NeuralScaleSettingsValues = NeuralScaleSettingsValues(
            mode = container?.getFsr4NpuMode() ?: Fsr4NpuManager.MODE_OFF,
            engine = container?.getFsr4NpuEngine() ?: Fsr4NpuManager.BACKEND_FSR4_1_LITE_GPU,
            power = container?.getFsr4NpuPower() ?: Fsr4NpuManager.POWER_TURBO,
            npuSync = container?.getFsr4NpuSync() ?: Fsr4NpuManager.SYNC_ASYNC,
            sharpness = container?.getFsr4Sharpness() ?: Fsr4NpuManager.DEFAULT_SHARPNESS_PCT,
            antiThrottle = container?.isFsr4AntiThrottle() ?: false,
        )
    }
}

/**
 * Общие поля редактора и игровой панели; карточку и сохранение задаёт вызывающий код.
 * fpsLimit — реальный лимит кадров (0 = без лимита), showInstallHint можно выключить в игре.
 */
@Composable
fun NeuralScaleSettingsFields(
    mode: String,
    engine: String,
    power: String,
    npuSync: String,
    sharpness: Int,
    antiThrottle: Boolean,
    onModeChange: (String) -> Unit,
    onEngineChange: (String) -> Unit,
    onPowerChange: (String) -> Unit,
    onNpuSyncChange: (String) -> Unit,
    onSharpnessChange: (Int) -> Unit,
    onAntiThrottleChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    fpsLimit: Int = 0,
    enabled: Boolean = true,
    showInstallHint: Boolean = true,
) {
    val normalizedMode = Fsr4NpuManager.normalizeMode(mode)
    val normalizedEngine = Fsr4NpuManager.normalizeEngine(engine)
    val normalizedSharpness = Fsr4NpuManager.normalizeSharpnessPct(sharpness)
    val active = normalizedMode != Fsr4NpuManager.MODE_OFF
    val automatic = Fsr4NpuManager.isAutoBackend(normalizedEngine)
    val npu = Fsr4NpuManager.isNpuBackend(normalizedEngine)
    val supportedNpu = remember { Fsr4NpuManager.hasSupportedHexagonNpu() }
    val modeEntries = linkedMapOf(
        Fsr4NpuManager.MODE_OFF to stringResource(R.string.neuralscale_mode_off),
        Fsr4NpuManager.MODE_XESS_FSR to stringResource(R.string.neuralscale_mode_xess_fsr),
        Fsr4NpuManager.MODE_NATIVE to stringResource(R.string.neuralscale_mode_native),
        Fsr4NpuManager.MODE_DLSS to stringResource(R.string.neuralscale_mode_dlss),
        Fsr4NpuManager.MODE_ULTRAPERF to stringResource(R.string.neuralscale_mode_ultraperf),
    )
    val engineEntries = linkedMapOf(
        Fsr4NpuManager.BACKEND_AUTO to stringResource(R.string.neuralscale_backend_auto),
        Fsr4NpuManager.BACKEND_FSR4_1_LITE_GPU to stringResource(R.string.neuralscale_backend_lite_gpu),
    )
    if (supportedNpu) {
        engineEntries[Fsr4NpuManager.BACKEND_FSR4_1_LITE_NPU] = stringResource(R.string.neuralscale_backend_lite_npu)
    }
    engineEntries[Fsr4NpuManager.BACKEND_SGSR2_GPU] = stringResource(R.string.neuralscale_backend_sgsr2)
    engineEntries[Fsr4NpuManager.BACKEND_FSR3_GPU] = stringResource(R.string.neuralscale_backend_fsr3)

    Column(modifier.fillMaxWidth()) {
        NeuralScaleChoice(
            label = stringResource(R.string.neuralscale_mode),
            // MODE_AUTO — прежний псевдоним DLSS-hook, не автоматический backend.
            selected = if (normalizedMode == Fsr4NpuManager.MODE_AUTO) Fsr4NpuManager.MODE_DLSS else normalizedMode,
            entries = modeEntries,
            enabled = enabled,
            onSelected = onModeChange,
        )
        if (active) {
            NeuralScaleChoice(
                label = stringResource(R.string.neuralscale_backend),
                selected = normalizedEngine,
                entries = engineEntries,
                unavailableLabel = stringResource(R.string.neuralscale_backend_unavailable),
                enabled = enabled,
                onSelected = onEngineChange,
            )
            if (npu && !supportedNpu) {
                NeuralScaleHint(stringResource(R.string.neuralscale_npu_unavailable))
            }
            if (npu || (automatic && supportedNpu)) {
                NeuralScaleHint(stringResource(R.string.neuralscale_npu_requirements))
                NeuralScaleChoice(
                    label = stringResource(R.string.neuralscale_power),
                    selected = Fsr4NpuManager.normalizePower(power),
                    entries = linkedMapOf(
                        Fsr4NpuManager.POWER_BALANCED to stringResource(R.string.neuralscale_power_balanced),
                        Fsr4NpuManager.POWER_LOW to stringResource(R.string.neuralscale_power_low),
                        Fsr4NpuManager.POWER_TURBO to stringResource(R.string.neuralscale_power_turbo),
                        Fsr4NpuManager.POWER_BURST to stringResource(R.string.neuralscale_power_burst),
                    ),
                    enabled = enabled && supportedNpu,
                    onSelected = onPowerChange,
                )
            }
            if (npu && supportedNpu) {
                NeuralScaleChoice(
                    label = stringResource(R.string.neuralscale_npu_sync),
                    selected = Fsr4NpuManager.normalizeNpuSync(npuSync),
                    entries = linkedMapOf(
                        Fsr4NpuManager.SYNC_SYNC to stringResource(R.string.neuralscale_sync),
                        Fsr4NpuManager.SYNC_ASYNC to stringResource(R.string.neuralscale_async),
                    ),
                    enabled = enabled,
                    onSelected = onNpuSyncChange,
                )
            }
            if (automatic) {
                NeuralScaleHint(stringResource(R.string.neuralscale_auto_help))
                GlassSwitchRow(
                    title = stringResource(R.string.neuralscale_anti_throttle),
                    checked = antiThrottle,
                    onCheckedChange = onAntiThrottleChange,
                    enabled = enabled && fpsLimit > 0,
                    desc = stringResource(if (fpsLimit > 0) R.string.neuralscale_anti_throttle_help else R.string.neuralscale_anti_throttle_needs_cap),
                )
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = GlassTokens.RowPaddingH, vertical = 8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.neuralscale_sharpness), style = MaterialTheme.typography.bodyMedium)
                    Text("$normalizedSharpness%", color = glassAccent(), style = MaterialTheme.typography.bodySmall)
                }
                Slider(
                    value = normalizedSharpness.toFloat(),
                    onValueChange = { onSharpnessChange(it.roundToInt().coerceIn(0, 100)) },
                    valueRange = 0f..100f,
                    enabled = enabled,
                    colors = glassSliderColors(),
                )
            }
            NeuralScaleHint(stringResource(R.string.neuralscale_game_help))
            if (showInstallHint) NeuralScaleHint(stringResource(R.string.neuralscale_install_help))
        }
    }
}

@Composable
private fun NeuralScaleChoice(
    label: String,
    selected: String,
    entries: Map<String, String>,
    enabled: Boolean,
    onSelected: (String) -> Unit,
    unavailableLabel: String = "",
) {
    ContainerSpinnerRow(
        label = label,
        entries = entries.values.toList(),
        selected = entries[selected] ?: unavailableLabel,
        enabled = enabled,
        onSelected = { labelValue -> entries.entries.firstOrNull { it.value == labelValue }?.key?.let(onSelected) },
    )
}

@Composable
internal fun NeuralScaleHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = glassDescColor(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = GlassTokens.RowPaddingH, vertical = 6.dp),
    )
}
