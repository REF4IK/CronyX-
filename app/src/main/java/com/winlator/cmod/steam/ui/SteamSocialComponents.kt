package com.winlator.cmod.steam.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamChatContent
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.ui.components.glassFieldColors
import com.winlator.cmod.ui.uiStr
import java.text.DateFormat
import java.util.Date

@Composable
internal fun steamPersonaLabel(state: Int?): String = uiStr(when (state) {
    0 -> R.string.steam_ui_offline
    1 -> R.string.steam_bp_online
    2 -> R.string.steam_social_busy
    3 -> R.string.steam_social_away
    4 -> R.string.steam_social_snooze
    5 -> R.string.steam_social_looking_trade
    6 -> R.string.steam_social_looking_play
    7 -> R.string.steam_bp_invisible
    else -> R.string.steam_social_unknown_status
})

@Composable
internal fun steamFriendStatus(friend: SteamSocial.Friend): String = if (friend.app > 0 || friend.gameName.isNotBlank()) {
    friend.gameName.ifBlank { uiStr(R.string.steam_friend_ingame) } + friend.rp["status"]?.takeIf { it.isNotBlank() && it != friend.gameName }?.let { " · $it" }.orEmpty()
} else steamPersonaLabel(friend.state)

internal fun steamChatPreview(text: String): String = if (SteamChatContent.imageUrl(text) != null) uiStr(R.string.steam_social_image) else SteamChatContent.plainText(text)

/** Only a STARTED, visible chat suppresses its unread count/notification. */
@Composable
internal fun SteamConversationPresence(id: Long) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, id) {
        var lease: AutoCloseable? = null
        fun update() {
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                if (lease == null) lease = SteamSocial.conversation(context, id)
            } else { lease?.close(); lease = null }
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        owner.lifecycle.addObserver(observer)
        update()
        onDispose { owner.lifecycle.removeObserver(observer); lease?.close() }
    }
}

@Composable
internal fun SteamChatComposer(id: Long, canChat: Boolean, canUpload: Boolean) {
    val context = LocalContext.current
    var draft by rememberSaveable(id) { mutableStateOf("") }
    var sending by remember(id) { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var imageTarget by rememberSaveable { mutableLongStateOf(id) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !uploading) {
            uploading = true
            SteamSocial.sendImage(context, imageTarget, uri) { uploading = false }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
        IconButton(enabled = canUpload && !uploading, onClick = { imageTarget = id; pickImage.launch("image/*") }) {
            if (uploading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Outlined.Image, uiStr(R.string.steam_social_pick_image), tint = if (canUpload) BpColors.BlueText else BpColors.Dim)
        }
        OutlinedTextField(
            draft, { draft = it.take(2048); if (it.isNotBlank()) SteamSocial.sendTyping(context, id) }, Modifier.weight(1f),
            placeholder = { Text(uiStr(R.string.steam_chat_message), fontSize = 13.sp) },
            enabled = canChat, minLines = 1, maxLines = 2, shape = RoundedCornerShape(14.dp), colors = glassFieldColors(),
        )
        IconButton(enabled = canChat && draft.isNotBlank() && !sending, onClick = {
            val text = draft
            sending = true
            val accepted = SteamSocial.send(context, id, text) { ok ->
                sending = false
                if (ok && draft == text) draft = ""
            }
            if (!accepted) { sending = false; SteamSocial.status.value = uiStr(R.string.steam_social_message_failed) }
        }) {
            if (sending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.AutoMirrored.Outlined.Send, uiStr(R.string.steam_chat_send), tint = BpColors.BlueText)
        }
    }
}

@Composable
internal fun SteamChatMessageBody(message: SteamSocial.Message) {
    val context = LocalContext.current
    val parts = remember(message.text) { SteamChatContent.parts(message.text) }
    var image by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parts.forEach { part -> when (part) {
            is SteamChatContent.Part.Image -> AsyncImage(
                model = part.url, contentDescription = uiStr(R.string.steam_social_image), contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp, max = 220.dp).clip(RoundedCornerShape(10.dp)).clickable { image = part.url },
            )
            is SteamChatContent.Part.Text -> if (part.value.isNotBlank()) {
                val richText = remember(part.value) { steamChatAnnotated(part.value) }
                @Suppress("DEPRECATION")
                ClickableText(richText, style = MaterialTheme.typography.bodyMedium.copy(color = BpColors.Text), onClick = { offset ->
                    richText.getStringAnnotations("url", offset, offset).firstOrNull()?.let { link ->
                        SteamChatContent.webUrl(link.item)?.let { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } }
                    }
                })
            }
        } }
        val time = remember(message.time) { if (message.time > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.time * 1000)) else "" }
        if (time.isNotEmpty()) Text((if (message.self) uiStr(R.string.steam_chat_you) + " · " else "") + time, color = BpColors.Dim, fontSize = 10.sp)
    }
    image?.let { url -> Dialog(onDismissRequest = { image = null }) {
        Surface(shape = RoundedCornerShape(16.dp), color = BpColors.BgDeep) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                AsyncImage(url, uiStr(R.string.steam_social_image), Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 420.dp), contentScale = ContentScale.Fit)
                TextButton(onClick = { image = null }, modifier = Modifier.align(Alignment.End)) { Text(uiStr(R.string.steam_social_close)) }
            }
        }
    } }
}

