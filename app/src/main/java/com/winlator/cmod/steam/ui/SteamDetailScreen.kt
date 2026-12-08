package com.winlator.cmod.steam.ui

import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.winlator.cmod.FileManagerActivity
import com.winlator.cmod.R
import com.winlator.cmod.XServerDisplayActivity
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.steam.SteamActivityLog
import com.winlator.cmod.steam.SteamCatalog
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamGames
import com.winlator.cmod.steam.SteamInstallOptions
import com.winlator.cmod.steam.SteamLaunch
import com.winlator.cmod.steam.SteamLibrary
import com.winlator.cmod.steam.SteamNativeCloud
import com.winlator.cmod.steam.SteamNews
import com.winlator.cmod.steam.SteamNewsEntry
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamSettings
import com.winlator.cmod.steam.SteamStoreMetadata
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.steam.SteamDownloadState
import com.winlator.cmod.steam.SteamUserData
import com.winlator.cmod.steam.rememberSteamGameSnapshot
import com.winlator.cmod.steam.rememberSteamUserSnapshot
import com.winlator.cmod.ui.library.GameSavesComposeDialog
import com.winlator.cmod.ui.library.HomeShortcuts
import com.winlator.cmod.ui.components.glassFillBrush
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun readableSize(bytes: Long): String = if (bytes >= 1073741824L) "%.1f GiB".format(bytes / 1073741824.0)
    else "%.1f MiB".format(bytes / 1048576.0)

private enum class DetailTab { ACTIVITY, PERSONAL, COMMUNITY, ABOUT }

private data class CommunityItem(val name: String, val thumb: String, val url: String, val video: Boolean)

private data class DetailMetadata(
    val pics: JSONObject = JSONObject(),
    val store: JSONObject = JSONObject(),
    val installedInfo: JSONObject = JSONObject(),
    val loading: Boolean = true,
    val failed: Boolean = false,
)

/**
 * Страница игры Big Picture (photooo/6-10):
 * hero, панель установки, вкладки Активность/Личное/Сообщество/Об игре.
 * Весь клей запуска сохранён из прежнего экрана.
 */
