package com.winlator.cmod.steam.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamFeedActivity
import com.winlator.cmod.steam.SteamActivityLog
import com.winlator.cmod.steam.SteamCalendarEntry
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamFeatured
import com.winlator.cmod.steam.SteamLibrary
import com.winlator.cmod.steam.SteamNews
import com.winlator.cmod.steam.SteamNewsEntry
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamSettings
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.steam.SteamUserData
import com.winlator.cmod.steam.rememberSteamLibrary
import com.winlator.cmod.steam.rememberSteamUserSnapshot
import com.winlator.cmod.steam.sortSteamLibrary
import com.winlator.cmod.steam.steamSortLabel
import com.winlator.cmod.steam.steamStatusText
import com.winlator.cmod.ui.components.GlassBackdropHost
import com.winlator.cmod.ui.components.GlassSceneContent
import com.winlator.cmod.ui.library.LibraryItem
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Главный экран Big Picture (photooo/1-3): верхняя панель, 4 вкладки,
 * «Текущая игра», лента новостей, активность друзей, календарь и библиотека.
 */
@Composable
fun SteamMainScreen(
    state: SteamUiSnapshot,
    initialTab: Int,
    onBack: () -> Unit,
    openDetail: (Int) -> Unit,
    openAccount: () -> Unit = {},
    signOut: () -> Unit,
    openOverlay: Int = 0,
    onOverlayConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("steam-settings", 0) }

    var tab by rememberSaveable { mutableIntStateOf(when (initialTab) { 2 -> 1; 4 -> 2; else -> 0 }) }
    var overlay by rememberSaveable { mutableIntStateOf(if (initialTab == 1) 1 else if (initialTab == 3) 2 else 0) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("all") }
    var sort by rememberSaveable { mutableStateOf("Recent") }
    var sortMenu by remember { mutableStateOf(false) }
    var language by rememberSaveable { mutableStateOf(prefs.getString("feed-lang", "russian") ?: "russian") }

    LaunchedEffect(openOverlay) {
        if (openOverlay > 0) {
            if (openOverlay == 3) { tab = 2; overlay = 0 } else overlay = openOverlay
            onOverlayConsumed()
        }
    }

    val apps = rememberSteamLibrary(context, state.library)
    val demos = rememberSteamLibrary(context, state.library, filterType = "demo")
    val user = rememberSteamUserSnapshot(context)
    val avatarHash = user.profile.optString("avatarHash")
    val clock = rememberClockText()
    val backdropId = remember(apps) { apps.firstOrNull()?.let { SteamLibrary.appId(it.shortcutPath) } ?: 0 }
    val backdrop = rememberSteamArtBitmap(backdropId, "hero")

    BackHandler(enabled = overlay != 0 || tab != 0) {
        if (overlay != 0) overlay = 0 else tab = 0
    }

    GlassBackdropHost(captureContent = false, backdrop = { SteamBackdrop(backdrop) }) {
        GlassSceneContent(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            val hasHeader = searchOpen || state.restoring || (!state.signedIn && state.savedAccount) ||
                (state.signedIn && state.libraryLoading) || state.libraryError.isNotEmpty()
            if (hasHeader) Column(Modifier.padding(top = 56.dp)) {
                if (searchOpen) {
                    BpSearchField(
                        value = query,
                        onValueChange = {
                            query = it
                            if (it.isNotBlank()) { tab = 2; overlay = 0 }
                        },
                        placeholder = uiStr(R.string.steam_ui_search_games),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 6.dp),
                    )
                }
                // ── Статус/прогресс библиотеки ──
                if (state.restoring || (!state.signedIn && state.savedAccount)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(steamStatusText(state.status), Modifier.weight(1f), color = BpColors.Dim, fontSize = 12.sp)
                        if (state.restoring) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = BpColors.Blue)
                        else if (!state.gameActive) TextButton(onClick = { SteamSession.reconnect() }) { Text(uiStr(R.string.steam_ui_retry), color = BpColors.BlueText) }
                    }
                }
                if (state.signedIn && state.libraryLoading) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(uiStr(R.string.steam_ui_loading_library, state.libraryProgress), color = BpColors.Dim, fontSize = 11.sp)
                        LinearProgressIndicator(progress = { state.libraryProgress / 100f }, modifier = Modifier.fillMaxWidth(), color = BpColors.Blue, trackColor = BpColors.Card)
                    }
                } else if (state.libraryError.isNotEmpty()) {
                    Text(state.libraryError, Modifier.padding(horizontal = 20.dp, vertical = 2.dp), color = BpColors.Red, fontSize = 12.sp)
                }
            }

            when (overlay) {
                1 -> OverlayScreen(uiStr(R.string.steam_ui_downloads), { overlay = 0 }, Modifier.weight(1f)) {
                    SteamDownloadsScreen(state, { overlay = 0; openDetail(it) }, Modifier.weight(1f))
                }
                2 -> OverlayScreen(uiStr(R.string.settings), { overlay = 0 }, Modifier.weight(1f)) {
                    SteamSettingsScreen(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 100.dp),
                        openSection = { section ->
                            when (section) {
                                1 -> overlay = 1
                                else -> { overlay = 0; tab = 2 }
                            }
                        },
                        signOut = signOut,
                    )
                }
                else -> when (tab) {
                    0 -> WhatsNewTab(state, apps, user, language, openDetail, Modifier.weight(1f))
                    1 -> RecommendationsTab(language, apps, user, openDetail, Modifier.weight(1f))
                    2 -> LibraryTab(
                        apps = apps,
                        demos = demos,
                        owned = user.owned,
                        query = query,
                        filter = filter,
                        sort = sort,
                        sortMenu = sortMenu,
                        onSortMenu = { sortMenu = it },
                        onSort = { sort = it },
                        onFilter = { filter = it },
                        openDetail = openDetail,
                        modifier = Modifier.weight(1f),
                    )
                    else -> LibraryTab(
                        apps = apps,
                        demos = demos,
                        owned = user.owned,
                        query = query,
                        filter = filter,
                        sort = sort,
                        sortMenu = sortMenu,
                        onSortMenu = { sortMenu = it },
                        onSort = { sort = it },
                        onFilter = { filter = it },
                        openDetail = openDetail,
                        installedOnly = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        }
        Box(Modifier.fillMaxSize()) {
        BpTopControls(
            clock = clock,
            avatarHash = avatarHash,
            onSearch = { searchOpen = !searchOpen },
            onAvatar = openAccount,
            modifier = Modifier.align(Alignment.TopEnd),
        )
        BpBottomNav(
            items = listOf(
                uiStr(R.string.steam_bp_whats_new) to Icons.Outlined.Home,
                uiStr(R.string.steam_bp_recommendations) to Icons.Outlined.ThumbUp,
                uiStr(R.string.steam_ui_library) to Icons.Outlined.GridView,
                uiStr(R.string.steam_nav_installed) to Icons.Outlined.Download,
                uiStr(R.string.settings) to Icons.Outlined.Settings,
            ),
            selected = when (overlay) { 2 -> 4; 1 -> -1; else -> tab },
            onSelect = { index ->
                searchOpen = false
                if (index == 4) overlay = 2 else { tab = index; overlay = 0 }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        }
    }
}

@Composable
private fun OverlayScreen(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().padding(top = 56.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BpFlatIcon(Icons.AutoMirrored.Outlined.ArrowBack, uiStr(R.string.steam_ui_back), onClick = onBack)
            BpSectionTitle(title)
        }
        content()
    }
}

