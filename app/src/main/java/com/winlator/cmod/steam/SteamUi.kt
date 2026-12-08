package com.winlator.cmod.steam

import com.winlator.cmod.ui.uiStr
import com.winlator.cmod.R
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.*
import kotlinx.coroutines.delay

data class SteamUiSnapshot(val signedIn: Boolean, val gameActive: Boolean, val savedAccount: Boolean, val restoring: Boolean, val authError: String, val ready: Boolean, val busy: Boolean, val status: String, val guard: String,
    val library: String, val libraryLoading: Boolean, val libraryError: String, val downloading: Boolean, val id: Int, val name: String, val done: Long, val total: Long, val libraryProgress: Int, val rate: Long = 0, val etaSeconds: Long? = null, val verifying: Boolean = false,
    val qrUrl: String = "", val authRemoteInteraction: Boolean = false)

private fun currentSnapshot(): SteamUiSnapshot {
    val transfer = SteamSession.downloadReading()
    return SteamUiSnapshot(
        SteamSession.signedIn, SteamSession.gameActive, SteamSession.savedAccount, SteamSession.restoring,
        SteamSession.authError, SteamSession.connected, SteamSession.signingIn, SteamSession.status,
        SteamSession.guard.label, SteamSession.library, SteamSession.libraryLoading, SteamSession.libraryError,
        SteamSession.downloading, SteamSession.downloadId, SteamSession.downloadName,
        SteamSession.downloadDone, SteamSession.downloadTotal, SteamSession.libraryProgress,
        transfer?.bytesPerSecond ?: 0, transfer?.etaSeconds, transfer?.verifying ?: false,
        qrUrl = SteamSession.qrUrl, authRemoteInteraction = SteamSession.authRemoteInteraction,
    )
}

/**
 * Опрос SteamSession раз в секунду, но рекомпозиция только когда реально изменилось
 * состояние. Раньше каждый тик пересобирал всё дерево Big Picture.
 */
@Composable
fun observeSteam(): SteamUiSnapshot {
    var snapshot by remember { mutableStateOf(currentSnapshot()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                val next = currentSnapshot()
                if (next != snapshot) snapshot = next
                delay(1000)
            }
        }
    }
    return snapshot
}

internal fun downloadTimingText(state: SteamUiSnapshot): String {
    if (state.verifying) return uiStr(R.string.steam_download_verifying)
    val rate = "%.1f".format(state.rate / 1048576.0)
    val eta = state.etaSeconds?.let { seconds -> if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60) }
        ?: uiStr(R.string.steam_download_estimating)
    return uiStr(R.string.steam_download_timing, rate, eta)
}
