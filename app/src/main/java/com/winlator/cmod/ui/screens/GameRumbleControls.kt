package com.winlator.cmod.ui.screens

import android.os.Build
import android.view.InputDevice
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.winlator.cmod.R
import com.winlator.cmod.inputcontrols.GameRumbleOutput
import com.winlator.cmod.inputcontrols.GameRumbleSession
import com.winlator.cmod.ui.components.GlassPill
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassTitleColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

private enum class RumbleControllerAvailability { MISSING, UNSUPPORTED, AVAILABLE, UNKNOWN }

private data class GameRumbleUiState(
    val enabled: Boolean,
    val target: Int,
    val intensity: Int,
    val receivedCommands: Long,
    val failed: Boolean,
    val controller: RumbleControllerAvailability,
)

/** Session owns global persistence and live output; testing never supplies game status. */
@Composable
fun GameRumbleControls(session: GameRumbleSession?) {
    GameSectionTitle(stringResource(R.string.game_rumble_title))
    if (session == null) {
        GameRumbleEnableRow(checked = false, enabled = false, onCheckedChange = {})
        GameRumbleNote(stringResource(R.string.game_rumble_loading))
        GlassPill(onClick = {}, enabled = false) {
            Text(stringResource(R.string.game_rumble_test))
        }
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var state by remember(session) { mutableStateOf(readGameRumbleState(session)) }
    var feedbackRes by remember(session) { mutableIntStateOf(0) }

    LaunchedEffect(session, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                state = readGameRumbleState(session)
                delay(500L)
            }
        }
    }

    fun applyChange(change: () -> Unit) {
        try {
            change()
            state = readGameRumbleState(session)
            feedbackRes = 0
        } catch (_: RuntimeException) {
            feedbackRes = R.string.game_rumble_settings_failed
        }
    }

    GameRumbleEnableRow(checked = state.enabled, enabled = true) { checked ->
        applyChange { session.setEnabled(checked) }
    }
    GameRumbleNote(stringResource(R.string.game_rumble_settings_hint))

    val targets = listOf(
        GameRumbleOutput.TARGET_OFF to stringResource(R.string.game_rumble_target_off),
        GameRumbleOutput.TARGET_PHONE to stringResource(R.string.game_rumble_target_phone),
        GameRumbleOutput.TARGET_CONTROLLER to stringResource(R.string.game_rumble_target_controller),
        GameRumbleOutput.TARGET_BOTH to stringResource(R.string.game_rumble_target_both),
    )
    SpinnerRow(
        label = stringResource(R.string.game_rumble_target),
        entries = targets.map { it.second },
        selected = targets.first { it.first == state.target }.second,
        onSelected = { label ->
            val target = targets.first { it.second == label }.first
            applyChange { session.setTarget(target) }
        },
    )
    GameSliderRow(
        label = stringResource(R.string.game_rumble_intensity),
        valueText = stringResource(R.string.game_rumble_intensity_value, state.intensity),
        value = state.intensity.toFloat(),
        onValueChange = { value ->
            val intensity = value.roundToInt().coerceIn(0, 100)
            if (intensity != state.intensity) applyChange { session.setIntensity(intensity) }
        },
        valueRange = 0f..100f,
    )

    val usesController = state.target == GameRumbleOutput.TARGET_CONTROLLER ||
        state.target == GameRumbleOutput.TARGET_BOTH
    val controllerUnavailable = state.controller == RumbleControllerAvailability.MISSING ||
        state.controller == RumbleControllerAvailability.UNSUPPORTED
    if (usesController && controllerUnavailable) {
        GameRumbleNote(stringResource(
            if (state.controller == RumbleControllerAvailability.MISSING) {
                R.string.game_rumble_controller_missing
            } else {
                R.string.game_rumble_controller_unsupported
            }
        ))
    }

    // Снятие флажка гасит текущую вибрацию; полное изменение функции — при следующем запуске.
    // Аппаратный тест не зависит от подключения игры.
    GlassPill(
        enabled = state.target != GameRumbleOutput.TARGET_OFF && state.intensity > 0 &&
            (state.target != GameRumbleOutput.TARGET_CONTROLLER || !controllerUnavailable),
        onClick = {
            try {
                session.test()
                // A void Android vibration call cannot confirm that a motor actually moved.
                feedbackRes = R.string.game_rumble_test_requested
            } catch (_: RuntimeException) {
                feedbackRes = R.string.game_rumble_test_failed
            }
        },
    ) {
        Text(stringResource(R.string.game_rumble_test))
    }
    GameRumbleNote(stringResource(R.string.game_rumble_test_hint))
    if (feedbackRes != 0) {
        Text(
            text = stringResource(feedbackRes),
            color = if (feedbackRes == R.string.game_rumble_test_requested) {
                glassDescColor()
            } else {
                MaterialTheme.colorScheme.error
            },
            fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 4.dp),
        )
    }
    Text(
        text = when {
            state.failed -> stringResource(R.string.game_rumble_preparation_failed)
            state.receivedCommands > 0 -> stringResource(R.string.game_rumble_commands_received, state.receivedCommands)
            else -> stringResource(R.string.game_rumble_waiting)
        },
        color = if (state.failed) MaterialTheme.colorScheme.error else glassTitleColor(),
        fontSize = 13.sp,
        modifier = Modifier.padding(vertical = 6.dp),
    )
}

@Composable
private fun GameRumbleEnableRow(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.game_rumble_enabled),
            color = glassTitleColor().copy(alpha = if (enabled) 1f else 0.38f),
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun GameRumbleNote(text: String) {
    Text(text, color = glassDescColor(), fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
}

private fun readGameRumbleState(session: GameRumbleSession) = GameRumbleUiState(
    enabled = session.isEnabled(),
    target = session.getTarget().takeIf { it in GameRumbleOutput.TARGET_OFF..GameRumbleOutput.TARGET_BOTH }
        ?: GameRumbleOutput.TARGET_OFF,
    intensity = session.getIntensity().coerceIn(0, 100),
    // Prepared state and connected peers (HELLO) are not received vibration commands.
    receivedCommands = session.getReceivedCommandCount().coerceAtLeast(0L),
    failed = session.getPreparationError() != null,
    controller = rumbleControllerAvailability(session.getControllerDeviceId()),
)

@Suppress("DEPRECATION")
private fun rumbleControllerAvailability(deviceId: Int): RumbleControllerAvailability {
    if (deviceId < 0) return RumbleControllerAvailability.MISSING
    return try {
        val device = InputDevice.getDevice(deviceId) ?: return RumbleControllerAvailability.MISSING
        if (device.isVirtual || (!device.supportsSource(InputDevice.SOURCE_GAMEPAD) &&
                !device.supportsSource(InputDevice.SOURCE_JOYSTICK))) {
            return RumbleControllerAvailability.MISSING
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val manager = device.vibratorManager
                if (manager != null && (manager.vibratorIds.any { manager.getVibrator(it).hasVibrator() } ||
                        manager.defaultVibrator.hasVibrator())) {
                    return RumbleControllerAvailability.AVAILABLE
                }
            } catch (_: RuntimeException) {
                // The selected device may still expose its legacy single vibrator.
            }
        }
        if (device.vibrator.hasVibrator()) RumbleControllerAvailability.AVAILABLE
        else RumbleControllerAvailability.UNSUPPORTED
    } catch (_: RuntimeException) {
        // Failure to query capabilities is not proof that the device lacks vibration.
        RumbleControllerAvailability.UNKNOWN
    }
}
