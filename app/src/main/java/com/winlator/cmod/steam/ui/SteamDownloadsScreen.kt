package com.winlator.cmod.steam.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamDownloadOperation
import com.winlator.cmod.steam.SteamDownloadQueueItem
import com.winlator.cmod.steam.SteamDownloadState
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamStorage
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.steam.downloadTimingText
import com.winlator.cmod.steam.steamStatusText
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.delay

/** Таб «Загрузки» в стиле Big Picture: тёмная карточка, синие кнопки. */
@Composable
fun SteamDownloadsScreen(state: SteamUiSnapshot, openDetail: (Int) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var queue by remember { mutableStateOf(SteamSession.downloadQueueSnapshot()) }
    var confirmRemove by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                queue = SteamSession.downloadQueueSnapshot()
                delay(500)
            }
        }
    }
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (queue.isNotEmpty()) {
            item { Text(uiStr(R.string.steam_download_connect_queue_count, queue.size), color = BpColors.Dim, fontSize = 13.sp) }
        }
        items(queue, key = { it.id }) { item ->
            val installed = item.request.installedBefore || SteamStorage.installed(context, item.id)
            BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (item.active || queue.size == 1) {
                        SteamArt(
                            "https://shared.steamstatic.com/store_item_assets/steam/apps/${item.id}/header.jpg",
                            Modifier.fillMaxWidth().aspectRatio(460f / 215f).clip(RoundedCornerShape(16.dp)),
                        )
                    }
                    Text(item.request.name, color = BpColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(uiStr(when (item.request.operation) {
                        SteamDownloadOperation.INSTALL -> R.string.steam_download_connect_install
                        SteamDownloadOperation.UPDATE -> R.string.steam_download_connect_update
                        SteamDownloadOperation.VERIFY -> R.string.steam_download_connect_verify
                    }), color = BpColors.Dim, fontSize = 12.sp)
                    Text(
                        downloadQueueStatus(item, state),
                        color = BpColors.Dim, fontSize = 13.sp,
                    )
                    if (item.total > 0) {
                        LinearProgressIndicator(progress = { (item.done.toFloat() / item.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = BpColors.Blue, trackColor = Color.White.copy(alpha = 0.08f))
                        if (item.state == SteamDownloadState.RUNNING && state.id == item.id) Text(downloadTimingText(state), color = BpColors.Dim, fontSize = 12.sp)
                        Text(uiStr(R.string.steam_download_connect_size, item.done / 1048576, item.total / 1048576), color = BpColors.Dim, fontSize = 12.sp)
                    }
                    if (item.state == SteamDownloadState.FAILED && item.error.isNotBlank()) {
                        Text(steamStatusText(item.error), color = BpColors.Red, fontSize = 13.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        when (item.state) {
                            SteamDownloadState.RUNNING, SteamDownloadState.QUEUED -> {
                                BpBigButton(uiStr(R.string.steam_ui_pause), Icons.Outlined.Pause, onClick = { SteamSession.pause(item.id) })
                            }
                            SteamDownloadState.PAUSED, SteamDownloadState.FAILED -> {
                                BpBigButton(uiStr(R.string.steam_ui_resume), Icons.Outlined.Download, enabled = state.signedIn && !state.gameActive, onClick = { SteamSession.resume(item.id) })
                            }
                            else -> Unit
                        }
                        BpButton(uiStr(if (installed) R.string.steam_download_cancel else R.string.steam_download_cancel_delete),
                            icon = if (installed) Icons.Outlined.Close else Icons.Outlined.DeleteOutline,
                            destructive = true, enabled = item.state != SteamDownloadState.CANCELLING && !state.gameActive,
                            onClick = { confirmRemove = item.id })
                    }
                    if (installed) {
                        BpButton(uiStr(R.string.steam_ui_view_game), icon = Icons.Outlined.PlayArrow, onClick = { openDetail(item.id) })
                    }
                }
            }
        }
        if (queue.isEmpty()) {
            item {
                BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.DownloadDone, null, tint = BpColors.Dim)
                        Column {
                            Text(uiStr(R.string.steam_ui_no_downloads), color = BpColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Text(uiStr(R.string.steam_ui_choose_download), color = BpColors.Dim, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
    val removing = queue.firstOrNull { it.id == confirmRemove }
    if (removing != null) {
        val installed = removing.request.installedBefore || SteamStorage.installed(context, removing.id)
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text(uiStr(if (installed) R.string.steam_download_cancel else R.string.steam_download_cancel_delete), color = BpColors.Text) },
            text = {
                Text(
                    uiStr(if (installed) R.string.steam_download_connect_cancel_installed_confirm else if (removing.active) R.string.steam_download_cancel_active_confirm else R.string.steam_download_cancel_confirm, removing.request.name),
                    color = BpColors.Dim,
                )
            },
            containerColor = Color(0xFF151821),
            shape = RoundedCornerShape(24.dp),
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = null
                    SteamSession.cancel(removing.id, discard = true)
                }) { Text(uiStr(if (installed) R.string.steam_download_cancel else R.string.steam_download_cancel_delete), color = BpColors.Red) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text(uiStr(R.string.steam_ui_cancel), color = BpColors.Dim) } },
        )
    }
}

private fun downloadQueueStatus(item: SteamDownloadQueueItem, state: SteamUiSnapshot): String = uiStr(when (item.state) {
    SteamDownloadState.QUEUED -> when {
        state.gameActive -> R.string.steam_download_connect_wait_game
        !state.signedIn -> R.string.steam_download_connect_wait_connection
        else -> R.string.steam_download_connect_queued
    }
    SteamDownloadState.RUNNING -> if (state.id == item.id && state.verifying) R.string.steam_download_verifying else R.string.steam_ui_downloading
    SteamDownloadState.PAUSING -> R.string.steam_download_connect_pausing
    SteamDownloadState.CANCELLING -> R.string.steam_download_connect_cancelling
    SteamDownloadState.PAUSED -> R.string.steam_ui_paused
    SteamDownloadState.FAILED -> R.string.steam_download_connect_failed
})
