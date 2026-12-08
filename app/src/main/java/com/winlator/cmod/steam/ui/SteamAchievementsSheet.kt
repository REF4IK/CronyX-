package com.winlator.cmod.steam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamAchievements
import com.winlator.cmod.steam.SteamDialogFullscreen
import com.winlator.cmod.steam.SteamUserData
import com.winlator.cmod.steam.observeSteam
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** Complete account-bound list; cached rows remain readable during refresh and offline. */
@Composable
fun SteamAchievementsSheet(appId: Int, close: () -> Unit) {
    val context = LocalContext.current
    val steam = observeSteam()
    val account = SteamUserData.accountId(context)
    val revision = SteamUserData.contentRevision.intValue
    val load = SteamUserData.state(context, "achievements-$appId")
    val sync = SteamAchievements.syncState(context, appId)
    val cached by produceState<Triple<Long, Int, List<SteamUserData.Achievement>?>?>(null, account, appId, revision) {
        value = withContext(Dispatchers.IO) {
            Triple(account, appId, SteamUserData.achievementData(context, appId, account)?.let { SteamUserData.parseAchievements(it, appId) })
        }
    }
    val achievements = cached?.takeIf { it.first == account && it.second == appId }?.third
    LaunchedEffect(appId, account, steam.signedIn, steam.gameActive) {
        if (steam.signedIn && !steam.gameActive) SteamUserData.refreshAchievements(context, appId)
    }
    val canRefresh = account > 0 && steam.signedIn && !steam.gameActive && !load.loading
    val unlocked = achievements.orEmpty().count { it.unlocked }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        SteamDialogFullscreen()
        Surface(Modifier.fillMaxSize(), color = BpColors.Bg, contentColor = BpColors.Text) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(uiStr(R.string.steam_userdata_achievements_title), style = MaterialTheme.typography.headlineSmall)
                        if (achievements != null) Text(uiStr(R.string.steam_userdata_achievements_count, unlocked, achievements.size), color = BpColors.Dim, style = MaterialTheme.typography.bodyMedium)
                    }
                    IconButton(onClick = close) { Icon(Icons.Outlined.Close, uiStr(R.string.ui_close)) }
                }
                if (!achievements.isNullOrEmpty()) LinearProgressIndicator(
                    progress = { unlocked.toFloat() / achievements.size }, modifier = Modifier.fillMaxWidth(),
                    color = BpColors.Accent, trackColor = BpColors.CardLight,
                )
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (load.loading) item(key = "loading") {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(uiStr(R.string.steam_userdata_loading), Modifier.padding(top = 8.dp), color = BpColors.Dim)
                    }
                    if (load.error.isNotBlank()) item(key = "error") { Text(load.error, color = MaterialTheme.colorScheme.error) }
                    if (steam.gameActive || !steam.signedIn) item(key = "connection") {
                        Text(uiStr(if (steam.gameActive) R.string.steam_userdata_game_active else R.string.steam_userdata_connect), color = BpColors.Dim)
                    }
                    if (achievements?.isEmpty() == true && !load.loading) item(key = "empty") {
                        Text(uiStr(R.string.steam_userdata_empty), color = BpColors.Dim)
                    }
                    items(achievements.orEmpty(), key = { it.key }) { achievement -> AchievementRow(achievement) }
                    item(key = "sync") {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(BpColors.Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(when {
                                !sync.enabled -> uiStr(R.string.steam_userdata_sync_disabled)
                                sync.loading -> uiStr(R.string.steam_userdata_sync_running)
                                sync.achievements + sync.stats > 0 -> uiStr(R.string.steam_userdata_sync_pending, sync.achievements, sync.stats)
                                else -> uiStr(R.string.steam_userdata_sync_ready)
                            }, color = BpColors.Dim, style = MaterialTheme.typography.bodySmall)
                            if (sync.warning.isNotBlank()) Text(sync.warning, color = BpColors.Dim, style = MaterialTheme.typography.bodySmall)
                            if (sync.error.isNotBlank()) Text(sync.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            if (sync.enabled && sync.achievements + sync.stats > 0) TextButton(
                                enabled = canRefresh && !sync.loading && !steam.libraryLoading,
                                onClick = { SteamAchievements.syncPending(context, force = true, appId = appId) },
                            ) { Text(uiStr(R.string.steam_userdata_sync_retry)) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = canRefresh, onClick = { SteamUserData.refreshAchievements(context, appId, force = true) }) {
                        Text(uiStr(if (load.error.isNotBlank()) R.string.steam_userdata_retry else R.string.steam_userdata_refresh))
                    }
                    TextButton(onClick = close) { Text(uiStr(R.string.ui_close)) }
                }
            }
        }
    }
}

@Composable
private fun AchievementRow(achievement: SteamUserData.Achievement) {
    val number = remember { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 } }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(BpColors.Card).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(BpColors.CardLight), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.EmojiEvents, null, tint = if (achievement.unlocked) BpColors.Accent else BpColors.Dim)
            if (achievement.icon.isNotBlank()) SteamArt(achievement.icon, Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(if (achievement.hidden) uiStr(R.string.steam_userdata_hidden) else achievement.title, style = MaterialTheme.typography.titleSmall)
            Text(if (achievement.hidden) uiStr(R.string.steam_userdata_hidden_help) else achievement.description, color = BpColors.Dim, style = MaterialTheme.typography.bodySmall)
            Text(when {
                !achievement.unlocked -> uiStr(R.string.steam_userdata_locked)
                achievement.unlockedAt > 0 && achievement.unlockedAt <= Long.MAX_VALUE / 1000 -> uiStr(R.string.steam_userdata_unlocked_at, date.format(Date(achievement.unlockedAt * 1000)))
                else -> uiStr(R.string.steam_userdata_unlocked_unknown)
            }, color = if (achievement.unlocked) BpColors.BlueText else BpColors.Dim, style = MaterialTheme.typography.labelSmall)
            val current = achievement.progress
            val maximum = achievement.progressMax
            if (current != null && maximum != null && maximum > 0) {
                LinearProgressIndicator(progress = { (current / maximum).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = BpColors.Accent, trackColor = BpColors.CardLight)
                Text(uiStr(R.string.steam_userdata_progress, number.format(current), number.format(maximum)), color = BpColors.Dim, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