// ───────────────────────────── 01. Что нового ─────────────────────────────

@Composable
private fun WhatsNewTab(
    state: SteamUiSnapshot,
    apps: List<LibraryItem>,
    user: com.winlator.cmod.steam.SteamUserSnapshot,
    language: String,
    openDetail: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val recent = remember(apps, user.owned) {
        apps.sortedWith(compareByDescending<LibraryItem> {
            user.owned[SteamLibrary.appId(it.shortcutPath)]?.optLong("rtimeLastPlayed") ?: 0L
        }).take(24)
    }
    val ids = remember(recent) { recent.mapNotNull { SteamLibrary.appId(it.shortcutPath) }.distinct().take(8) }
    val names = remember(recent) { recent.mapNotNull { item -> SteamLibrary.appId(item.shortcutPath)?.let { it to item.name } }.toMap() }
    var reload by remember { mutableIntStateOf(0) }
    val cached = remember(ids, language) { SteamNews.cached(context, ids, language) }
    var ready by remember(ids, language, reload) { mutableStateOf(false) }
    val news by produceState(cached, ids, language, reload) {
        value = withContext(Dispatchers.IO) {
            SteamNews.fetch(context, ids, language, force = reload > 0).ifEmpty { SteamNews.cached(context, ids, language) }
        }
        ready = true
    }
    LaunchedEffect(ids) {
        withContext(Dispatchers.IO) { ids.take(12).forEach { SteamLibrary.requestArtwork(context, "steam://$it", "banner") } }
    }

    val columns = newsColumns(LocalConfiguration.current.screenWidthDp)
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 64.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (news.isNotEmpty()) {
            val rows = news.chunked(columns)
            itemsIndexed(rows, key = { index, _ -> "news-$index" }) { _, row ->
                NewsGridRow(row, columns, names, openDetail)
            }
        } else {
            item(key = "news") {
                if (ready) EmptyCard(uiStr(R.string.steam_bp_no_news)) { reload++ } else NewsSkeleton()
            }
        }
        if (state.libraryLoading) {
            item(key = "loading") {
                Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = BpColors.Blue)
                }
            }
        }
    }
}