@Composable
fun SteamDetailScreen(
    id: Int,
    state: SteamUiSnapshot,
    onClose: () -> Unit,
    onAccount: () -> Unit,
    signOut: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? androidx.fragment.app.FragmentActivity
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("steam-settings", 0) }
    val notesPrefs = remember { context.getSharedPreferences("steam-notes", 0) }
    val postsPrefs = remember { context.getSharedPreferences("steam-posts", 0) }

    var preparing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var removingBusy by remember { mutableStateOf(false) }
    var showPlaySetup by remember { mutableStateOf(false) }
    var playSetupLaunch by remember { mutableStateOf(true) }
    var cancelDownload by remember { mutableStateOf(false) }
    var showCloud by remember { mutableStateOf(false) }
    var cloudContainer by remember { mutableStateOf<com.winlator.cmod.container.Container?>(null) }
    var favorite by remember(id, SteamGames.version) { mutableStateOf(prefs.getBoolean("favorite-$id", false)) }
    var mode by remember(id, SteamGames.version) { mutableStateOf(SteamSettings.mode(context, id)) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var gearMenu by remember { mutableStateOf(false) }
    var showDlc by remember(id) { mutableStateOf(false) }
    var showWorkshop by remember(id) { mutableStateOf(false) }
    var showAchievements by remember(id) { mutableStateOf(false) }
    var showMoveInstall by remember(id) { mutableStateOf(false) }
    var metadataRetry by remember(id) { mutableIntStateOf(0) }
    var feedLang by remember { mutableStateOf(prefs.getString("feed-lang", "russian") ?: "russian") }

    BackHandler { onClose() }

    val user = rememberSteamUserSnapshot(context)
    val avatarHash = user.profile.optString("avatarHash")
    val clock = rememberClockText()

    val gamesVersion = SteamGames.version
    val installed = remember(id, gamesVersion) { File(context.filesDir, "steam-library/$id.json").isFile }
    // The singleton active ID cannot represent a second request waiting behind it.
    val queueItems by produceState(SteamSession.downloadQueueSnapshot(), id) {
        while (true) {
            val current = SteamSession.downloadQueueSnapshot()
            if (current != value) value = current
            delay(400)
        }
    }
    val downloadItem = queueItems.firstOrNull { it.id == id }
    val snapshot = rememberSteamGameSnapshot(context, id)
    val ach = snapshot.achievements

    val modeProgress = if (installed) SteamLaunch.modeStatus(id) else null
    val modeBusy = modeProgress?.busy == true

    val hero = rememberSteamArtBitmap(id, "hero") ?: rememberSteamArtBitmap(id, "banner")
    val cover = rememberSteamArtBitmap(id, "cover")

    val data by produceState(DetailMetadata(), id, state.signedIn, installed, gamesVersion, metadataRetry) {
        value = DetailMetadata()
        value = withContext(Dispatchers.IO) {
            val record = if (installed) runCatching { SteamGames.info(context, id) }.getOrDefault(JSONObject()) else JSONObject()
            val live = if (state.signedIn && !state.gameActive) runCatching { SteamSession.info(id) }.getOrNull() else null
            DetailMetadata(live ?: record, runCatching { SteamStoreMetadata.fetch(id) }.getOrDefault(JSONObject()), record,
                loading = false, failed = state.signedIn && live == null)
        }
    }
    val pics = data.pics
    val store = data.store
    val title = snapshot.info.optJSONObject("common")?.optString("name").orEmpty().ifBlank {
        pics.optJSONObject("common")?.optString("name").orEmpty().ifBlank { "App $id" }
    }
    val selection by rememberSteamInstallSelection(id, state.signedIn)
    val downloadSize = remember(pics, selection) {
        if (selection.dlc.isNotEmpty()) 0L else runCatching {
            SteamCatalog.selectDepots(pics, id, selection.branch, selection.language,
                betaKey = { appId, version -> SteamInstallOptions.betaKey(context, appId, version) }).sumOf { it.size }
        }.getOrDefault(0L)
    }
    val installedSize by produceState<Long?>(null, id, installed, gamesVersion) {
        value = if (!installed) null else withContext(Dispatchers.IO) {
            runCatching {
                SteamGames.directory(context, id).walkTopDown()
                    .onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                    .filter { it.isFile }.sumOf { it.length() }
            }.getOrNull()
        }
    }
    val community = remember(store) { communityItems(store) }

    val cachedNews = remember(id, feedLang) { SteamNews.cached(context, listOf(id), feedLang) }
    var newsReady by remember(id, feedLang) { mutableStateOf(false) }
    val news by produceState(cachedNews, id, feedLang) {
        value = withContext(Dispatchers.IO) {
            SteamNews.fetch(context, listOf(id), feedLang).ifEmpty { SteamNews.cached(context, listOf(id), feedLang) }
        }
        newsReady = true
    }

    var posts by remember(id) { mutableStateOf(loadLines(postsPrefs, "posts-$id")) }
    var postText by remember(id) { mutableStateOf("") }
    var notes by remember(id) { mutableStateOf(loadLines(notesPrefs, "notes-$id")) }
    var noteOpen by remember { mutableStateOf(false) }
    var noteDraft by remember { mutableStateOf("") }

    val listState = rememberLazyListState()
    val hazeState = remember { HazeState() }
    fun openUrl(url: String) = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    fun notice(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    LaunchedEffect(id) {
        SteamLibrary.requestArtwork(context, "steam://$id", "hero")
        SteamLibrary.requestArtwork(context, "steam://$id", "banner")
    }

    LaunchedEffect(id, state.signedIn, state.gameActive) {
        if (state.signedIn && !state.gameActive) SteamUserData.refreshAchievements(context, id, true)
    }
    LaunchedEffect(state.downloading, state.gameActive) {
        if ((state.downloading || state.gameActive) && playSetupLaunch) showPlaySetup = false
    }

    val onPlay: () -> Unit = {
        if (preparing || modeBusy || state.gameActive || SteamSession.gameActive) Unit
        else if (!installed) {
            if (!state.signedIn) notice(uiStr(R.string.steam_ui_enable_signin))
            else if (downloadItem?.state == SteamDownloadState.QUEUED || downloadItem?.active == true) Unit
            else if (state.downloading && state.id == id) Unit
            else SteamSession.install(id)
        } else if (state.downloading || SteamSession.hasActiveDownload()) {
            notice(uiStr(R.string.steam_details_pause_before_play))
        } else {
            val current = SteamGames.shortcut(context, id)
            if (current == null || !SteamGames.configured(context, id)) { playSetupLaunch = true; showPlaySetup = true }
            else if (!SteamSettings.enabled(context) || (SteamSettings.mode(context, id) == "RealSteam" && SteamCredentials.load(context) == null)) notice(uiStr(R.string.steam_ui_enable_signin))
            else if (SteamNativeCloud.busy) notice(uiStr(R.string.steam_native_cloud_busy))
            else if (preparing || SteamSession.hasActiveDownload() || SteamSession.gameActive || SteamLaunch.modeStatus(id)?.busy == true) Unit
            else {
                preparing = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching {
                        SteamLaunch.prepareConfigured(context, current, SteamSettings.mode(context, id))
                    } }
                    preparing = false
                    result.onSuccess { prepared ->
                        SteamActivityLog.recordSelf(context, id, title)
                        context.startActivity(Intent(context, XServerDisplayActivity::class.java)
                            .putExtra("container_id", prepared.container.id)
                            .putExtra("shortcut_path", prepared.file.path)
                            .putExtra("shortcut_name", title)
                            .putExtra("return_to_steam_library", true)
                            .putExtra("steam_library_app_id", id))
                    }.onFailure { notice(it.message.orEmpty()) }
                }
            }
        }
    }
    val onConfigure: () -> Unit = {
        if (SteamSession.gameActive) notice(uiStr(R.string.steam_ui_exit_configure))
        else if (SteamSession.hasActiveDownload()) notice(uiStr(R.string.steam_details_pause_before_play))
        else if (SteamLaunch.modeStatus(id)?.busy == true) Unit
        else { playSetupLaunch = false; showPlaySetup = true }
    }
    val onSaves: () -> Unit = {
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching {
                SteamGames.shortcut(context, id) ?: SteamGames.draft(context, id, ContainerManager(context).containers.firstOrNull() ?: error(uiStr(R.string.steam_ui_create_container)))
            } }
            found.onSuccess { value ->
                if (SteamSettings.mode(context, id) == "RealSteam") { cloudContainer = value.container; showCloud = true }
                else activity?.let { owner ->
                    val fm = owner.supportFragmentManager
                    val host = fm.findFragmentByTag("steam-saves-host") ?: Fragment().also {
                        fm.beginTransaction().add(it, "steam-saves-host").commitNow()
                    }
                    GameSavesComposeDialog.show(host, value)
                }
            }.onFailure { notice(it.message.orEmpty()) }
        }
    }
    val onHome: () -> Unit = {
        val current = SteamGames.shortcut(context, id)
        if (current != null && SteamGames.configured(context, id)) activity?.let { HomeShortcuts.pin(it, current) }
        else notice(uiStr(R.string.steam_ui_configure_game_first))
    }
    val onMode: (String) -> Unit = { newMode ->
        if (preparing || SteamSession.hasActiveDownload() || SteamSession.gameActive || SteamLaunch.modeStatus(id)?.busy == true) Unit
        else {
            val current = SteamGames.shortcut(context, id)
            if (current == null || current.getExtra("steamConfigured") != "1") {
                SteamSettings.setMode(context, id, newMode); SteamGames.changed()
            } else if (current.getExtra("steamLaunchMode") == newMode && SteamSettings.mode(context, id) == newMode) Unit
            else SteamLaunch.switchMode(context.applicationContext, current, newMode) { error -> notice(error) }
        }
        mode = SteamSettings.mode(context, id)
    }

    val playLabel = when {
        preparing || modeBusy -> uiStr(R.string.steam_ui_preparing)
        !installed && downloadItem?.active == true -> uiStr(R.string.steam_ui_downloading)
        !installed && downloadItem?.state == SteamDownloadState.QUEUED -> uiStr(R.string.steam_details_queued)
        !installed && downloadItem?.resumable == true -> uiStr(R.string.steam_ui_resume)
        !installed && state.downloading -> uiStr(R.string.steam_details_queue_install)
        !installed -> uiStr(R.string.steam_bp_install)
        SteamGames.configured(context, id) -> uiStr(R.string.ui_play)
        else -> uiStr(R.string.steam_ui_configure_first)
    }
    // A new install is enqueueable even while another app is downloading. Only the
    // already-active same app is disabled; installed-game launch waits for any active job.
    val playEnabled = !preparing && !modeBusy && !state.gameActive &&
        if (installed) !state.downloading && !SteamSession.hasActiveDownload()
        else state.signedIn && downloadItem?.state != SteamDownloadState.QUEUED && downloadItem?.active != true &&
            (downloadItem?.resumable == true || (!data.loading && pics.optJSONObject("depots") != null))

    Box(Modifier.fillMaxSize().hazeSource(hazeState)) {
        SteamBackdrop(hero)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "hero") {
                val heroShape = RoundedCornerShape(26.dp)
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                        .clip(heroShape).background(Color(0xFF12212E))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), heroShape)
                        .aspectRatio(3.4f),
                ) {
                    if (hero != null) Image(hero, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Text(title, Modifier.align(Alignment.Center), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent, BpColors.Bg.copy(alpha = 0.85f)))))
                }
            }
            item(key = "actions") {
                BpGlassPanel(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    shape = RoundedCornerShape(24.dp),
                    tint = BpColors.Accent.copy(alpha = 0.035f),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BpBigButton(playLabel, if (installed) Icons.Outlined.PlayArrow else Icons.Outlined.Download, enabled = playEnabled, onClick = onPlay)
                            Spacer(Modifier.weight(1f))
                            BpIconButton(Icons.Outlined.SportsEsports, uiStr(R.string.ui_play), enabled = playEnabled, onClick = onPlay)
                            Box {
                                BpIconButton(Icons.Outlined.Settings, uiStr(R.string.ui_configure), enabled = !modeBusy, onClick = { gearMenu = true })
                                DropdownMenu(gearMenu, { gearMenu = false }, containerColor = Color(0xFF151821)) {
                                    DropdownMenuItem(text = { Text(uiStr(R.string.ui_configure), color = BpColors.Text) }, enabled = installed && !state.downloading && !state.gameActive, onClick = { gearMenu = false; onConfigure() })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_ui_choose_exe), color = BpColors.Text) }, enabled = installed && !state.downloading && !state.gameActive, onClick = {
                                        gearMenu = false; playSetupLaunch = false; showPlaySetup = true
                                    })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_details_verify), color = BpColors.Text) }, enabled = installed && state.signedIn && !state.downloading && !state.gameActive, onClick = { gearMenu = false; SteamSession.verify(id) })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_details_update), color = BpColors.Text) }, enabled = installed && state.signedIn && !state.downloading && !state.gameActive, onClick = { gearMenu = false; SteamSession.update(id) })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_move_install_title), color = BpColors.Text) }, enabled = installed && !state.downloading && !state.gameActive, onClick = { gearMenu = false; showMoveInstall = true })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_details_dlc_title), color = BpColors.Text) }, onClick = { gearMenu = false; showDlc = true })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_details_workshop), color = BpColors.Text) }, onClick = { gearMenu = false; showWorkshop = true })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_details_achievements), color = BpColors.Text) }, onClick = { gearMenu = false; showAchievements = true })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.ui_saves), color = BpColors.Text) }, enabled = installed, onClick = { gearMenu = false; onSaves() })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.ui_add_to_home), color = BpColors.Text) }, enabled = installed, onClick = { gearMenu = false; onHome() })
                                    DropdownMenuItem(text = { Text(uiStr(if (favorite) R.string.steam_ui_unfavorite else R.string.steam_ui_favorite), color = BpColors.Text) }, onClick = {
                                        gearMenu = false
                                        favorite = !favorite
                                        prefs.edit().putBoolean("favorite-$id", favorite).apply()
                                        SteamGames.changed()
                                    })
                                    DropdownMenuItem(text = { Text(uiStr(R.string.steam_ui_uninstall), color = BpColors.Red) }, enabled = installed && !removingBusy && !state.downloading && !state.gameActive, onClick = { gearMenu = false; removing = true })
                                }
                            }
                        }
                        Column {
                            Text(
                                uiStr(if (installed) R.string.steam_bp_uses_space else R.string.steam_bp_requires_space).uppercase(),
                                color = BpColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            )
                            val bytes = installedSize?.takeIf { installed } ?: downloadSize
                            Text(if (bytes > 0) readableSize(bytes) else "—", color = BpColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (modeProgress != null && modeBusy) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (modeProgress.total > 0) LinearProgressIndicator(progress = { (modeProgress.done.toFloat() / modeProgress.total.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = BpColors.Blue, trackColor = Color.White.copy(alpha = 0.08f))
                                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = BpColors.Blue, trackColor = Color.White.copy(alpha = 0.08f))
                                Text(
                                    uiStr(when (modeProgress.stage) {
                                        "download" -> R.string.steam_mode_downloading
                                        "verify" -> R.string.steam_mode_verifying
                                        "extract" -> R.string.steam_mode_extracting
                                        "client" -> R.string.steam_mode_client
                                        else -> R.string.steam_mode_preparing
                                    }),
                                    color = BpColors.Dim, fontSize = 12.sp,
                                )
                            }
                        } else if (modeProgress?.error?.isNotBlank() == true) {
                            Text(modeProgress.error, color = BpColors.Red, fontSize = 13.sp)
                        }
                        if (data.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = BpColors.Blue)
                        if (data.failed) {
                            Text(uiStr(R.string.steam_details_metadata_error), color = BpColors.Dim, fontSize = 12.sp)
                            BpButton(uiStr(R.string.steam_details_retry), enabled = state.signedIn && !state.gameActive) { metadataRetry++ }
                        }
                        SteamInstallOptionsPanel(id, pics, data.installedInfo, installed, selection, state, preparing || modeBusy,
                            onDlc = { showDlc = true }, onError = ::notice)
                        if (downloadItem?.active == true && state.id == id) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (state.total > 0) LinearProgressIndicator(progress = { (state.done.toFloat() / state.total.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = BpColors.Blue, trackColor = Color.White.copy(alpha = 0.08f))
                                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = BpColors.Blue, trackColor = Color.White.copy(alpha = 0.08f))
                                Text("${state.name} · ${state.done / 1048576} / ${state.total / 1048576} MB", color = BpColors.Dim, fontSize = 12.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BpButton(uiStr(R.string.steam_ui_pause), icon = Icons.Outlined.Pause) { SteamSession.cancel() }
                                    BpButton(uiStr(R.string.steam_download_cancel), icon = Icons.Outlined.Close, destructive = true) { cancelDownload = true }
                                }
                            }
                        } else if (downloadItem?.state == SteamDownloadState.QUEUED) {
                            Text(uiStr(R.string.steam_details_queued), color = BpColors.BlueText, fontSize = 12.sp)
                            BpButton(uiStr(R.string.steam_download_cancel_delete), destructive = true, enabled = !state.gameActive) { SteamSession.cancel(id, discard = true) }
                        } else if (downloadItem?.resumable == true) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BpButton(uiStr(R.string.steam_ui_resume), icon = Icons.Outlined.PlayArrow, enabled = state.signedIn && !state.downloading && !state.gameActive) { SteamSession.resume(id) }
                                BpButton(uiStr(R.string.steam_download_cancel_delete), destructive = true, enabled = !state.downloading && !state.gameActive) { SteamSession.discardPaused(id) }
                            }
                        }
                    }
                }
            }
            item(key = "notice") {
                val legal = store.optString("legal_notice").replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                if (legal.isNotEmpty()) {
                    Text(
                        legal,
                        Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 20.dp),
                        color = BpColors.Text.copy(alpha = 0.85f), fontSize = 13.sp, textAlign = TextAlign.Center,
                    )
                } else {
                    Spacer(Modifier.height(28.dp))
                }
            }
            item(key = "tabs") {
                BpTabStrip(
                    labels = listOf(
                        R.string.steam_bp_activity,
                        R.string.steam_bp_personal,
                        R.string.steam_bp_community,
                        R.string.steam_bp_about_game,
                    ).map { uiStr(it) },
                    selected = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            when (tab) {
                0 -> {
                    item(key = "activity-head") {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            BpSectionTitle(uiStr(R.string.steam_bp_activity), size = 16)
                            Text(uiStr(R.string.steam_details_local_posts), color = BpColors.Dim, fontSize = 12.sp)
                            PostField(postText, { postText = it }) {
                                if (postText.isNotBlank()) {
                                    posts = (posts + postText.trim()).takeLast(20)
                                    saveLines(postsPrefs, "posts-$id", posts)
                                    postText = ""
                                }
                            }
                        }
                    }
                    itemsIndexed(posts, key = { index, _ -> "post-$index" }) { _, post ->
                        BpGlassPanel(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Text(post, Modifier.padding(14.dp), color = BpColors.Text, fontSize = 14.sp)
                        }
                    }
                    if (news.isNotEmpty()) {
                        news.groupBy { newsDay(it.date) }.forEach { (day, list) ->
                            item(key = "news-day-$day") {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(day, color = BpColors.Dim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.width(10.dp))
                                    BpDivider(Modifier.weight(1f))
                                }
                            }
                            itemsIndexed(list, key = { index, item -> "news-${item.appId}-${item.gid}-$index" }) { _, entry ->
                                NewsArticleRow(entry, store, title) { if (entry.url.isNotBlank()) openUrl(entry.url) }
                            }
                        }
                    } else if (newsReady) {
                        item(key = "news-empty") {
                            Text(uiStr(R.string.steam_bp_no_news), Modifier.padding(20.dp), color = BpColors.Dim, fontSize = 14.sp)
                        }
                    } else {
                        item(key = "news-loading") {
                            Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = BpColors.Blue)
                            }
                        }
                    }
                    item(key = "activity-bottom") { Spacer(Modifier.height(30.dp)) }
                }
                1 -> {
                    item(key = "media") {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            BpSectionTitle(uiStr(R.string.steam_bp_media), size = 16)
                            Box(
                                Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(20.dp))
                                    .background(BpColors.Card).border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp)),
                            ) {
                                Row(
                                    Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Text(uiStr(R.string.steam_bp_screenshot_hint_prefix), color = BpColors.Text, fontSize = 14.sp)
                                    Spacer(Modifier.width(8.dp))
                                    BpKeycap("F12")
                                    Spacer(Modifier.width(8.dp))
                                    Text(uiStr(R.string.steam_bp_screenshot_hint_suffix), color = BpColors.Text, fontSize = 14.sp)
                                }
                                BpButton(uiStr(R.string.steam_bp_media_library), Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                                    val dir = runCatching { SteamGames.directory(context, id) }.getOrNull()
                                    runCatching {
                                        context.startActivity(Intent(context, FileManagerActivity::class.java)
                                            .putExtra(FileManagerActivity.EXTRA_START_PATH, dir?.path ?: context.filesDir.path)
                                            .putExtra(FileManagerActivity.EXTRA_TITLE, uiStr(R.string.steam_bp_media)))
                                    }
                                }
                            }
                        }
                    }
                    item(key = "notes-head") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            BpSectionTitle(uiStr(R.string.steam_bp_notes), Modifier.weight(1f), size = 16)
                        }
                    }
                    item(key = "notes-action") {
                        Box(Modifier.padding(horizontal = 20.dp)) {
                            BpButton(uiStr(R.string.steam_bp_new_note), Modifier.fillMaxWidth(), icon = Icons.Outlined.Edit) { noteDraft = ""; noteOpen = true }
                        }
                    }
                    itemsIndexed(notes, key = { index, _ -> "note-$index" }) { index, note ->
                        BpGlassPanel(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                                Text(note, Modifier.weight(1f), color = BpColors.Text, fontSize = 14.sp)
                                Icon(
                                    Icons.Outlined.Close, "Delete",
                                    Modifier.size(18.dp).clickable {
                                        notes = notes.filterIndexed { itemIndex, _ -> itemIndex != index }
                                        saveLines(notesPrefs, "notes-$id", notes)
                                    },
                                    tint = BpColors.Dim,
                                )
                            }
                        }
                    }
                    item(key = "notes-empty") {
                        if (notes.isEmpty()) Text(uiStr(R.string.steam_bp_no_notes), Modifier.padding(horizontal = 20.dp, vertical = 10.dp), color = BpColors.Dim, fontSize = 14.sp)
                    }
                    item(key = "personal-bottom") { Spacer(Modifier.height(30.dp)) }
                }
                2 -> {
                    item(key = "community-head") {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            BpSectionTitle(uiStr(R.string.steam_bp_community_content), size = 16)
                            BpButton(uiStr(R.string.steam_details_workshop), icon = Icons.Outlined.Extension) { showWorkshop = true }
                            if (community.isEmpty()) Text(uiStr(R.string.steam_bp_community_empty), color = BpColors.Dim, fontSize = 14.sp)
                        }
                    }
                    itemsIndexed(community.chunked(2), key = { index, _ -> "community-$index" }) { _, row ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { item ->
                                CommunityCard(item, Modifier.weight(1f)) { if (item.url.isNotBlank()) openUrl(item.url) else openUrl("https://steamcommunity.com/app/$id") }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    item(key = "community-bottom") { Spacer(Modifier.height(30.dp)) }
                }
                else -> {
                    item(key = "about") {
                        AboutContent(
                            id = id,
                            installed = installed,
                            state = state,
                            pics = pics,
                            store = store,
                            cover = cover,
                            title = title,
                            onMode = onMode,
                            mode = mode,
                            onStorePage = { openUrl("https://store.steampowered.com/app/$id") },
                            onCommunity = { openUrl("https://steamcommunity.com/app/$id") },
                            onDiscussions = { openUrl("https://steamcommunity.com/app/$id/discussions/") },
                            onGuides = { openUrl("https://steamcommunity.com/app/$id/guides/") },
                            onSupport = { openUrl("https://help.steampowered.com/") },
                            onConfigure = onConfigure,
                            onSaves = onSaves,
                            onHome = onHome,
                            onRemove = { removing = true },
                            achievements = ach,
                            achievementsLoading = SteamUserData.busy("achievements-$id"),
                            onAchievements = { showAchievements = true },
                        )
                    }
                    item(key = "about-bottom") { Spacer(Modifier.height(30.dp)) }
                }
            }
        }
        // Верхняя панель поверх hero.
        Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent)))) {
            BpTopBar(
                clock = clock,
                avatarHash = avatarHash,
                onSearch = { openUrl("https://store.steampowered.com/search/?term=${URLEncoder.encode(title, "UTF-8")}") },
                onLanguage = { feedLang = if (feedLang == "russian") "english" else "russian"; prefs.edit().putString("feed-lang", feedLang).apply() },
                onAvatar = onAccount,
                onBack = onClose,
            )
        }
        if (listState.firstVisibleItemIndex > 2) {
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                    .clip(RoundedCornerShape(50)).background(BpColors.Accent.copy(alpha = 0.16f))
                    .border(1.dp, BpColors.Accent.copy(alpha = 0.40f), RoundedCornerShape(50))
                    .clickable { scope.launch { listState.animateScrollToItem(0) } }
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text(uiStr(R.string.steam_bp_scroll_top).uppercase(), color = BpColors.AccentSoft, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (preparing) SteamPreparationOverlay(id, title, hero)

    if (showPlaySetup) SteamPlaySetupDialog(id, play = playSetupLaunch, hazeState = hazeState, done = { value ->
        showPlaySetup = false
        if (playSetupLaunch && !SteamSession.hasActiveDownload() && !SteamSession.gameActive) {
            SteamActivityLog.recordSelf(context, id, title)
            context.startActivity(Intent(context, XServerDisplayActivity::class.java)
                .putExtra("container_id", value.container.id)
                .putExtra("shortcut_path", value.file.path)
                .putExtra("shortcut_name", title.ifBlank { SteamGames.displayName(value) })
                .putExtra("return_to_steam_library", true)
                .putExtra("steam_library_app_id", id))
        } else SteamGames.changed()
    }, dismiss = { showPlaySetup = false })
    if (cancelDownload) {
        AlertDialog(
            onDismissRequest = { cancelDownload = false },
            title = { Text(uiStr(R.string.steam_download_cancel), color = BpColors.Text) },
            text = { Text(uiStr(R.string.steam_download_cancel_active_confirm, title), color = BpColors.Dim) },
            containerColor = Color(0xFF151821),
            shape = RoundedCornerShape(24.dp),
            confirmButton = {
                TextButton(onClick = { cancelDownload = false; SteamSession.cancel(discard = true) }) {
                    Text(uiStr(R.string.steam_download_cancel_delete), color = BpColors.Red)
                }
            },
            dismissButton = { TextButton(onClick = { cancelDownload = false }) { Text(uiStr(R.string.steam_ui_cancel), color = BpColors.Dim) } },
        )
    }
    if (showCloud && cloudContainer != null) SteamCloudSheet(id, cloudContainer!!, close = { showCloud = false })
    if (showWorkshop) SteamWorkshopSheet(appId = id, close = { showWorkshop = false })
    if (showAchievements) SteamAchievementsSheet(appId = id, close = { showAchievements = false })
    if (showMoveInstall) SteamMoveInstallSheet(appId = id, close = { showMoveInstall = false })
    if (showDlc) SteamDlcPanel(id, pics, store, selection, state,
        openStore = { dlcId -> openUrl("https://store.steampowered.com/app/$dlcId") }, close = { showDlc = false })
    if (removing) {
        AlertDialog(
            onDismissRequest = { if (!removingBusy) removing = false },
            title = { Text(uiStr(R.string.steam_ui_uninstall_title), color = BpColors.Text) },
            text = { Text(uiStr(R.string.steam_ui_uninstall_confirm, title), color = BpColors.Dim) },
            containerColor = BpColors.Card,
            confirmButton = {
                TextButton(enabled = !removingBusy && !state.downloading && !state.gameActive, onClick = {
                    removingBusy = true
                    SteamSession.work {
                        runCatching { SteamGames.uninstall(context, id) }
                            .onSuccess {
                                Handler(Looper.getMainLooper()).post {
                                    removingBusy = false; removing = false; SteamGames.changed(); onClose()
                                }
                            }
                            .onFailure { error ->
                                Handler(Looper.getMainLooper()).post {
                                    removingBusy = false; notice(error.message ?: uiStr(R.string.ui_unknown_error))
                                }
                            }
                    }
                }) { Text(uiStr(R.string.steam_ui_uninstall), color = BpColors.Red) }
            },
            dismissButton = { TextButton(enabled = !removingBusy, onClick = { if (!removingBusy) removing = false }) { Text(uiStr(R.string.steam_ui_cancel), color = BpColors.Dim) } },
        )
    }
    if (noteOpen) {
        AlertDialog(
            onDismissRequest = { noteOpen = false },
            title = { Text(uiStr(R.string.steam_bp_new_note), color = BpColors.Text) },
            text = {
                OutlinedTextField(noteDraft, { noteDraft = it.take(4000) }, modifier = Modifier.fillMaxWidth(), minLines = 4, textStyle = TextStyle(color = BpColors.Text, fontSize = 14.sp))
            },
            containerColor = BpColors.Card,
            confirmButton = {
                TextButton(enabled = noteDraft.isNotBlank(), onClick = {
                    notes = (notes + noteDraft.trim()).takeLast(50)
                    saveLines(notesPrefs, "notes-$id", notes)
                    noteOpen = false
                }) { Text(uiStr(R.string.steam_bp_save), color = BpColors.BlueText) }
            },
            dismissButton = { TextButton(onClick = { noteOpen = false }) { Text(uiStr(R.string.steam_ui_cancel), color = BpColors.Dim) } },
        )
    }
}

@Composable
private fun SteamPreparationOverlay(id: Int, title: String, hero: ImageBitmap?) {
    val cover = rememberSteamArtBitmap(id, "cover")
    Box(Modifier.fillMaxSize()) {
        SteamBackdrop(hero)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
        BpGlassPanel(
            Modifier.align(Alignment.Center).widthIn(max = 430.dp).padding(24.dp),
            shape = RoundedCornerShape(28.dp),
            tint = BpColors.Accent.copy(alpha = 0.05f),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("CronyX", color = BpColors.AccentSoft, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                if (cover != null) {
                    Image(cover, null, Modifier.width(112.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
                }
                Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp, color = BpColors.Accent)
                Text(uiStr(R.string.steam_launch_preparing), color = BpColors.Text, fontSize = 14.sp)
                Text(uiStr(R.string.steam_launch_hint), color = BpColors.Dim, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun PostField(value: String, onValueChange: (String) -> Unit, onSend: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = value,
            onValueChange = { onValueChange(it.take(500)) },
            textStyle = TextStyle(color = BpColors.Text, fontSize = 14.sp),
            cursorBrush = SolidColor(BpColors.Blue),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(glassFillBrush())
                        .background(Color.White.copy(alpha = 0.04f))
                        .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    if (value.isEmpty()) Text(uiStr(R.string.steam_details_write_local_post), color = BpColors.Dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
        if (value.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(14.dp))
                    .background(BpColors.Accent.copy(alpha = 0.18f))
                    .border(1.dp, BpColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .clickable(onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Save, uiStr(R.string.steam_details_save_local), Modifier.size(18.dp), tint = BpColors.BlueText)
            }
        }
    }
}

@Composable
private fun NewsArticleRow(entry: SteamNewsEntry, store: JSONObject, title: String, onClick: () -> Unit) {
    val banner = rememberSteamArtBitmap(entry.appId, "banner")
    BpGlassPanel(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Box(Modifier.width(220.dp).aspectRatio(16f / 9f).background(BpColors.Card)) {
                if (banner != null) Image(banner, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Column(Modifier.weight(1f).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title.ifBlank { entry.feed }.uppercase(), color = BpColors.Dim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text(entry.title, color = BpColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val summary = entry.summary.ifBlank { store.optString("short_description").replace(Regex("<[^>]+>"), "").trim() }
                if (summary.isNotBlank()) Text(summary, color = BpColors.Dim, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun CommunityCard(item: CommunityItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    BpGlassPanel(modifier.clickable(onClick = onClick), shape = RoundedCornerShape(20.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(BpColors.CardLight)) {
            if (item.thumb.isNotBlank()) SteamArt(item.thumb, Modifier.fillMaxSize())
            Box(Modifier.fillMaxWidth().height(54.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))))
            Text(
                item.name,
                Modifier.align(Alignment.BottomStart).padding(10.dp),
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (item.video) {
                Box(Modifier.align(Alignment.Center).size(46.dp).clip(RoundedCornerShape(23.dp)).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.size(28.dp), tint = Color.White)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.Person, null, Modifier.size(16.dp), tint = BpColors.Dim)
            Text(uiStr(R.string.steam_bp_community_author), color = BpColors.Dim, fontSize = 10.sp)
        }
    }
}

@Composable
private fun AboutContent(
    id: Int,
    installed: Boolean,
    state: SteamUiSnapshot,
    pics: JSONObject,
    store: JSONObject,
    cover: ImageBitmap?,
    title: String,
    onMode: (String) -> Unit,
    mode: String,
    onStorePage: () -> Unit,
    onCommunity: () -> Unit,
    onDiscussions: () -> Unit,
    onGuides: () -> Unit,
    onSupport: () -> Unit,
    onConfigure: () -> Unit,
    onSaves: () -> Unit,
    onHome: () -> Unit,
    onRemove: () -> Unit,
    achievements: List<SteamUserData.Achievement>?,
    achievementsLoading: Boolean,
    onAchievements: () -> Unit,
) {
    val narrow = LocalConfiguration.current.screenWidthDp < 700
    val description = store.optString("short_description").replace(Regex("<[^>]+>"), "").trim()
    val categories = store.optJSONArray("categories") ?: JSONArray()
    val features = (0 until categories.length()).mapNotNull { categories.optJSONObject(it)?.optString("description") }.take(5)
    val developers = store.optJSONArray("developers")?.let { array -> (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }.joinToString(", ") }.orEmpty()
    val publishers = store.optJSONArray("publishers")?.let { array -> (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }.joinToString(", ") }.orEmpty()
    val release = store.optJSONObject("release_date")?.optString("date").orEmpty().ifBlank { pics.optJSONObject("common")?.optString("steam_release_date").orEmpty() }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (narrow) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CoverBox(cover, Modifier.width(150.dp))
                Text(description, color = BpColors.Text, fontSize = 13.sp, lineHeight = 19.sp)
                AboutInfo(developers, publishers, release)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.Top) {
                CoverBox(cover, Modifier.width(115.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(description, color = BpColors.Text, fontSize = 13.sp, lineHeight = 19.sp)
                    AboutInfo(developers, publishers, release)
                }
                Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    features.forEach { feature ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.CheckCircle, null, Modifier.size(15.dp), tint = BpColors.Dim)
                            Text(feature, color = BpColors.Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        // Кнопки как на 10.png
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BpButton(uiStr(R.string.steam_bp_store_page)) { onStorePage() }
            BpButton(uiStr(R.string.steam_bp_community_hub)) { onCommunity() }
            BpButton(uiStr(R.string.steam_bp_discussions)) { onDiscussions() }
            BpButton(uiStr(R.string.steam_bp_guides)) { onGuides() }
            BpButton(uiStr(R.string.steam_bp_support)) { onSupport() }
        }
        // Режим запуска; параметры установки доступны рядом с основной кнопкой.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BpChip(uiStr(R.string.steam_ui_client), selected = mode == "RealSteam") { onMode("RealSteam") }
            BpChip(uiStr(R.string.steam_ui_offline), selected = mode == "Goldberg") { onMode("Goldberg") }
        }
        BpDivider()
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BpButton(uiStr(R.string.ui_configure), onClick = onConfigure, enabled = installed && !state.downloading && !state.gameActive)
            BpButton(uiStr(R.string.ui_saves), icon = Icons.Outlined.CloudDownload, onClick = onSaves)
            BpButton(uiStr(R.string.ui_add_to_home), icon = Icons.Outlined.Home, onClick = onHome)
            BpButton(uiStr(R.string.steam_ui_uninstall), icon = Icons.Outlined.DeleteOutline, destructive = true, enabled = installed && !state.downloading && !state.gameActive, onClick = onRemove)
        }
        BpDivider()
        // Достижения
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                uiStr(R.string.steam_ui_ach_count, achievements?.count { it.unlocked } ?: 0, achievements?.size ?: 0),
                Modifier.weight(1f), color = BpColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            )
            if (achievementsLoading) CircularProgressIndicator(Modifier.size(18.dp), color = BpColors.Blue, strokeWidth = 2.dp)
        }
        BpButton(uiStr(R.string.steam_details_all_achievements), onClick = onAchievements)
    }
}

@Composable
private fun AboutInfo(developers: String, publishers: String, release: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (developers.isNotBlank()) Text("${uiStr(R.string.steam_ui_developer)}: $developers", color = BpColors.Dim, fontSize = 12.sp)
        if (publishers.isNotBlank()) Text("${uiStr(R.string.steam_ui_publisher)}: $publishers", color = BpColors.Dim, fontSize = 12.sp)
        if (release.isNotBlank()) Text("${uiStr(R.string.steam_bp_release_date)}: $release", color = BpColors.Dim, fontSize = 12.sp)
    }
}

@Composable
private fun CoverBox(cover: ImageBitmap?, modifier: Modifier) {
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)).background(BpColors.Card)) {
        if (cover != null) Image(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

private fun communityItems(store: JSONObject): List<CommunityItem> {
    val result = mutableListOf<CommunityItem>()
    val movies = store.optJSONArray("movies") ?: JSONArray()
    for (index in 0 until movies.length()) {
        val movie = movies.optJSONObject(index) ?: continue
        val mp4 = movie.optJSONObject("mp4")?.optString("max").orEmpty()
        val webm = movie.optJSONObject("webm")?.optString("max").orEmpty()
        result += CommunityItem(movie.optString("name").ifBlank { "Video" }, movie.optString("thumbnail"), mp4.ifBlank { webm }, true)
    }
    val shots = store.optJSONArray("screenshots") ?: JSONArray()
    for (index in 0 until shots.length()) {
        val shot = shots.optJSONObject(index) ?: continue
        result += CommunityItem("Screenshot ${index + 1}", shot.optString("path_thumbnail"), shot.optString("path_full"), false)
    }
    return result.take(12)
}

private fun newsDay(seconds: Long): String {
    val date = Calendar.getInstance().apply { timeInMillis = seconds * 1000 }
    val now = Calendar.getInstance()
    val same = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(date.time) == SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now.time)
    if (same) return uiStr(R.string.steam_bp_today)
    val days = ((now.timeInMillis - date.timeInMillis) / 86_400_000L).toInt()
    if (days in 0..7) return uiStr(R.string.steam_bp_this_week).uppercase(Locale.getDefault())
    return SimpleDateFormat("d MMMM", Locale.getDefault()).format(date.time).uppercase(Locale.getDefault())
}

private fun loadLines(prefs: android.content.SharedPreferences, key: String): List<String> = runCatching {
    val array = JSONArray(prefs.getString(key, "[]") ?: "[]")
    (0 until array.length()).mapNotNull { array.optString(it).takeIf { value -> value.isNotBlank() } }
}.getOrDefault(emptyList())

private fun saveLines(prefs: android.content.SharedPreferences, key: String, values: List<String>) {
    prefs.edit().putString(key, JSONArray(values).toString()).apply()
}
