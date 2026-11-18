package com.winlator.cmod.steam.ui

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.core.FileUtils
import com.winlator.cmod.steam.SteamAchievements
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamDownloadSettings
import com.winlator.cmod.steam.SteamService
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamSettings
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.steam.SteamStorage
import com.winlator.cmod.steam.steamStatusText
import com.winlator.cmod.ui.components.GlassAlertDialog
import com.winlator.cmod.ui.components.GlassRow
import com.winlator.cmod.ui.components.GlassSectionHeader
import com.winlator.cmod.ui.components.GlassSwitchRow
import com.winlator.cmod.ui.components.GlassSurface
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassTitleColor
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Выход из аккаунта: общий для главного экрана и StoreSettingsActivity. */
fun performSteamSignOut(activity: Activity, onDone: () -> Unit) {
    if (SteamSession.downloading) {
        Toast.makeText(activity, uiStr(R.string.steam_ui_pause_logout), Toast.LENGTH_SHORT).show()
        return
    }
    SteamCredentials.clear(activity)
    File(activity.filesDir, "steam-library-cache.json").delete()
    SteamService.shutdown(activity)
    onDone()
}

/**
 * Настройки Steam в стекле. Используется тремя точками: таб «Настройки»
 * главного экрана, StoreSettingsActivity и гейт «Steam выключен».
 */
