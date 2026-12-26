package com.winlator.cmod.ui.screens

import android.text.Html
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.winlator.cmod.R
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.ShortcutCoverFetcher
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassIsDark
import com.winlator.cmod.ui.components.glassTitleColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun storefrontBackground() = if (glassIsDark()) Color(0xFF050609) else Color.White

@Composable
internal fun storefrontBlue() = if (glassIsDark()) Color(0xFF62B3FF) else Color(0xFF0769CE)

@Composable
private fun panelColor() = if (glassIsDark()) Color(0xFF101927) else Color(0xFFEEF6FF)

@Composable
internal fun StorefrontHeader(shortcut: Shortcut, info: SteamGameInfo?, onBack: () -> Unit, onRefresh: () -> Unit) {
    val context = LocalContext.current
    val background = storefrontBackground()
    val base = info?.let { "https://shared.fastly.steamstatic.com/store_item_assets/steam/apps/${it.appId}" }
    val hero = base?.let { rememberCachedSteamImage("$it/library_hero.jpg", info?.headerImage) }
    var localCover by remember(shortcut) { mutableStateOf<java.io.File?>(null) }
    var fallback by remember(shortcut) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var checkedLocal by remember(shortcut) { mutableStateOf(false) }
    LaunchedEffect(shortcut) {
        localCover = withContext(Dispatchers.IO) { ShortcutCoverFetcher.loadCoverArt(context, shortcut, false) }
        checkedLocal = true
        if (localCover == null) fallback = withContext(Dispatchers.IO) {
            shortcut.getDisplayIcon() ?: shortcut.extractAndSaveIcon()
        }
    }
    val poster = localCover ?: if (checkedLocal && base != null) rememberCachedSteamImage("$base/library_600x900.jpg") else null
    var favorite by remember(shortcut) { mutableStateOf(shortcut.getExtra("favorite") == "1") }
    val name = info?.name?.ifBlank { shortcut.name } ?: shortcut.name
    val subtitle = listOfNotNull(info?.developers?.firstOrNull(), info?.publishers?.firstOrNull(),
        info?.releaseDate?.let { Regex("[0-9]{4}").find(it)?.value }).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val coverWidth = (maxWidth * .30f).coerceIn(84.dp, 140.dp)
        val heroHeight = (maxWidth * .42f).coerceIn(144.dp, 206.dp)
        Box(Modifier.fillMaxWidth().height(heroHeight).background(panelColor())) {
            AsyncImage(hero ?: localCover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x44071832), Color.Transparent, background))))
        }
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = heroHeight - 72.dp),
            horizontalArrangement = Arrangement.spacedBy(15.dp), verticalAlignment = Alignment.Bottom) {
            val shape = RoundedCornerShape(15.dp)
            Box(Modifier.width(coverWidth).aspectRatio(2f / 3f).shadow(8.dp, shape).clip(shape)
                .background(panelColor()).border(3.dp, background, shape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.VideogameAsset, null, Modifier.size(44.dp), tint = storefrontBlue())
                if (poster != null || fallback != null) {
                    AsyncImage(poster ?: fallback, name, Modifier.fillMaxSize().background(panelColor()),
                        contentScale = if (poster == null) ContentScale.Inside else ContentScale.Crop)
                }
            }
            Column(Modifier.weight(1f).padding(top = 68.dp, bottom = 5.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, color = glassTitleColor(), fontSize = 24.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
                if (subtitle.isNotBlank()) Text(subtitle, color = glassDescColor(), style = MaterialTheme.typography.bodySmall)
                val genres = info?.genres.orEmpty().take(2)
                if (genres.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    genres.forEach { genre ->
                        Text(genre, Modifier.weight(1f, fill = false).background(panelColor(), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 4.dp), color = storefrontBlue(),
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            val button = Modifier.size(46.dp).background(Color(0x85091B36), CircleShape)
            IconButton(onClick = onBack, modifier = button) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White)
            }
            IconToggleButton(checked = favorite, onCheckedChange = { checked ->
                favorite = checked
                shortcut.putExtra("favorite", if (checked) "1" else null)
                shortcut.saveData()
                onRefresh()
            }, modifier = button) {
                Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    stringResource(R.string.ui_favorite), tint = if (favorite) Color(0xFFFF6381) else Color.White)
            }
        }
    }
}

