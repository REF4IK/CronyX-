package com.winlator.cmod.steam.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.steam.SteamFriendAvatar
import com.winlator.cmod.steam.observeSteam
import com.winlator.cmod.ui.components.glassFieldColors
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.delay

/** Owns UI state only. The service/launcher keeps sole ownership of the Steam connection. */
@Composable
fun SteamFriendsScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    initialFriendId: Long = 0,
    showAddFriend: Boolean = false,
    compact: Boolean = false,
    requestSerial: Int = 0,
) {
    val context = LocalContext.current
    val session = observeSteam()
    val friends by SteamSocial.friends.collectAsState()
    val messages by SteamSocial.messages.collectAsState()
    val unread by SteamSocial.unread.collectAsState()
    val recent by SteamSocial.recentChats.collectAsState()
    val typing by SteamSocial.typing.collectAsState()
    val status by SteamSocial.status.collectAsState()
    val relay by SteamSocial.relayConnected.collectAsState()
    var selected by rememberSaveable { mutableLongStateOf(initialFriendId.coerceAtLeast(0)) }
    var bucket by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var addFriend by rememberSaveable { mutableStateOf(showAddFriend) }
    var menu by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<SteamSocial.Friend?>(null) }
    val current = friends.firstOrNull { it.id == selected } ?: SteamSocial.Friend(selected, selected.toString(), 0, 0)
    val canManage = SteamSocial.canManage(context)
    val canChat = SteamSocial.enabled(context) && if (session.gameActive) relay else session.signedIn
    val typingTime = typing[selected]
    val isTyping by produceState(false, selected, typingTime) {
        val remaining = ((typingTime ?: 0) + 6000 - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        value = typingTime != null && remaining > 0
        if (value) { delay(remaining); value = false }
    }

    LaunchedEffect(initialFriendId, requestSerial) {
        if (initialFriendId > 0 || requestSerial > 0) selected = initialFriendId
    }
    LaunchedEffect(showAddFriend, requestSerial) {
        if (showAddFriend || requestSerial > 0) addFriend = showAddFriend
    }
    LaunchedEffect(session.signedIn, session.gameActive) { SteamSocial.appEvent(context) }
    LaunchedEffect(selected, session.signedIn, session.gameActive) { if (selected > 0) SteamSocial.history(context, selected) }
    if (selected > 0 && SteamSocial.enabled(context)) SteamConversationPresence(selected)
    BackHandler(enabled = selected > 0 || onBack != null) { if (selected > 0) selected = 0 else onBack?.invoke() }

    Box(modifier.fillMaxSize()) {
        if (!compact) BpBackdrop()
        Column(Modifier.fillMaxSize().imePadding(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected > 0) IconButton(onClick = { selected = 0 }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, uiStr(R.string.ui_back), tint = BpColors.Text)
                } else if (onBack != null && !compact) IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, uiStr(R.string.ui_back), tint = BpColors.Text)
                }
                Column(Modifier.weight(1f).padding(start = if (selected == 0L && (onBack == null || compact)) 12.dp else 0.dp)) {
                    Text(if (selected > 0) current.name else uiStr(R.string.steam_friends), color = BpColors.Text,
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (selected > 0) Text(if (isTyping) uiStr(R.string.steam_social_typing) else steamFriendStatus(current),
                        color = BpColors.Dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (selected == 0L) {
                    IconButton(onClick = { SteamSocial.status.value = ""; SteamSocial.appEvent(context) }, enabled = canManage) {
                        Icon(Icons.Outlined.Refresh, uiStr(R.string.steam_social_refresh), tint = BpColors.Dim)
                    }
                    IconButton(onClick = { addFriend = true }, enabled = canManage) {
                        Icon(Icons.Outlined.Add, uiStr(R.string.steam_bp_add_friends), tint = BpColors.BlueText)
                    }
                } else {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, uiStr(R.string.steam_bp_open_profile), tint = BpColors.Text) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text(uiStr(R.string.steam_bp_open_profile)) }, onClick = {
                                menu = false
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://steamcommunity.com/profiles/$selected"))) }
                            })
                            if (current.relationship == 3) DropdownMenuItem(text = { Text(uiStr(R.string.steam_social_remove)) }, enabled = canManage, onClick = { menu = false; remove = current })
                        }
                    }
                }
                if (compact && onBack != null) IconButton(onClick = onBack) { Icon(Icons.Outlined.Close, uiStr(R.string.steam_social_close), tint = BpColors.Text) }
            }
            if (!SteamSocial.enabled(context)) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text(uiStr(R.string.steam_social_disabled), color = BpColors.Dim)
                }
            } else {
                if (status.isNotBlank()) Text(status, Modifier.fillMaxWidth().padding(horizontal = 12.dp), color = BpColors.Dim, fontSize = 11.sp, maxLines = if (compact) 2 else 3, overflow = TextOverflow.Ellipsis)
                if (session.gameActive && !relay) Text(uiStr(R.string.steam_social_relay_unavailable), Modifier.padding(horizontal = 12.dp), color = BpColors.Dim, fontSize = 11.sp, maxLines = 3)
                if (!session.gameActive && !session.signedIn) Text(uiStr(R.string.steam_social_connect_first), Modifier.padding(horizontal = 12.dp), color = BpColors.Dim, fontSize = 12.sp)
                if (selected == 0L) {
                    OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        placeholder = { Text(uiStr(R.string.steam_social_search)) }, singleLine = true, colors = glassFieldColors(), shape = RoundedCornerShape(14.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(R.string.steam_social_all, R.string.steam_social_recent, R.string.steam_social_requests).forEachIndexed { index, title ->
                            FilterChip(selected = bucket == index, onClick = { bucket = index }, label = {
                                val count = if (index == 2) friends.count { it.relationship in setOf(2, 4) } else 0
                                Text(uiStr(title) + if (count > 0) " ($count)" else "", fontSize = 12.sp)
                            })
                        }
                    }
                    val all = if (bucket == 1) recent.keys.map { id -> friends.firstOrNull { it.id == id } ?: SteamSocial.Friend(id, id.toString(), 0, 0, relationship = 0) } else friends
                    val visible = all.filter { friend ->
                        (when (bucket) { 0 -> friend.relationship == 3; 2 -> friend.relationship in setOf(2, 4); else -> true }) &&
                            (query.isBlank() || friend.name.contains(query, true) || friend.id.toString().contains(query))
                    }.sortedWith(if (bucket == 1) compareByDescending { recent[it.id] ?: 0 } else compareByDescending<SteamSocial.Friend> { unread[it.id] ?: 0 }.thenByDescending { it.app > 0 }.thenByDescending { it.state > 0 }.thenBy { it.name.lowercase() })
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (visible.isEmpty()) item { Text(uiStr(if (bucket == 2) R.string.steam_social_no_requests else R.string.steam_social_no_results), Modifier.padding(10.dp), color = BpColors.Dim) }
                        items(visible, key = { it.id }) { friend ->
                            BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                Row(Modifier.fillMaxWidth().clickable { selected = friend.id }.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    SteamFriendAvatar(friend)
                                    Column(Modifier.weight(1f)) {
                                        Text(friend.name, color = BpColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(when (friend.relationship) { 2 -> uiStr(R.string.steam_social_request_received); 4 -> uiStr(R.string.steam_social_request_sent); else -> steamFriendStatus(friend) },
                                            color = BpColors.Dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        messages[friend.id]?.lastOrNull()?.let { message -> Text(steamChatPreview(message.text), color = BpColors.Dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    }
                                    val count = unread[friend.id] ?: 0
                                    if (count > 0) Badge { Text(count.toString()) }
                                }
                                if (friend.relationship in setOf(2, 4)) Row(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (friend.relationship == 2) BpButton(uiStr(R.string.steam_social_accept), enabled = canManage) {
                                        SteamSocial.addFriend(context, friend.id) { if (it) SteamSocial.status.value = uiStr(R.string.steam_social_queued) }
                                    }
                                    BpButton(uiStr(if (friend.relationship == 2) R.string.steam_social_decline else R.string.steam_social_cancel_request), enabled = canManage) {
                                        SteamSocial.removeFriend(context, friend.id) { if (it) SteamSocial.status.value = uiStr(R.string.steam_social_queued) }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (current.app > 0) SteamFriendGameActions(current, allowLibrary = !session.gameActive)
                    val chat = messages[selected].orEmpty()
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, contentPadding = PaddingValues(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(chat.asReversed(), key = { it.key }) { message ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.self) Arrangement.End else Arrangement.Start) {
                                BpGlassPanel(Modifier.widthIn(max = 560.dp).fillMaxWidth(if (compact) 0.92f else 0.84f), shape = RoundedCornerShape(16.dp), tint = if (message.self) BpColors.Accent.copy(alpha = 0.16f) else Color.Transparent) {
                                    SteamChatMessageBody(message)
                                }
                            }
                        }
                    }
                    SteamChatComposer(selected, canChat, canManage)
                }
            }
        }
    }
    if (addFriend) SteamAddFriendDialog(onDismiss = { addFriend = false })
    remove?.let { friend ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text(uiStr(R.string.steam_social_remove)) },
            text = { Text(uiStr(R.string.steam_social_remove_confirm, friend.name)) },
            confirmButton = { TextButton(onClick = { SteamSocial.removeFriend(context, friend.id); remove = null }) { Text(uiStr(R.string.steam_social_remove)) } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text(uiStr(R.string.cancel)) } })
    }
}

/** Fits the caller's constraints, including the 410dp game menu. No Activity or service startup. */
@Composable
fun SteamGameChatPanel(onClose: () -> Unit) {
    Box(Modifier.widthIn(max = 410.dp).heightIn(max = 410.dp)) {
        SteamFriendsScreen(Modifier.fillMaxSize(), onBack = onClose, compact = true)
    }
}
