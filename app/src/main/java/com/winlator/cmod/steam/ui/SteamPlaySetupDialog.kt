package com.winlator.cmod.steam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.winlator.cmod.R
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.steam.SteamCatalog
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamGames
import com.winlator.cmod.steam.SteamLaunch
import com.winlator.cmod.steam.SteamSettings
import com.winlator.cmod.ui.screens.ContainerEditScreen
import com.winlator.cmod.ui.screens.ShortcutSettingsScreen
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Настройки игры в стиле CronyX: один стеклянный лист вместо системных
 * настроек контейнера. Первый запуск добавляет выбор контейнера.
 */
@Composable
fun SteamPlaySetupDialog(id: Int, play: Boolean, done: (Shortcut) -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val containerManager = remember { ContainerManager(context) }
    var containers by remember { mutableStateOf<List<Container>>(emptyList()) }
    var selected by remember { mutableStateOf<Container?>(null) }
    var existing by remember { mutableStateOf<Shortcut?>(null) }
    var executables by remember { mutableStateOf<List<String>>(emptyList()) }
    var exe by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("RealSteam") }
    var screenSize by remember { mutableStateOf("") }
    var forceFullscreen by remember { mutableStateOf(false) }
    var screenMenu by remember { mutableStateOf(false) }
    var exeMenu by remember { mutableStateOf(false) }
    var containerMenu by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var showContainerSettings by remember { mutableStateOf(false) }
    var showShortcutSettings by remember { mutableStateOf(false) }

    val screenSizes = remember { context.resources.getStringArray(R.array.screen_size_entries).filterNot { it.startsWith("Custom") } }
    val locked = existing != null

    LaunchedEffect(id) {
        val result = withContext(Dispatchers.IO) { runCatching {
            val all = containerManager.containers
            val old = SteamGames.shortcut(context, id)
            val directory = SteamGames.directory(context, id)
            val info = SteamGames.info(context, id)
            val suggested = SteamCatalog.executables(info, directory)
            val files = directory.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                .filter { it.isFile && it.extension.equals("exe", true) && it.canonicalFile.toPath().startsWith(directory.toPath()) }
                .map { it.relativeTo(directory).invariantSeparatorsPath }.sorted().toList()
            Triple(all, old, (suggested + files).distinct()) to info
        } }
        result.onSuccess { (data, info) ->
            val (all, old, files) = data
            containers = all
            selected = all.firstOrNull { it.id == old?.container?.id } ?: all.firstOrNull()
            existing = old
            executables = files
            exe = old?.getExtra("steamExecutable").orEmpty()
            mode = SteamSettings.mode(context, id)
            val container = selected
            val initial = old?.getExtra("screenSize", container?.screenSize ?: "").orEmpty()
            screenSize = screenSizes.firstOrNull { it.split(" ").firstOrNull() == initial }
                ?: screenSizes.firstOrNull { it.split(" ").firstOrNull() == container?.screenSize }
                ?: screenSizes.firstOrNull().orEmpty()
            forceFullscreen = old?.getExtra("forceFullscreen", "0") == "1"
            title = old?.let { SteamGames.displayName(it) }.orEmpty()
                .ifBlank { info.optJSONObject("common")?.optString("name").orEmpty() }
        }.onFailure { error = it.message.orEmpty() }
    }

    fun save() {
        if (busy) return
        busy = true
        error = ""
        val previousMode = SteamSettings.mode(context, id)
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                check(SteamSettings.enabled(context)) { uiStr(R.string.steam_ui_enable_signin) }
                if (mode == "RealSteam") {
                    check(SteamCredentials.load(context) != null) { uiStr(R.string.steam_ui_enable_signin) }
                }
                val container = selected ?: throw IllegalStateException(uiStr(R.string.steam_ui_create_container))
                check(exe.isNotBlank()) { uiStr(R.string.steam_ui_configure_mode_exe) }
                SteamSettings.setMode(context, id, mode)
                if (existing == null) SteamGames.draft(context, id, container)
                val file = SteamLaunch.createShortcut(context, container, id, SteamGames.info(context, id), exe)
                Shortcut(container, file).apply {
                    putExtra("steamExecutable", exe)
                    putExtra("steamConfigured", "1")
                    val size = screenSize.split(" ").firstOrNull()?.takeIf { it != container.screenSize }
                    putExtra("screenSize", size)
                    putExtra("forceFullscreen", if (forceFullscreen) "1" else null)
                    saveData()
                }
            } }
            busy = false
            result.onSuccess { shortcut ->
                context.getSharedPreferences("steam-settings", 0).edit().putInt("steam-container-$id", shortcut.container.id).apply()
                SteamGames.changed()
                done(shortcut)
            }.onFailure {
                SteamSettings.setMode(context, id, previousMode)
                error = it.message ?: uiStr(R.string.ui_unknown_error)
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) dismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        if ((showContainerSettings || showShortcutSettings) && selected != null) {
            BackHandler { showContainerSettings = false; showShortcutSettings = false }
            Box(Modifier.fillMaxSize()) {
                BpBackdrop()
                val current = existing
                if (showShortcutSettings && current != null) {
                    ShortcutSettingsScreen(
                        shortcut = current,
                        steamStyle = true,
                        onBack = {
                            showShortcutSettings = false
                            existing = SteamGames.shortcut(context, id)
                        },
                    )
                } else {
                    ContainerEditScreen(
                        containerManager = containerManager,
                        containerId = selected!!.id,
                        isEditMode = true,
                        steamStyle = true,
                        onBack = { showContainerSettings = false },
                    )
                }
            }
        } else {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)),
            contentAlignment = Alignment.Center,
        ) {
            BpGlassPanel(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 18.dp, vertical = 24.dp).heightIn(max = 720.dp),
                shape = RoundedCornerShape(28.dp),
                tint = BpColors.Accent.copy(alpha = 0.035f),
            ) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Box(Modifier.fillMaxWidth().height(176.dp)) {
                        SteamArt("https://shared.steamstatic.com/store_item_assets/steam/apps/$id/library_hero.jpg", Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.1f), Color.Black.copy(alpha = 0.82f)))))
                        Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                            Text(uiStr(R.string.steam_game_settings).uppercase(), color = BpColors.AccentSoft, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(title.ifBlank { "App $id" }, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        BpFlatIcon(Icons.Outlined.Close, uiStr(R.string.ui_close), Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                            if (!busy) dismiss()
                        }
                    }

                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(uiStr(R.string.steam_game_settings_launch).uppercase(), color = BpColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        SetupRow(
                            label = uiStr(R.string.steam_game_settings_container),
                            value = selected?.name ?: uiStr(R.string.steam_ui_create_container),
                            enabled = !locked && !busy,
                            onClick = { containerMenu = true },
                        )
                        Box {
                            DropdownMenu(containerMenu, { containerMenu = false }, containerColor = Color(0xFF151821)) {
                                containers.forEach { c ->
                                    DropdownMenuItem(text = { Text(c.name, color = BpColors.Text) }, onClick = {
                                        selected = c
                                        screenSize = screenSizes.firstOrNull { it.split(" ").firstOrNull() == c.screenSize } ?: screenSize
                                        containerMenu = false
                                    })
                                }
                            }
                        }
                        BpButton(
                            text = uiStr(R.string.steam_game_settings_advanced),
                            modifier = Modifier.fillMaxWidth(),
                            icon = Icons.Outlined.Settings,
                            enabled = selected != null && !busy,
                        ) { showContainerSettings = true }
                        BpButton(
                            text = uiStr(R.string.steam_game_settings_shortcut),
                            modifier = Modifier.fillMaxWidth(),
                            icon = Icons.Outlined.Tune,
                            enabled = existing != null && !busy,
                        ) { showShortcutSettings = true }
                        SetupRow(
                            label = uiStr(R.string.steam_game_settings_executable),
                            value = exe.ifBlank { uiStr(R.string.steam_ui_choose_exe) },
                            enabled = !busy,
                            onClick = { exeMenu = true },
                        )
                        Box {
                            DropdownMenu(exeMenu, { exeMenu = false }, Modifier.heightIn(max = 280.dp), containerColor = Color(0xFF151821)) {
                                executables.forEach { path ->
                                    DropdownMenuItem(text = { Text(path, color = BpColors.Text) }, onClick = { exe = path; exeMenu = false })
                                }
                            }
                        }
                        Text(
                            uiStr(R.string.steam_game_settings_mode).uppercase(), color = BpColors.Dim,
                            fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BpPill(uiStr(R.string.steam_ui_client), selected = mode == "RealSteam") { if (!busy) mode = "RealSteam" }
                            BpPill(uiStr(R.string.steam_ui_offline), selected = mode == "Goldberg") { if (!busy) mode = "Goldberg" }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text(uiStr(R.string.steam_game_settings_screen).uppercase(), color = BpColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        SetupRow(
                            label = uiStr(R.string.screen_size),
                            value = screenSize.ifBlank { "—" },
                            enabled = !busy,
                            onClick = { screenMenu = true },
                        )
                        Box {
                            DropdownMenu(screenMenu, { screenMenu = false }, containerColor = Color(0xFF151821)) {
                                screenSizes.forEach { size ->
                                    DropdownMenuItem(text = { Text(size, color = BpColors.Text) }, onClick = { screenSize = size; screenMenu = false })
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(uiStr(R.string.force_fullscreen), color = BpColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                            Switch(
                                checked = forceFullscreen,
                                onCheckedChange = { forceFullscreen = it },
                                enabled = !busy,
                                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = BpColors.Accent),
                            )
                        }

                        if (error.isNotBlank()) {
                            Text(error, color = BpColors.Red, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                        }
                        if (busy) {
                            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = BpColors.Accent)
                                Text(uiStr(R.string.steam_ui_preparing), color = BpColors.Dim, fontSize = 13.sp)
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BpButton(uiStr(R.string.steam_ui_cancel), enabled = !busy) { dismiss() }
                            Spacer(Modifier.weight(1f))
                            BpBigButton(
                                uiStr(if (play) R.string.ui_play else R.string.steam_ui_save_launch),
                                if (play) Icons.Outlined.PlayArrow else Icons.Outlined.FolderOpen,
                                enabled = !busy && selected != null && exe.isNotBlank(),
                                onClick = { save() },
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun SetupRow(label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = BpColors.Dim, fontSize = 13.sp)
        Text(value, Modifier.weight(1.3f), color = BpColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = BpColors.Dim)
    }
}
