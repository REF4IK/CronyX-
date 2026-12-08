package com.winlator.cmod.steam.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.winlator.cmod.R
import com.winlator.cmod.container.Container
import com.winlator.cmod.steam.SteamDialogFullscreen
import com.winlator.cmod.steam.SteamNativeCloud
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.GlassPill
import com.winlator.cmod.ui.components.glassCardBorder
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassSheetFill
import com.winlator.cmod.ui.components.glassTitleColor
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Облачные сохранения: превью плана SteamNativeCloud + направление + прогресс. */
@Composable
fun SteamCloudSheet(id: Int, container: Container, close: () -> Unit, onBackup: (() -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var direction by remember(id, container.id) { mutableStateOf<SteamNativeCloud.Direction?>(null) }
    var plan by remember(id, container.id) { mutableStateOf<SteamNativeCloud.Plan?>(null) }
    var previewLoading by remember(id, container.id) { mutableStateOf(true) }
    var transferring by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf("") }
    var transferError by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var finished by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var showBackups by remember { mutableStateOf(false) }

    LaunchedEffect(id, container.id, refresh) {
        previewLoading = true
        plan = null
        previewError = ""
        val loaded = withContext(Dispatchers.IO) { runCatching { SteamNativeCloud.preview(context, id, container) } }
        loaded.onSuccess { plan = it }.onFailure { previewError = it.message ?: uiStr(R.string.steam_cloud_failed) }
        previewLoading = false
    }
    val remote = plan?.entries.orEmpty().filter { it.remoteSha != null }
    val local = plan?.entries.orEmpty().filter { it.localSha != null }
    val entries = if (direction == SteamNativeCloud.Direction.Download) remote else local
    val needsTransfer = entries.count { it.localSha != it.remoteSha }
    val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    fun saveDate(count: Int, timestamp: Long, emptyLabel: Int): String = when {
        count == 0 -> uiStr(emptyLabel)
        timestamp <= 0 -> uiStr(R.string.steam_cloud_date_unknown)
        else -> uiStr(R.string.steam_cloud_last_saved, format.format(Date(timestamp)))
    }
    val remoteDate = saveDate(remote.size, remote.maxOfOrNull { it.time * 1000L } ?: 0L, R.string.steam_cloud_no_remote)
    val localDate = saveDate(local.size, local.maxOfOrNull { it.local.lastModified() } ?: 0L, R.string.steam_cloud_no_local)

    Dialog(onDismissRequest = { if (!transferring) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val view = LocalView.current
        DisposableEffect(view) {
            (view.parent as? DialogWindowProvider)?.window?.apply {
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0f)
            }
            onDispose { }
        }
        SteamDialogFullscreen()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Surface(
                modifier = Modifier.fillMaxWidth(.88f).widthIn(max = 460.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(GlassTokens.CardRadius),
                color = glassSheetFill(),
                contentColor = glassTitleColor(),
                border = glassCardBorder(),
            ) {
                Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(uiStr(R.string.steam_cloud_saves), style = MaterialTheme.typography.titleMedium, color = glassTitleColor())
                    Text(container.name, style = MaterialTheme.typography.labelSmall, color = glassDescColor())
                    if (previewLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(uiStr(R.string.steam_native_cloud_checking), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                    } else if (previewError.isNotBlank()) {
                        Text(previewError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Text(uiStr(R.string.steam_cloud_backup_history_help), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                        TextButton(onClick = { refresh++ }) { Text(uiStr(R.string.steam_cloud_retry), color = glassTitleColor()) }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.CloudDownload, null, Modifier.size(22.dp), tint = glassTitleColor())
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(uiStr(R.string.steam_cloud_remote_label), style = MaterialTheme.typography.labelLarge, color = glassTitleColor())
                                Text(remoteDate, style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Storage, null, Modifier.size(22.dp), tint = glassTitleColor())
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(uiStr(R.string.steam_cloud_local_label), style = MaterialTheme.typography.labelLarge, color = glassTitleColor())
                                Text(localDate, style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                            }
                        }
                        if (direction == null && result.isBlank()) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassPill(modifier = Modifier.weight(1f), enabled = remote.isNotEmpty(), onClick = { direction = SteamNativeCloud.Direction.Download; transferError = "" }) {
                                    Text(uiStr(R.string.steam_cloud_download_action), maxLines = 2)
                                }
                                GlassPill(modifier = Modifier.weight(1f), enabled = local.isNotEmpty(), onClick = { direction = SteamNativeCloud.Direction.Upload; transferError = "" }) {
                                    Text(uiStr(R.string.steam_cloud_upload_action), maxLines = 2)
                                }
                            }
                        } else if (transferring) {
                            if (total > 0) {
                                LinearProgressIndicator(progress = { (finished.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                Text("$finished / $total", style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text(uiStr(R.string.steam_native_cloud_checking), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                            }
                        } else if (result.isNotBlank()) {
                            Text(uiStr(R.string.steam_cloud_transfer_done), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                        } else if (direction != null) {
                            Text(uiStr(R.string.steam_cloud_files_found, entries.size), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                            Text(
                                if (needsTransfer == 0) uiStr(R.string.steam_cloud_already_updated) else uiStr(R.string.steam_cloud_pending_files, needsTransfer),
                                style = MaterialTheme.typography.bodySmall, color = glassDescColor(),
                            )
                            if (transferError.isNotBlank()) Text(transferError, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (direction == null) {
                            TextButton(enabled = !transferring && !previewLoading, onClick = { showBackups = true }) {
                                Text(uiStr(R.string.steam_cloud_backup_history), color = glassTitleColor())
                            }
                            if (onBackup != null) TextButton(onClick = onBackup) { Text(uiStr(R.string.steam_cloud_backup), color = glassTitleColor()) }
                            TextButton(onClick = close) { Text(uiStr(R.string.ui_close), color = glassTitleColor()) }
                        } else {
                            TextButton(enabled = !transferring, onClick = { if (result.isNotBlank()) close() else direction = null }) {
                                Text(if (result.isNotBlank()) uiStr(R.string.ui_close) else uiStr(R.string.steam_ui_back), color = glassTitleColor())
                            }
                            if (!previewLoading && previewError.isBlank() && result.isBlank() && transferError.isBlank() && !transferring && needsTransfer > 0) {
                                TextButton(onClick = {
                                    transferring = true
                                    finished = 0
                                    total = 0
                                    val selected = direction!!
                                    val selectedPlan = plan!!
                                    scope.launch {
                                        val synced = withContext(Dispatchers.IO) {
                                            runCatching { SteamNativeCloud.synchronize(context, selectedPlan, selected) { done, count ->
                                                android.os.Handler(android.os.Looper.getMainLooper()).post { finished = done; total = count }
                                            } }
                                        }
                                        transferring = false
                                        synced.onSuccess { result = it }.onFailure { transferError = it.message ?: uiStr(R.string.steam_cloud_failed) }
                                    }
                                }) {
                                    Text(uiStr(if (direction == SteamNativeCloud.Direction.Download) R.string.steam_cloud_apply_download else R.string.steam_cloud_confirm_upload), color = glassTitleColor())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (showBackups) SteamCloudBackupsDialog(id, container, close = { showBackups = false; refresh++ }, onRestored = {
        direction = null
        plan = null
        result = ""
        transferError = ""
    })
}
