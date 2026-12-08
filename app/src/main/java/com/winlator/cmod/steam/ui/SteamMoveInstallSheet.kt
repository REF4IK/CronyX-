package com.winlator.cmod.steam.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.core.FileUtils
import com.winlator.cmod.steam.SteamGames
import com.winlator.cmod.steam.SteamInstallMove
import com.winlator.cmod.steam.SteamStorage
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SteamMoveInstallSheet(appId: Int, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember(appId) { mutableStateOf<File?>(null) }
    var root by remember(appId) { mutableStateOf(SteamStorage.root(context)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(0L to 0L) }
    LaunchedEffect(appId) {
        val read = withContext(Dispatchers.IO) { runCatching { SteamGames.directory(context, appId) } }
        source = read.getOrNull()
        error = read.exceptionOrNull()?.message.orEmpty()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && !busy) scope.launch {
            val selected = withContext(Dispatchers.IO) { runCatching {
                val path = FileUtils.getFilePathFromUri(context, uri)
                check(!path.isNullOrBlank()) { uiStr(R.string.steam_folder_unavailable) }
                File(path, "LudashiSteam").canonicalFile
            } }
            selected.onSuccess { root = it; error = "" }.onFailure { error = it.message.orEmpty() }
        }
    }
    val target = source?.let { File(root, it.name) }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(uiStr(R.string.steam_move_install_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(uiStr(R.string.steam_move_install_help), color = BpColors.Dim)
                Text(source?.path.orEmpty(), color = BpColors.Dim)
                Text("→ ${target?.path.orEmpty()}", color = BpColors.Text)
                if (!busy && result.isEmpty()) TextButton(onClick = { picker.launch(null) }) { Text(uiStr(R.string.steam_choose_folder)) }
                if (busy) {
                    if (progress.second > 0) LinearProgressIndicator(progress = { (progress.first.toFloat() / progress.second).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (error.isNotEmpty()) Text(error, color = BpColors.Red)
                if (result.isNotEmpty()) Text(result, color = BpColors.Text)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && source != null && result.isEmpty() && !SteamInstallMove.busy, onClick = {
                busy = true; error = ""
                val destination = root
                scope.launch {
                    val moved = withContext(Dispatchers.IO) { runCatching {
                        val handler = android.os.Handler(android.os.Looper.getMainLooper())
                        SteamInstallMove.move(context.applicationContext, appId, destination) { done, total -> handler.post { progress = done to total } }
                    } }
                    busy = false
                    moved.onSuccess {
                        result = uiStr(if (it.previousContentRetained) R.string.steam_move_install_retained else R.string.steam_move_install_done)
                    }.onFailure { error = it.message.orEmpty() }
                }
            }) { Text(uiStr(R.string.steam_move_install_title)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text(uiStr(R.string.ui_close)) } },
        containerColor = BpColors.Card,
    )
}
