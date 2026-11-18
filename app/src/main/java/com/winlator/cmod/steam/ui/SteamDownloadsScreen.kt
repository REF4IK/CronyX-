package com.winlator.cmod.steam.ui

import androidx.compose.foundation.layout.*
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
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.steam.downloadTimingText
import com.winlator.cmod.steam.steamStatusText
import com.winlator.cmod.ui.uiStr
import java.io.File

/** Таб «Загрузки» в стиле Big Picture: тёмная карточка, синие кнопки. */
@Composable
fun SteamDownloadsScreen(state: SteamUiSnapshot, openDetail: (Int) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var confirmRemove by remember(state.id) { mutableStateOf(false) }
    val installed = state.id > 0 && File(context.filesDir, "steam-library/${state.id}.json").isFile
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.id > 0) {
            BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SteamArt(
                        "https://shared.steamstatic.com/store_item_assets/steam/apps/${state.id}/header.jpg",
                        Modifier.fillMaxWidth().aspectRatio(460f / 215f).clip(RoundedCornerShape(16.dp)),
                    )
                    Text(state.name, color = BpColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            state.verifying -> uiStr(R.string.steam_download_verifying)
                            state.downloading -> uiStr(R.string.steam_ui_downloading)
                            installed -> uiStr(R.string.steam_ui_installed_game)
                            else -> uiStr(R.string.steam_ui_paused)
                        },
                        color = BpColors.Dim, fontSize = 13.sp,
                    )
                    if (state.downloading && state.total > 0) {
                        LinearProgressIndicator(progress = { (state.done.toFloat() / state.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = BpColors.Blue, trackColor = Color.White.copy(alpha = 0.08f))
                        Text(downloadTimingText(state), color = BpColors.Dim, fontSize = 12.sp)
                        Text("${state.done / 1048576} / ${state.total / 1048576} MB", color = BpColors.Dim, fontSize = 12.sp)
                    }
                    if (state.status.startsWith("Download failed")) {
                        Text(steamStatusText(state.status), color = BpColors.Red, fontSize = 13.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        if (state.downloading) {
                            BpBigButton(uiStr(R.string.steam_ui_pause), Icons.Outlined.Pause, onClick = { SteamSession.cancel() })
                            BpButton(uiStr(R.string.steam_download_cancel), icon = Icons.Outlined.Close, destructive = true, onClick = { confirmRemove = true })
                        } else if (installed) {
                            BpBigButton(uiStr(R.string.steam_ui_view_game), Icons.Outlined.PlayArrow, onClick = { openDetail(state.id) })
                        } else {
                            BpBigButton(uiStr(R.string.steam_ui_resume), Icons.Outlined.Download, enabled = state.signedIn && !state.gameActive, onClick = { SteamSession.install(state.id) })
                            BpButton(uiStr(R.string.steam_download_cancel_delete), icon = Icons.Outlined.DeleteOutline, destructive = true, enabled = !state.gameActive, onClick = { confirmRemove = true })
                        }
                    }
                }
            }
        } else {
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
    if (confirmRemove && state.id > 0 && !installed) {
        val active = state.downloading
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(uiStr(if (active) R.string.steam_download_cancel else R.string.steam_download_cancel_delete), color = BpColors.Text) },
            text = {
                Text(
                    uiStr(if (active) R.string.steam_download_cancel_active_confirm else R.string.steam_download_cancel_confirm, state.name),
                    color = BpColors.Dim,
                )
            },
            containerColor = Color(0xFF151821),
            shape = RoundedCornerShape(24.dp),
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    if (active) SteamSession.cancel(discard = true) else SteamSession.discardPaused(state.id)
                }) { Text(uiStr(R.string.steam_download_cancel_delete), color = BpColors.Red) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(uiStr(R.string.steam_ui_cancel), color = BpColors.Dim) } },
        )
    }
}