@Composable
fun SteamSettingsScreen(modifier: Modifier = Modifier, openSection: (Int) -> Unit = {}, signOut: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(SteamSettings.enabled(context)) }
    var tier by remember { mutableIntStateOf(SteamDownloadSettings.tier(context)) }
    var speedMenu by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(SteamStorage.root(context).path) }
    var help by remember { mutableStateOf("") }
    var showFolder by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                val path = FileUtils.getFilePathFromUri(context, uri)
                check(!path.isNullOrBlank()) { uiStr(R.string.steam_folder_unavailable) }
                SteamStorage.setRoot(context, File(path))
            } }
            error = result.exceptionOrNull()?.message.orEmpty()
            folder = SteamStorage.root(context).path
        }
    }

    fun speedLabel(index: Int) = uiStr(when (index) { 0 -> R.string.steam_ui_slow; 3 -> R.string.steam_ui_blazing; else -> R.string.steam_ui_fast })

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        GlassSectionHeader(uiStr(R.string.steam_ui_integration))
        GlassSurface(Modifier.fillMaxWidth()) {
            GlassSwitchRow(
                title = "Steam",
                desc = uiStr(R.string.steam_integration_short),
                icon = Icons.Outlined.Storefront,
                checked = enabled,
                onCheckedChange = { value ->
                    error = runCatching { SteamSettings.setEnabled(context, value) }.exceptionOrNull()?.message.orEmpty()
                    enabled = SteamSettings.enabled(context)
                },
            )
            GlassRow(title = uiStr(R.string.steam_ui_disabled_help), showChevron = false, onClick = { help = uiStr(R.string.steam_ui_disabled_help) })
        }
        if (error.isNotEmpty()) Text(steamStatusText(error), Modifier.padding(8.dp), color = androidx.compose.material3.MaterialTheme.colorScheme.error)
        if (enabled) {
            GlassSectionHeader(uiStr(R.string.steam_ui_account_downloads))
            GlassSurface(Modifier.fillMaxWidth()) {
                GlassRow(title = uiStr(R.string.steam_store_library), desc = uiStr(R.string.steam_store_library_help), icon = Icons.Outlined.EmojiEvents, onClick = { openSection(4) })
                GlassRow(title = uiStr(R.string.steam_ui_downloads), desc = uiStr(R.string.steam_store_downloads_help), icon = Icons.Outlined.Download, onClick = { openSection(1) })
                GlassRow(title = uiStr(R.string.steam_ui_refresh_library), desc = uiStr(R.string.steam_ui_refresh_library_help), icon = Icons.Outlined.Sync, onClick = { SteamSession.retryLibrary() })
                GlassRow(title = uiStr(R.string.steam_store_location), desc = folder, icon = Icons.Outlined.FolderOpen, onClick = { showFolder = true })
            }
            GlassSectionHeader(uiStr(R.string.steam_store_features))
            GlassSurface(Modifier.fillMaxWidth()) {
                listOf("achievement-notifications" to R.string.steam_achievement_notifications, "achievement-sync" to R.string.steam_achievement_sync, "social" to R.string.steam_friends).forEach { (key, label) ->
                    var checked by remember(key) { mutableStateOf(context.getSharedPreferences("steam-settings", 0).getBoolean(key, key == "achievement-notifications")) }
                    GlassSwitchRow(
                        title = uiStr(label),
                        icon = when (key) { "social" -> Icons.Outlined.PeopleOutline; "achievement-sync" -> Icons.Outlined.Sync; else -> Icons.Outlined.EmojiEvents },
                        checked = checked,
                        enabled = !SteamSession.gameActive,
                        onCheckedChange = { value ->
                            checked = value
                            context.getSharedPreferences("steam-settings", 0).edit().putBoolean(key, value).apply()
                            if (key == "social") SteamSession.work {
                                SteamSession.session?.setAutoPersonaOnline(value)
                                SteamSession.session?.setPersonaState(if (value) 1 else 0)
                                if (value) SteamSocial.appEvent(context)
                            }
                            if (key == "achievement-sync" && value) SteamAchievements.syncPending(context)
                        },
                    )
                }
            }
            GlassSectionHeader(uiStr(R.string.steam_ui_download_speed))
            GlassSurface(Modifier.fillMaxWidth()) {
                Box {
                    GlassRow(title = uiStr(R.string.steam_ui_download_speed), value = speedLabel(tier), icon = Icons.Outlined.Speed, onClick = { speedMenu = true }, showChevron = false)
                    DropdownMenu(speedMenu, { speedMenu = false }) {
                        SteamDownloadSettings.tiers.forEach { index ->
                            DropdownMenuItem(text = { Text(speedLabel(index)) }, onClick = { tier = index; SteamDownloadSettings.setTier(context, index); speedMenu = false })
                        }
                    }
                }
            }
            GlassSectionHeader(uiStr(R.string.steam_ui_sign_out))
            GlassSurface(Modifier.fillMaxWidth()) {
                GlassRow(title = uiStr(R.string.steam_ui_sign_out), icon = Icons.Outlined.Storefront, onClick = { confirmSignOut = true }, showChevron = false)
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    if (help.isNotBlank()) {
        GlassAlertDialog(
            onDismissRequest = { help = "" },
            title = uiStr(R.string.steam_ui_integration),
            confirmText = uiStr(R.string.ui_okay),
            onConfirm = { help = "" },
            dismissText = uiStr(R.string.ui_close),
            onDismiss = { help = "" },
        ) { Text(help, color = glassDescColor()) }
    }
    if (showFolder) {
        GlassAlertDialog(
            onDismissRequest = { showFolder = false },
            title = uiStr(R.string.steam_store_location),
            confirmText = uiStr(R.string.steam_choose_folder),
            onConfirm = { showFolder = false; picker.launch(null) },
            dismissText = uiStr(R.string.steam_default_folder),
            dismissEnabled = !SteamSession.downloading && !SteamSession.gameActive,
            onDismiss = {
                error = runCatching { SteamStorage.setRoot(context, null) }.exceptionOrNull()?.message.orEmpty()
                folder = SteamStorage.root(context).path
                showFolder = false
            },
            confirmEnabled = !SteamSession.downloading && !SteamSession.gameActive,
        ) {
            Text(folder, color = glassDescColor(), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            Text(uiStr(R.string.steam_folder_help), color = glassDescColor(), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        }
    }
    if (confirmSignOut) {
        GlassAlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = uiStr(R.string.steam_ui_sign_out),
            confirmText = uiStr(R.string.steam_ui_sign_out),
            onConfirm = { confirmSignOut = false; signOut() },
            dismissText = uiStr(R.string.steam_ui_cancel),
            onDismiss = { confirmSignOut = false },
        ) { Text(uiStr(R.string.steam_ui_account_downloads), color = glassDescColor()) }
    }
}