/** Портретная обложка 2:3; бейдж «Новое у вас» как на 1.png. */
@Composable
private fun PortraitTile(
    id: Int,
    name: String,
    installed: Boolean,
    width: Dp,
    showTitle: Boolean,
    showBadge: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cover = rememberSteamArtBitmap(id, "cover")
    Column(if (width == Dp.Unspecified) modifier else modifier.width(width)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(18.dp))
                .background(BpColors.Card)
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
                .clickable(onClick = onClick),
        ) {
            if (cover != null) {
                Image(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(BpColors.CardLight, BpColors.Card))))
                Icon(Icons.Outlined.GridView, null, Modifier.size(34.dp).align(Alignment.Center), tint = BpColors.Dim.copy(alpha = 0.35f))
            }
            if (showBadge && !installed) {
                Text(
                    uiStr(R.string.steam_bp_new_badge).uppercase(),
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().background(BpColors.Badge).padding(vertical = 3.dp),
                    color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1,
                )
            }
        }
        if (showTitle) {
            Text(
                name,
                Modifier.padding(top = 6.dp),
                color = BpColors.Text, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Новости сеткой: 2 карточки в портрете, больше — в ландшафте. */
private fun newsColumns(screenWidthDp: Int): Int =
    ((screenWidthDp - 40 + 12) / 140).coerceAtLeast(1)

@Composable
private fun NewsGridRow(row: List<SteamNewsEntry>, columns: Int, names: Map<Int, String>, openDetail: (Int) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        row.forEach { item ->
            Column(Modifier.weight(1f)) {
                Text(feedDateLabel(item.date), color = BpColors.Dim, fontSize = 12.sp, maxLines = 1)
                Spacer(Modifier.height(6.dp))
                NewsCard(item, names[item.appId].orEmpty()) {
                    if (item.url.isNotBlank()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url))) }
                    else if (item.appId > 0) openDetail(item.appId)
                }
            }
        }
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun NewsCard(item: SteamNewsEntry, gameName: String, onClick: () -> Unit) {
    val banner = rememberSteamArtBitmap(item.appId, "banner")
    BpGlassPanel(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        tint = Color.White.copy(alpha = 0.015f),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(BpColors.Card)) {
            if (banner != null) Image(banner, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Text(item.title.take(1), Modifier.align(Alignment.Center), color = BpColors.Dim, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(item.title, color = BpColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(gameName.ifBlank { item.feed }, item.author).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { uiStr(R.string.steam_bp_news) },
                color = BpColors.Dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun NewsSkeleton() {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(3) {
            Column(Modifier.width(230.dp)) {
                Box(Modifier.width(70.dp).height(13.dp).background(BpColors.Card))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(BpColors.Card))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(0.8f).height(14.dp).background(BpColors.Card))
            }
        }
    }
}

// ───────────────────────────── 02. Друзья ─────────────────────────────

@Composable
private fun FriendsTab(
    apps: List<LibraryItem>,
    user: com.winlator.cmod.steam.SteamUserSnapshot,
    openDetail: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val friends by SteamSocial.friends.collectAsState()
    val names = remember(apps) { apps.mapNotNull { item -> SteamLibrary.appId(item.shortcutPath)?.let { it to item.name } }.toMap() }
    val revision = SteamActivityLog.revision.intValue
    val entries by produceState(emptyList<SteamFeedActivity>(), revision, friends, user.owned, user.profile) {
        value = withContext(Dispatchers.IO) {
            SteamActivityLog.seedSelf(context, user.owned.values, user.profile)
            SteamActivityLog.syncFriends(context, friends, names)
            SteamActivityLog.entries(context)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            if (SteamSocial.enabled(context) && !SteamSession.gameActive) SteamSocial.appEvent(context)
            delay(30_000)
        }
    }
    val grouped = remember(entries) { entries.groupBy { SteamActivityLog.dateKey(it.time) } }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 64.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "friends-title") {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BpSectionTitle(uiStr(R.string.steam_bp_activity), Modifier.weight(1f), size = 16)
                BpChip(uiStr(R.string.steam_bp_friends_list), icon = Icons.Outlined.Forum) {
                    runCatching { context.startActivity(Intent(context, SteamFriendsActivity::class.java)) }
                }
            }
        }
        if (entries.isEmpty()) {
            item(key = "friends-empty") {
                BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(uiStr(R.string.steam_bp_friends_empty), color = BpColors.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(uiStr(R.string.steam_bp_friends_empty_hint), color = BpColors.Dim, fontSize = 13.sp)
                        if (friends.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                friends.take(8).forEach { friend -> BpAvatar(friend.avatarHash, onClick = {}) }
                            }
                        }
                    }
                }
            }
        } else {
            grouped.forEach { (day, list) ->
                item(key = "day-$day") {
                    Text(activityDateLabel(day), color = BpColors.Dim, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    BpDivider(Modifier.padding(top = 6.dp))
                }
                items(list, key = { it.key }) { entry ->
                    ActivityCard(entry, user.owned.keys, openDetail)
                }
            }
        }
    }
}

