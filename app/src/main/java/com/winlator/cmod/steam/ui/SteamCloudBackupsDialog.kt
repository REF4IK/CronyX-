package com.winlator.cmod.steam.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.container.Container
import com.winlator.cmod.steam.SteamCloudBackupStore
import com.winlator.cmod.steam.SteamNativeCloud
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SteamCloudBackupsDialog(id: Int, container: Container, close: () -> Unit, onRestored: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var backups by remember(id, container.id) { mutableStateOf<List<SteamCloudBackupStore.Backup>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var restoring by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<SteamCloudBackupStore.Backup?>(null) }
    var error by remember { mutableStateOf("") }
    var restored by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    LaunchedEffect(id, container.id, refresh) {
        loading = true
        val result = withContext(Dispatchers.IO) { runCatching { SteamNativeCloud.backups(context, id, container) } }
        result.onSuccess { backups = it }.onFailure { error = it.message ?: uiStr(R.string.steam_cloud_restore_failed) }
        loading = false
    }

    AlertDialog(
        onDismissRequest = { if (!restoring) close() },
        title = { Text(uiStr(R.string.steam_cloud_backup_history)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(uiStr(R.string.steam_cloud_backup_history_help))
                if (loading || restoring) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!loading && backups.isEmpty()) Text(uiStr(R.string.steam_cloud_backup_empty))
                if (restored > 0) Text(uiStr(R.string.steam_cloud_restore_done, restored))
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                LazyColumn(Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(backups, key = { it.directory.path }) { backup ->
                        TextButton(enabled = !loading && !restoring, onClick = { selected = backup; error = ""; restored = 0 }) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(format.format(Date(backup.createdAt)))
                                Text(uiStr(if (backup.beforeRestore) R.string.steam_cloud_backup_before_restore else R.string.steam_cloud_backup_before_download),
                                    style = MaterialTheme.typography.bodySmall)
                                Text(uiStr(R.string.steam_cloud_restore_files, backup.fileCount), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !restoring, onClick = close) { Text(uiStr(R.string.ui_close)) } },
    )

    selected?.let { backup ->
        AlertDialog(
            onDismissRequest = { if (!restoring) selected = null },
            title = { Text(uiStr(R.string.steam_cloud_restore_confirm_title)) },
            text = { Text(uiStr(R.string.steam_cloud_restore_confirm, backup.fileCount, format.format(Date(backup.createdAt)), container.name)) },
            confirmButton = {
                TextButton(enabled = !restoring, onClick = {
                    restoring = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { SteamNativeCloud.restoreBackup(context, id, container, backup) } }
                        restoring = false
                        selected = null
                        result.onSuccess { count -> restored = count; onRestored(); refresh++ }
                            .onFailure { error = it.message ?: uiStr(R.string.steam_cloud_restore_failed) }
                    }
                }) { Text(uiStr(R.string.ui_restore)) }
            },
            dismissButton = { TextButton(enabled = !restoring, onClick = { selected = null }) { Text(uiStr(R.string.steam_ui_cancel)) } },
        )
    }
}
