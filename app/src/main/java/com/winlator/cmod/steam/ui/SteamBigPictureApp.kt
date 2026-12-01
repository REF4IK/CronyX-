package com.winlator.cmod.steam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.steam.observeSteam

/**
 * Корень Steam Big Picture: логин → главный экран → деталь игры / аккаунт.
 * state = observeSteam() (опрос SteamSession раз в секунду, без лишних рекомпозиций).
 */
@Composable
fun SteamBigPictureApp(initialDetailId: Int, initialTab: Int, onExit: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val state = observeSteam()
    var detailId by rememberSaveable { mutableIntStateOf(initialDetailId) }
    var account by rememberSaveable { mutableStateOf(false) }
    var mainAction by remember { mutableIntStateOf(0) }
    BackHandler(enabled = detailId == 0 && !account) { onExit() }
    Box(Modifier.fillMaxSize()) {
        BpBackdrop()
        when {
            account -> SteamAccountScreen(
                onBack = { account = false },
                onSwitchAccount = { activity?.let { performSteamSignOut(it) { account = false } } },
                signOut = { activity?.let { performSteamSignOut(it) { account = false } } },
                onLibrary = { detailId = 0; account = false; mainAction = 3 },
                onDownloads = { detailId = 0; account = false; mainAction = 1 },
                onSettings = { detailId = 0; account = false; mainAction = 2 },
            )
            detailId > 0 -> SteamDetailScreen(
                id = detailId,
                state = state,
                onClose = { detailId = 0 },
                onAccount = { account = true },
                signOut = { activity?.let { performSteamSignOut(it) { onExit() } } },
            )
            state.signedIn || state.savedAccount -> SteamMainScreen(
                state = state,
                initialTab = initialTab,
                onBack = onExit,
                openDetail = { detailId = it },
                openAccount = { account = true },
                signOut = { activity?.let { performSteamSignOut(it) {} } },
                openOverlay = mainAction,
                onOverlayConsumed = { mainAction = 0 },
            )
            else -> SteamLoginScreen(state, onBack = onExit)
        }
    }
}