@Composable
private fun ActivityCard(entry: SteamFeedActivity, owned: Set<Int>, openDetail: (Int) -> Unit) {
    val context = LocalContext.current
    val banner = rememberSteamArtBitmap(entry.appId, "banner")
    val action = uiStr(if (entry.first) R.string.steam_bp_first_launch else R.string.steam_bp_now_playing)
    BpGlassPanel(
        modifier = Modifier.fillMaxWidth().clickable {
            if (entry.appId in owned) openDetail(entry.appId)
            else runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://store.steampowered.com/app/${entry.appId}"))) }
        },
        shape = RoundedCornerShape(20.dp),
        tint = Color.White.copy(alpha = 0.012f),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BpAvatar(entry.avatarHash, onClick = {}, size = 26)
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = BpColors.Text, fontWeight = FontWeight.SemiBold)) { append(entry.actorName) }
                    withStyle(SpanStyle(color = BpColors.Dim)) { append(" $action ") }
                    withStyle(SpanStyle(color = BpColors.Text)) { append(entry.appName) }
                },
                fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.width(170.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(BpColors.CardLight)) {
                if (banner != null) Image(banner, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.appName, color = BpColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    uiStr(if (entry.first) R.string.steam_bp_activity_first else R.string.steam_bp_activity_play),
                    color = BpColors.Dim, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ChatBubbleOutline, null, Modifier.size(14.dp), tint = BpColors.Dim)
            Spacer(Modifier.width(4.dp))
            Text("0", color = BpColors.Dim, fontSize = 11.sp)
            Spacer(Modifier.width(14.dp))
            Icon(Icons.Outlined.ThumbUp, null, Modifier.size(14.dp), tint = BpColors.Dim)
            Spacer(Modifier.width(4.dp))
            Text("0", color = BpColors.Dim, fontSize = 11.sp)
        }
    }
}