@Composable
internal fun StorefrontStats(info: SteamGameInfo, ru: Boolean) {
    val divider = glassTitleColor().copy(alpha = .12f)
    Column {
        HorizontalDivider(color = divider)
        Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.SportsEsports, null, Modifier.size(29.dp), tint = storefrontBlue())
            Column(Modifier.weight(1.2f)) {
                Text(if (ru) "Геймпад" else "Controller", color = glassDescColor(), fontSize = 12.sp)
                val status = when (info.controllerSupport) {
                    "full" -> if (ru) "Полная поддержка" else "Full support"
                    "partial" -> if (ru) "Частичная поддержка" else "Partial support"
                    else -> if (ru) "Нет данных" else "No data"
                }
                Text(status, color = glassTitleColor(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (info.metacriticScore > 0) {
                VerticalDivider(Modifier.height(34.dp), color = divider)
                val scoreColor = when {
                    info.metacriticScore >= 75 -> Color(0xFF81DB59)
                    info.metacriticScore >= 50 -> Color(0xFFFFCC33)
                    else -> Color(0xFFFF7676)
                }
                Box(Modifier.size(35.dp).background(scoreColor, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
                    Text(info.metacriticScore.toString(), color = Color(0xFF142118), fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(.85f)) {
                    Text("Metacritic", color = glassDescColor(), fontSize = 12.sp)
                    Text(if (ru) "из 100" else "out of 100", color = glassTitleColor(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        HorizontalDivider(color = divider)
    }
}

@Composable
internal fun StorefrontTabs(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf(R.string.storefront_overview, R.string.storefront_media, R.string.storefront_requirements)
    Row(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { i, label ->
            val active = i == selected
            Tab(selected = active, onClick = { onSelect(i) }, modifier = Modifier.weight(if (i == 2) 1.35f else 1f)) {
                Text(stringResource(label), Modifier.padding(vertical = 11.dp), fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, color = if (active) storefrontBlue() else glassDescColor())
                Box(Modifier.fillMaxWidth().height(2.dp).background(if (active) storefrontBlue() else glassTitleColor().copy(alpha = .1f)))
            }
        }
    }
}

@Composable
private fun plainSteamText(html: String) = remember(html) {
    Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString().trim()
}

@Composable
internal fun StorefrontOverview(info: SteamGameInfo, ru: Boolean) {
    val description = plainSteamText(info.description)
    if (description.isNotBlank()) Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(if (ru) "Об игре" else "About the game", color = glassTitleColor(), fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text(description, color = glassDescColor(), style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
    }
    val facts = listOf(
        (if (ru) "Дата релиза" else "Release date") to info.releaseDate,
        (if (ru) "Разработчик" else "Developer") to info.developers.joinToString(),
        (if (ru) "Издатель" else "Publisher") to info.publishers.joinToString(),
        (if (ru) "Жанры" else "Genres") to info.genres.joinToString()
    ).filter { it.second.isNotBlank() }
    facts.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pair.forEach { (label, value) ->
                Column(Modifier.weight(1f)) {
                    Text(label, color = glassDescColor(), style = MaterialTheme.typography.bodySmall)
                    Text(value, color = glassTitleColor(), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
internal fun StorefrontRequirements(info: SteamGameInfo, ru: Boolean) {
    val sections = listOf(
        (if (ru) "Минимальные требования" else "Minimum requirements") to plainSteamText(info.minRequirements),
        (if (ru) "Рекомендуемые требования" else "Recommended requirements") to plainSteamText(info.recRequirements)
    ).filter { it.second.isNotBlank() }
    if (sections.isEmpty()) Text(stringResource(R.string.storefront_no_requirements), color = glassDescColor())
    sections.forEach { (label, value) ->
        Column(Modifier.fillMaxWidth().background(panelColor(), RoundedCornerShape(15.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, color = storefrontBlue(), fontWeight = FontWeight.Bold)
            Text(value, color = glassTitleColor(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