private data class OpenTag(val tag: String, val value: String, val start: Int)

/** BBCode is rendered as text spans, with explicit taps for links. No HTML/WebView execution. */
internal fun steamChatAnnotated(text: String): AnnotatedString {
    val result = AnnotatedString.Builder()
    val stack = mutableListOf<OpenTag>()
    var position = 0
    for (match in SteamChatContent.tags.findAll(text)) {
        result.append(text.substring(position, match.range.first))
        val tag = match.groupValues[2].lowercase()
        if (match.groupValues[1].isEmpty()) stack.add(OpenTag(tag, match.groupValues[3].trim('"', '\''), result.length))
        else {
            val index = stack.indexOfLast { it.tag == tag }
            if (index >= 0) {
                val open = stack.removeAt(index)
                val end = result.length
                val style = when (tag) {
                    "b" -> SpanStyle(fontWeight = FontWeight.Bold)
                    "i" -> SpanStyle(fontStyle = FontStyle.Italic)
                    "u" -> SpanStyle(textDecoration = TextDecoration.Underline)
                    "s", "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    "code" -> SpanStyle(fontFamily = FontFamily.Monospace)
                    "url" -> SpanStyle(color = BpColors.BlueText, textDecoration = TextDecoration.Underline)
                    else -> SpanStyle()
                }
                result.addStyle(style, open.start, end)
                if (tag == "url") SteamChatContent.webUrl(open.value.ifBlank { result.toAnnotatedString().text.substring(open.start, end) })?.let { result.addStringAnnotation("url", it, open.start, end) }
            }
        }
        position = match.range.last + 1
    }
    result.append(text.substring(position))
    return result.toAnnotatedString()
}

@Composable
internal fun SteamFriendGameActions(friend: SteamSocial.Friend, allowLibrary: Boolean) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var explain by remember(friend.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        BpButton(uiStr(if (friend.connect.isBlank()) R.string.steam_social_open_library else R.string.steam_social_join_library), modifier = Modifier.weight(1f), enabled = allowLibrary) {
            if (friend.connect.isNotBlank()) explain = true else context.startActivity(SteamFriendsActivity.gameIntent(context, friend))
        }
        if (friend.connect.isNotBlank()) IconButton(onClick = { clipboard.setText(AnnotatedString(friend.connect)) }) {
            Icon(Icons.Outlined.ContentCopy, uiStr(R.string.steam_social_copy_connect), tint = BpColors.BlueText)
        }
    }
    if (explain) AlertDialog(onDismissRequest = { explain = false }, title = { Text(friend.gameName.ifBlank { uiStr(R.string.steam_friend_ingame) }) },
        text = { Text(uiStr(R.string.steam_social_join_help)) },
        confirmButton = { TextButton(onClick = { explain = false; context.startActivity(SteamFriendsActivity.gameIntent(context, friend)) }) { Text(uiStr(R.string.steam_social_open_library)) } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text(uiStr(R.string.cancel)) } })
}

@Composable
internal fun SteamAddFriendDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var input by rememberSaveable { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var invite by rememberSaveable { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    val id = SteamChatContent.friendId(input)
    val ownId = remember { SteamCredentials.load(context)?.optLong("id") ?: 0 }
    val canManage = SteamSocial.canManage(context)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(uiStr(R.string.steam_bp_add_friends)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!canManage) Text(uiStr(R.string.steam_social_connect_first))
            OutlinedTextField(input, { input = it.take(180) }, Modifier.fillMaxWidth(), singleLine = true, enabled = canManage && !working,
                label = { Text(uiStr(R.string.steam_social_add_hint)) }, isError = input.isNotBlank() && (id == null || id == ownId))
            if (input.isNotBlank() && (id == null || id == ownId)) Text(uiStr(R.string.steam_social_invalid_friend), color = MaterialTheme.colorScheme.error)
            if (feedback.isNotBlank()) Text(feedback)
            if (working) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            BpButton(uiStr(R.string.steam_social_invite_link), enabled = canManage && !working) {
                working = true
                SteamSocial.inviteLink(context) { link -> working = false; invite = link.orEmpty(); if (link == null) feedback = uiStr(R.string.steam_social_action_failed) }
            }
            if (invite.isNotBlank()) {
                Text(invite)
                TextButton(onClick = { clipboard.setText(AnnotatedString(invite)); feedback = uiStr(R.string.steam_social_copied) }) { Text(uiStr(R.string.steam_social_copy_invite)) }
            }
        }
    }, confirmButton = {
        TextButton(enabled = canManage && !working && id != null && id != ownId, onClick = {
            id?.let { friendId ->
                working = true
                SteamSocial.addFriend(context, friendId) { ok -> working = false; feedback = uiStr(if (ok) R.string.steam_social_queued else R.string.steam_social_action_failed) }
            }
        }) { Text(uiStr(R.string.steam_bp_add_friends)) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(uiStr(R.string.cancel)) } })
}