// ───────────────────────────── 03. Рекомендации ─────────────────────────────

@Composable
private fun RecommendationsTab(
    language: String,
    apps: List<LibraryItem>,
    user: com.winlator.cmod.steam.SteamUserSnapshot,
    openDetail: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val owned = remember(apps) { apps.mapNotNull { SteamLibrary.appId(it.shortcutPath) }.toSet() }
    var reload by remember { mutableIntStateOf(0) }
    var ready by remember(language, reload) { mutableStateOf(false) }
    val entries by produceState(emptyList<SteamCalendarEntry>(), language, reload) {
        value = withContext(Dispatchers.IO) { SteamFeatured.fetch(context, language, force = reload > 0) }
        ready = true
    }
    val days = remember(entries) { calendarDays(entries) }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 64.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "rec-title") {
            Column {
                BpSectionTitle(uiStr(R.string.steam_bp_calendar_title), size = 18)
                Spacer(Modifier.height(2.dp))
                Text(uiStr(R.string.steam_bp_calendar_sub), color = BpColors.Dim, fontSize = 13.sp)
            }
        }
        item(key = "rec-calendar") {
            when {
                entries.isNotEmpty() -> LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(days, key = { it.first }) { (day, list) -> CalendarColumn(day, list, owned, openDetail) }
                }
                ready -> EmptyCard(uiStr(R.string.steam_bp_no_news)) { reload++ }
                else -> Row(Modifier.fillMaxWidth().padding(vertical = 30.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = BpColors.Blue)
                }
            }
        }
    }
}

@Composable
private fun CalendarColumn(day: Long, items: List<SteamCalendarEntry>, owned: Set<Int>, openDetail: (Int) -> Unit) {
    val context = LocalContext.current
    BpGlassPanel(Modifier.width(190.dp), shape = RoundedCornerShape(20.dp)) {
        Box(Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.05f)).padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
            Text(
                calendarDayLabel(day),
                color = BpColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                textDecoration = TextDecoration.Underline,
            )
        }
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.take(2).forEach { entry ->
                CalendarTile(entry) {
                    if (entry.appId in owned) openDetail(entry.appId)
                    else runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://store.steampowered.com/app/${entry.appId}"))) }
                }
            }
        }
    }
}

