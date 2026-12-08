package com.winlator.cmod.steam.ui

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.winlator.cmod.R
import com.winlator.cmod.core.FileUtils
import com.winlator.cmod.steam.SteamDialogFullscreen
import com.winlator.cmod.steam.SteamWorkshop
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassCardBorder
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassSheetFill
import com.winlator.cmod.ui.components.glassTitleColor
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Subscription details and explicit downloads; subscribe/unsubscribe opens Steam Community. */
@Composable
fun SteamWorkshopSheet(appId: Int, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = remember { Any() }
    var selectedAppId by rememberSaveable(appId) { mutableIntStateOf(appId) }
    var games by remember { mutableStateOf<List<SteamWorkshop.Game>>(emptyList()) }
    var entries by remember(selectedAppId) { mutableStateOf<List<SteamWorkshop.Item>>(emptyList()) }
    var installed by remember(selectedAppId) { mutableStateOf<Set<String>>(emptySet()) }
    var directory by remember(selectedAppId) { mutableStateOf<File?>(null) }
    var loading by remember(selectedAppId) { mutableStateOf(true) }
    var choosingFolder by remember { mutableStateOf(false) }
    var loadingError by remember(selectedAppId) { mutableStateOf("") }
    var actionError by remember(selectedAppId) { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var gameMenu by remember { mutableStateOf(false) }
    val transfer by SteamWorkshop.transfer.collectAsState()
    val active = transfer?.active == true
    val selectedTransfer = transfer?.takeIf { it.appId == selectedAppId }
    val selectedApp by rememberUpdatedState(selectedAppId)
    var folderAppId by rememberSaveable { mutableIntStateOf(appId) }

    DisposableEffect(owner) {
        onDispose { SteamWorkshop.cancel(owner) }
    }
    LaunchedEffect(Unit) {
        games = withContext(Dispatchers.IO) { SteamWorkshop.installedGames(context) }
    }
    LaunchedEffect(selectedAppId, refresh) {
        loading = true
        loadingError = ""
        entries = emptyList()
        val folder = withContext(Dispatchers.IO) { runCatching { SteamWorkshop.directory(context, selectedAppId) } }
        directory = folder.getOrNull()
        if (folder.isFailure) actionError = uiStr(R.string.steam_workshop_connect_folder_error)
        try {
            entries = withContext(Dispatchers.IO) { SteamWorkshop.subscriptions(context, selectedAppId) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { loadingError = error.message ?: uiStr(R.string.steam_workshop_connect_load_error) }
        finally { loading = false }
    }
    LaunchedEffect(entries, directory, selectedTransfer?.phase) {
        val root = directory
        val snapshot = entries
        installed = if (root == null) emptySet() else withContext(Dispatchers.IO) {
            snapshot.filter { SteamWorkshop.installed(context, it, root) }.mapTo(mutableSetOf()) { it.id }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            choosingFolder = true
            val id = folderAppId
            val result = withContext(Dispatchers.IO) { runCatching {
                val path = FileUtils.getFilePathFromUri(context, uri)
                check(!path.isNullOrBlank()) { uiStr(R.string.steam_workshop_connect_folder_error) }
                SteamWorkshop.setDirectory(context, id, File(path))
                SteamWorkshop.directory(context, id)
            } }
            if (selectedApp == id) {
                result.onSuccess { directory = it; actionError = "" }
                    .onFailure { actionError = uiStr(R.string.steam_workshop_connect_folder_error) }
            }
            choosingFolder = false
        }
    }
    fun openCommunity(url: String) {
        actionError = ""
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { actionError = uiStr(R.string.steam_workshop_connect_link_error) }
    }
    fun dismiss() { SteamWorkshop.cancel(owner); close() }

    Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        SteamDialogFullscreen()
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp), contentAlignment = Alignment.Center) {
            Surface(
                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().fillMaxHeight(.94f),
                shape = RoundedCornerShape(GlassTokens.CardRadius),
                color = glassSheetFill(), contentColor = glassTitleColor(), border = glassCardBorder(),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(uiStr(R.string.steam_workshop_connect_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = ::dismiss) { Text(uiStr(R.string.steam_workshop_connect_close)) }
                    }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                        item(key = "game") {
                            Box {
                                TextButton(onClick = { gameMenu = true }, enabled = games.isNotEmpty() && !active && !choosingFolder) {
                                    Text(uiStr(R.string.steam_workshop_connect_game,
                                        games.firstOrNull { it.appId == selectedAppId }?.name ?: "Steam $selectedAppId"),
                                        Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Icon(Icons.Outlined.ExpandMore, null)
                                }
                                DropdownMenu(expanded = gameMenu, onDismissRequest = { gameMenu = false }) {
                                    games.forEach { game ->
                                        DropdownMenuItem(text = { Text(game.name) }, onClick = {
                                            selectedAppId = game.appId; actionError = ""; gameMenu = false
                                        })
                                    }
                                }
                            }
                            if (games.isEmpty()) Text(uiStr(R.string.steam_workshop_connect_no_games), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                        }
                        item(key = "folder") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(uiStr(R.string.steam_workshop_connect_folder), style = MaterialTheme.typography.labelLarge)
                                Text(directory?.path.orEmpty(), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                                Text(uiStr(R.string.steam_workshop_connect_folder_help), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(modifier = Modifier.weight(1f), enabled = !active && !choosingFolder, onClick = {
                                        folderAppId = selectedAppId
                                        runCatching { picker.launch(null) }.onFailure { actionError = uiStr(R.string.steam_workshop_connect_folder_error) }
                                    }) { Text(uiStr(R.string.steam_workshop_connect_choose_folder)) }
                                    TextButton(modifier = Modifier.weight(1f), enabled = !active && !choosingFolder, onClick = {
                                        val id = selectedAppId
                                        choosingFolder = true
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) { runCatching {
                                                SteamWorkshop.setDirectory(context, id, null)
                                                SteamWorkshop.directory(context, id)
                                            } }
                                            if (selectedApp == id) result.onSuccess { directory = it; actionError = "" }
                                                .onFailure { actionError = it.message ?: uiStr(R.string.steam_workshop_connect_folder_error) }
                                            choosingFolder = false
                                        }
                                    }) { Text(uiStr(R.string.steam_workshop_connect_default_folder)) }
                                }
                            }
                        }
                        item(key = "community") {
                            Text(uiStr(R.string.steam_workshop_connect_community_help), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                            Row(Modifier.fillMaxWidth()) {
                                TextButton(modifier = Modifier.weight(1f), onClick = { openCommunity(SteamWorkshop.communityUrl(selectedAppId)) }) {
                                    Text(uiStr(R.string.steam_workshop_connect_community))
                                }
                                TextButton(modifier = Modifier.weight(1f), enabled = !loading && !active, onClick = { refresh++ }) {
                                    Text(uiStr(R.string.steam_workshop_connect_refresh))
                                }
                            }
                        }
                        if (actionError.isNotBlank()) item(key = "action-error") {
                            Text(actionError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        if (selectedTransfer != null) item(key = "transfer") {
                            WorkshopTransfer(selectedTransfer) { SteamWorkshop.cancel(owner) }
                        }
                        when {
                            loading -> item(key = "loading") {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(uiStr(R.string.steam_workshop_connect_loading), style = MaterialTheme.typography.bodySmall)
                            }
                            loadingError.isNotBlank() -> item(key = "load-error") {
                                Text(loadingError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            entries.isEmpty() -> item(key = "empty") {
                                Text(uiStr(R.string.steam_workshop_connect_empty), color = glassDescColor(), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        items(entries, key = { "item-${it.id}" }) { item ->
                            Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .45f), shape = RoundedCornerShape(16.dp), border = glassCardBorder()) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(item.title, style = MaterialTheme.typography.titleSmall)
                                    Text("${item.id} · ${Formatter.formatFileSize(context, item.size)}", style = MaterialTheme.typography.labelSmall, color = glassDescColor())
                                    if (item.fileName.isNotBlank()) Text(item.fileName, style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                                    if (item.updated > 0) Text(uiStr(R.string.steam_workshop_connect_updated,
                                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.updated * 1000))),
                                        style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                                    if (item.id in installed) Text(uiStr(R.string.steam_workshop_connect_installed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    if (!item.downloadable) Text(uiStr(R.string.steam_workshop_connect_community_only), style = MaterialTheme.typography.bodySmall, color = glassDescColor())
                                    Row(Modifier.fillMaxWidth()) {
                                        TextButton(modifier = Modifier.weight(1f), onClick = { openCommunity(item.communityUrl) }) {
                                            Text(uiStr(R.string.steam_workshop_connect_open_item))
                                        }
                                        TextButton(modifier = Modifier.weight(1f), enabled = !active && !choosingFolder && directory != null && item.downloadable, onClick = {
                                            val root = directory ?: return@TextButton
                                            actionError = ""
                                            runCatching { SteamWorkshop.download(context, item, root, owner) }
                                                .onSuccess { if (!it) actionError = uiStr(R.string.steam_workshop_connect_busy) }
                                                .onFailure { actionError = it.message ?: uiStr(R.string.steam_workshop_connect_download_error) }
                                        }) {
                                            Text(uiStr(if (item.id in installed) R.string.steam_workshop_connect_download_again else R.string.steam_workshop_connect_download))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkshopTransfer(transfer: SteamWorkshop.Transfer, cancel: () -> Unit) {
    val context = LocalContext.current
    val label = when (transfer.phase) {
        SteamWorkshop.Phase.Preparing -> R.string.steam_workshop_connect_preparing
        SteamWorkshop.Phase.Downloading -> R.string.steam_workshop_connect_downloading
        SteamWorkshop.Phase.Verifying -> R.string.steam_workshop_connect_verifying
        SteamWorkshop.Phase.Cancelling -> R.string.steam_workshop_connect_cancelling
        SteamWorkshop.Phase.Complete -> R.string.steam_workshop_connect_complete
        SteamWorkshop.Phase.Cancelled -> R.string.steam_workshop_connect_cancelled
        SteamWorkshop.Phase.Failed -> R.string.steam_workshop_connect_download_error
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(transfer.title, style = MaterialTheme.typography.titleSmall)
        Text(transfer.error.ifBlank { uiStr(label) }, color = if (transfer.phase == SteamWorkshop.Phase.Failed) MaterialTheme.colorScheme.error else glassDescColor(), style = MaterialTheme.typography.bodySmall)
        if (transfer.active) {
            if (transfer.total > 0 && transfer.phase in setOf(SteamWorkshop.Phase.Downloading, SteamWorkshop.Phase.Verifying)) {
                LinearProgressIndicator(progress = { (transfer.done.toFloat() / transfer.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text(uiStr(R.string.steam_workshop_connect_progress, Formatter.formatFileSize(context, transfer.done), Formatter.formatFileSize(context, transfer.total)),
                    style = MaterialTheme.typography.labelSmall, color = glassDescColor())
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = cancel, enabled = transfer.phase != SteamWorkshop.Phase.Cancelling) { Text(uiStr(R.string.steam_workshop_connect_cancel)) }
        }
        Text(transfer.directory, style = MaterialTheme.typography.labelSmall, color = glassDescColor())
        HorizontalDivider()
    }
}
