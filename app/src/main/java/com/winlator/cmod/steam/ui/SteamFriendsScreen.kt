package com.winlator.cmod.steam.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.steam.ImmersiveSteamActivity
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.steam.SteamFriendAvatar
import com.winlator.cmod.ui.components.GlassBackdropHost
import com.winlator.cmod.ui.components.glassFieldColors
import com.winlator.cmod.ui.theme.WinZTheme
import com.winlator.cmod.ui.uiStr

class SteamFriendsActivity : ImmersiveSteamActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContent { WinZTheme(forceDark = true) { SteamFriendsScreen(onBack = { finish() }) } }
    }
}

/** Друзья + чат (SteamSocial StateFlows) в стиле Big Picture (photooo/4.png). */
@Composable
fun SteamFriendsScreen(modifier: Modifier = Modifier, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val friends by SteamSocial.friends.collectAsState()
    val messages by SteamSocial.messages.collectAsState()
    val status by SteamSocial.status.collectAsState()
    var selected by remember { mutableLongStateOf(0L) }
    var draft by remember(selected) { mutableStateOf("") }
    LaunchedEffect(Unit) { SteamSocial.appEvent(context) }
    LaunchedEffect(selected) { if (selected != 0L) SteamSocial.history(context, selected) }
    GlassBackdropHost(modifier = modifier.fillMaxSize(), backdrop = { BpBackdrop() }) {
        Column(Modifier.fillMaxSize().imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selected != 0L || onBack != null) {
                BpIconButton(Icons.AutoMirrored.Outlined.ArrowBack, uiStr(R.string.ui_back), onClick = { if (selected != 0L) selected = 0L else onBack?.invoke() })
            }
            Text(
                friends.firstOrNull { it.id == selected }?.name ?: uiStr(R.string.steam_friends),
                Modifier.weight(1f).padding(end = 12.dp),
                style = MaterialTheme.typography.titleMedium, color = BpColors.Text,
            )
        }
        if (!SteamSocial.enabled(context)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(uiStr(R.string.steam_social_disabled), color = BpColors.Dim)
            }
        } else {
            if (status.isNotBlank()) Text(status, Modifier.padding(horizontal = 16.dp), fontSize = 12.sp, color = BpColors.Dim)
            if (selected == 0L) {
                SteamProfileCard()
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (friends.isEmpty()) item { Text(uiStr(R.string.steam_friends_empty), Modifier.padding(12.dp), color = BpColors.Dim) }
                    items(friends, key = { it.id }) { friend ->
                        BpGlassPanel(
                            Modifier.fillMaxWidth().clickable { selected = friend.id },
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                SteamFriendAvatar(friend)
                                Column(Modifier.weight(1f)) {
                                    Text(friend.name, color = BpColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        if (friend.app > 0) uiStr(R.string.steam_friend_ingame)
                                        else if (friend.state > 0) uiStr(R.string.steam_ui_connected)
                                        else uiStr(R.string.steam_ui_offline),
                                        color = if (friend.state > 0 || friend.app > 0) BpColors.BlueText else BpColors.Dim,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val chat = messages[selected].orEmpty()
                LazyColumn(Modifier.weight(1f), reverseLayout = true, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(chat.asReversed(), key = { it.key }) { message ->
                        BpGlassPanel(
                            shape = RoundedCornerShape(18.dp),
                            tint = if (message.self) BpColors.Accent.copy(alpha = 0.16f) else Color.Transparent,
                        ) {
                            Text(
                                (if (message.self) uiStr(R.string.steam_chat_you) + ": " else "") + message.text,
                                Modifier.padding(12.dp), color = BpColors.Text, fontSize = 14.sp,
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).navigationBarsPadding(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        draft, { draft = it.take(2048) },
                        Modifier.weight(1f),
                        label = { Text(uiStr(R.string.steam_chat_message), color = BpColors.Dim) },
                        maxLines = 3,
                        shape = RoundedCornerShape(14.dp),
                        colors = glassFieldColors(),
                    )
                    IconButton(enabled = draft.isNotBlank(), onClick = { if (SteamSocial.send(context, selected, draft)) draft = "" }) {
                        Icon(Icons.AutoMirrored.Outlined.Send, uiStr(R.string.steam_chat_send), tint = BpColors.BlueText)
                    }
                }
            }
        }
    }
    }
}

/** Карточка профиля (4.png): аватар, имя, «В сети» синим, счётчик игр, белая кнопка профиля. */
@Composable
private fun SteamProfileCard() {
    val context = LocalContext.current
    val user = com.winlator.cmod.steam.rememberSteamUserSnapshot(context)
    val hash = user.profile.optString("avatarHash")
    val steamId = remember { com.winlator.cmod.steam.SteamCredentials.load(context)?.optLong("id") ?: 0L }
    BpGlassPanel(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(22.dp), tint = BpColors.Accent.copy(alpha = 0.05f)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(16.dp))
                    .background(BpColors.CardLight).border(1.dp, BpColors.Blue.copy(alpha = 0.6f), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (hash.matches(Regex("[a-fA-F0-9]{40}")) && hash.any { it != '0' }) {
                    SteamArt("https://avatars.akamai.steamstatic.com/${hash}_medium.jpg", Modifier.fillMaxSize())
                } else {
                    Icon(Icons.Outlined.Person, null, Modifier.size(28.dp), tint = BpColors.Dim)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    user.profile.optString("playerName").ifBlank { uiStr(R.string.steam_ui_profile) },
                    color = BpColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                )
                Text(uiStr(R.string.steam_ui_connected), color = BpColors.BlueText, fontSize = 13.sp)
                Text(
                    "${user.owned.size} " + uiStr(R.string.steam_ui_games).lowercase(),
                    color = BpColors.Dim, fontSize = 12.sp,
                )
            }
            if (steamId > 0) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(BpColors.Accent.copy(alpha = 0.18f))
                        .border(1.dp, BpColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(50))
                        .clickable {
                            runCatching {
                                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://steamcommunity.com/profiles/$steamId")))
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(uiStr(R.string.steam_bp_open_profile), color = BpColors.PillSelectedText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