@Composable
private fun CalendarTile(entry: SteamCalendarEntry, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().aspectRatio(1.745f).clip(RoundedCornerShape(10.dp)).background(BpColors.Card).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(entry.name, Modifier.padding(6.dp), color = BpColors.Dim, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (entry.image.isNotBlank()) {
            coil.compose.AsyncImage(
                model = entry.image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun calendarDays(entries: List<SteamCalendarEntry>): List<Pair<Long, List<SteamCalendarEntry>>> {
    val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
    val byDay = entries.groupBy { entry ->
        Calendar.getInstance().apply { timeInMillis = entry.releaseAt; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    }
    // Показываем ближайшие даты вокруг сегодня (свежие релизы + пара дней назад).
    val from = today.timeInMillis - 2 * 86_400_000L
    val to = today.timeInMillis + 10 * 86_400_000L
    val days = byDay.keys.filter { it in from..to }.sorted().take(5)
        .ifEmpty { byDay.keys.sorted().take(5) }
    return days.map { day -> day to byDay[day].orEmpty() }
}

private fun calendarDayLabel(day: Long): String {
    val today = Calendar.getInstance()
    val same = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(day)) ==
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(today.time)
    if (same) return uiStr(R.string.steam_bp_today)
    val tomorrow = Calendar.getInstance().apply { timeInMillis = today.timeInMillis; add(Calendar.DAY_OF_YEAR, 1) }
    val next = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(day)) ==
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(tomorrow.time)
    if (next) return uiStr(R.string.steam_bp_tomorrow)
    return SimpleDateFormat("EEE dd.MM", Locale.getDefault()).format(Date(day)).uppercase(Locale.getDefault())
}

// ───────────────────────────── 04. Библиотека ─────────────────────────────

@Composable
private fun LibraryTab(
    apps: List<LibraryItem>,
    demos: List<LibraryItem>,
    owned: Map<Int, JSONObject>,
    query: String,
    filter: String,
    sort: String,
    sortMenu: Boolean,
    onSortMenu: (Boolean) -> Unit,
    onSort: (String) -> Unit,
    onFilter: (String) -> Unit,
    openDetail: (Int) -> Unit,
    installedOnly: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val filtered = remember(apps, demos, query, filter, installedOnly) {
        when {
            installedOnly -> apps.filter { it.containerName.endsWith("Installed") && it.name.contains(query, true) }
            filter == "demo" -> demos.filter { !it.containerName.endsWith("Installed") && it.name.contains(query, true) }
            else -> apps.filter { !it.containerName.endsWith("Installed") && it.name.contains(query, true) }
        }
    }
    val visible = remember(filtered, owned, sort) { sortSteamLibrary(filtered, owned, sort) }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(92.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 64.dp, bottom = 100.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "library-head", span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BpSectionTitle(if (installedOnly) uiStr(R.string.steam_bp_current_game) else uiStr(R.string.steam_ui_library), size = 21)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        BpChip(steamSortLabel(sort), icon = Icons.Outlined.SwapVert) { onSortMenu(true) }
                        DropdownMenu(sortMenu, { onSortMenu(false) }, containerColor = BpColors.Card) {
                            listOf("Recent", "Name", "Playtime").forEach { key ->
                                DropdownMenuItem(text = { Text(steamSortLabel(key), color = BpColors.Text) }, onClick = { onSort(key); onSortMenu(false) })
                            }
                        }
                    }
                    if (!installedOnly) BpChip(uiStr(R.string.steam_ui_demos), selected = filter == "demo") { onFilter(if (filter == "demo") "all" else "demo") }
                }
            }
        }
        if (visible.isEmpty()) {
            item(key = "library-empty", span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth().padding(vertical = 50.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (installedOnly) Icons.Outlined.Download else Icons.Outlined.GridView, null, Modifier.size(52.dp), tint = BpColors.Dim.copy(alpha = 0.45f))
                    Spacer(Modifier.height(10.dp))
                    Text(uiStr(if (installedOnly) R.string.steam_ui_no_installed else R.string.steam_ui_no_games), color = BpColors.Dim)
                }
            }
        } else {
            gridItemsIndexed(visible, key = { _, item -> item.id }) { _, item ->
                val id = SteamLibrary.appId(item.shortcutPath) ?: 0
                PortraitTile(
                    id = id,
                    name = item.name,
                    installed = item.containerName.endsWith("Installed"),
                    width = Dp.Unspecified,
                    showTitle = true,
                    showBadge = false,
                    onClick = { if (id > 0) openDetail(id) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ───────────────────────────── Утилиты ─────────────────────────────

@Composable
private fun EmptyCard(text: String, onRetry: () -> Unit) {
    BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), color = BpColors.Dim, fontSize = 14.sp)
            BpChip(uiStr(R.string.steam_ui_retry), icon = Icons.Outlined.Refresh, onClick = onRetry)
        }
    }
}

private fun feedDateLabel(seconds: Long): String {
    if (seconds <= 0) return ""
    val then = Calendar.getInstance().apply { timeInMillis = seconds * 1000 }
    val now = Calendar.getInstance()
    val sameDay = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(then.time) ==
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now.time)
    if (sameDay) return uiStr(R.string.steam_bp_today)
    val days = ((now.timeInMillis - then.timeInMillis) / 86_400_000L).toInt()
    if (days in 0..7) return uiStr(R.string.steam_bp_this_week)
    if (days in 8..14) return uiStr(R.string.steam_bp_week_ago)
    return SimpleDateFormat("LLLL", Locale.getDefault()).format(then.time).lowercase(Locale.getDefault())
}

private fun activityDateLabel(day: String): String = runCatching {
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).parse(day) ?: return@runCatching day
    SimpleDateFormat("d MMMM", Locale.getDefault()).format(date).uppercase(Locale.getDefault())
}.getOrDefault(day)
