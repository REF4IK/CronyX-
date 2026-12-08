package com.winlator.cmod.steam.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExitToApp
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.steam.observeSteam
import com.winlator.cmod.steam.rememberSteamUserSnapshot
import com.winlator.cmod.ui.uiStr

/** Страница аккаунта Steam (photooo/4.png). */
@Composable
fun SteamAccountScreen(
    onBack: () -> Unit,
    onSwitchAccount: () -> Unit,
    signOut: () -> Unit,
    onLibrary: () -> Unit = {},
    onDownloads: () -> Unit = {},
    onSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val user = rememberSteamUserSnapshot(context)
    val session = observeSteam()
    val persona by SteamSocial.persona.collectAsState()
    val id = remember { SteamCredentials.load(context)?.optLong("id") ?: 0L }
    val name = user.profile.optString("playerName").ifBlank { uiStr(R.string.steam_ui_profile) }
    val hash = user.profile.optString("avatarHash")
    val friendCode = remember(id) { if (id > 76561197960265728L) (id - 76561197960265728L).toString() else id.toString() }
    var statusMenu by remember { mutableStateOf(false) }
    val clock = rememberClockText()
    val narrow = LocalConfiguration.current.screenWidthDp < 700
    val side = if (narrow) 20.dp else 60.dp

    BackHandler { onBack() }
    LaunchedEffect(session.signedIn, session.gameActive) { SteamSocial.appEvent(context) }

    fun open(url: String) = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            BpTopBar(
                clock = clock,
                avatarHash = hash,
                onSearch = { open("https://store.steampowered.com/search/") },
                onLanguage = { open("https://store.steampowered.com/account/languagepreferences/") },
                onAvatar = {},
                onBack = onBack,
            )
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = side, end = side, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Карточка профиля
                BpGlassPanel(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(26.dp),
                    tint = BpColors.Accent.copy(alpha = 0.10f),
                ) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        BpAvatar(hash, onClick = {}, size = 64)
                        Column(Modifier.weight(1f)) {
                            Text(name, color = BpColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            Text(steamPersonaLabel(if (session.signedIn && !session.gameActive) persona.actual else null), color = BpColors.BlueText, fontSize = 12.sp)
                            if (id > 0) {
                                Spacer(Modifier.height(4.dp))
                                Text("${user.owned.size} ${uiStr(R.string.steam_ui_games).lowercase()}", color = BpColors.Dim, fontSize = 11.sp)
                            }
                        }
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).background(BpColors.Accent.copy(alpha = 0.18f))
                                .border(1.dp, BpColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(50))
                                .clickable { if (id > 0) open("https://steamcommunity.com/profiles/$id") }
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                        ) {
                            Text(uiStr(R.string.steam_bp_open_profile), color = BpColors.PillSelectedText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                // Быстрые разделы профиля
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileLink(Icons.Outlined.GridView, uiStr(R.string.steam_ui_library), Modifier.weight(1f), onLibrary)
                    ProfileLink(Icons.Outlined.Download, uiStr(R.string.steam_ui_downloads), Modifier.weight(1f), onDownloads)
                    ProfileLink(Icons.Outlined.Settings, uiStr(R.string.steam_library_settings), Modifier.weight(1f), onSettings)
                }
                // Ваш статус
                BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(uiStr(R.string.steam_bp_status), color = BpColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(uiStr(when {
                                !session.signedIn || session.gameActive || !SteamSocial.enabled(context) -> R.string.steam_social_status_saved
                                persona.actual != persona.desired -> R.string.steam_social_status_pending
                                else -> R.string.steam_bp_status_desc
                            }), color = BpColors.Dim, fontSize = 12.sp)
                        }
                        Box {
                            Row(
                                Modifier.width(if (narrow) 170.dp else 220.dp).height(42.dp)
                                    .clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.05f))
                                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
                                    .clickable { statusMenu = true }.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(steamPersonaLabel(persona.desired), Modifier.weight(1f), color = BpColors.Text, fontSize = 13.sp)
                                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = BpColors.Dim)
                            }
                            DropdownMenu(statusMenu, { statusMenu = false }, containerColor = Color(0xFF151821)) {
                                listOf(1, 2, 3, 4, 7, 0).forEach { state ->
                                    DropdownMenuItem(text = { Text(steamPersonaLabel(state), color = BpColors.Text) }, onClick = {
                                        SteamSocial.setPersona(context, state)
                                        statusMenu = false
                                    })
                                }
                            }
                        }
                    }
                }
                // Код дружбы
                BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            uiStr(R.string.steam_bp_friend_code, friendCode),
                            Modifier.weight(1f).clickable {
                                clipboard.setText(AnnotatedString(friendCode))
                                Toast.makeText(context, uiStr(R.string.steam_bp_friend_code_copied), Toast.LENGTH_SHORT).show()
                            },
                            color = BpColors.Text, fontSize = 14.sp,
                        )
                        BpButton(uiStr(R.string.steam_bp_add_friends)) {
                            context.startActivity(Intent(context, SteamFriendsActivity::class.java).putExtra(SteamFriendsActivity.EXTRA_ADD_FRIEND, true))
                        }
                    }
                }
                // Аккаунт
                BpGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(uiStr(R.string.steam_bp_account_name, name), Modifier.weight(1f), color = BpColors.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        BpButton(uiStr(R.string.steam_ui_sign_out), icon = Icons.Outlined.ExitToApp, destructive = true) { signOut() }
                        BpButton(uiStr(R.string.steam_bp_switch_account)) { onSwitchAccount() }
                    }
                }
                Text(
                    uiStr(R.string.steam_bp_disclaimer),
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    color = BpColors.Dim, fontSize = 10.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ProfileLink(icon: ImageVector, title: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    BpGlassPanel(modifier, shape = RoundedCornerShape(20.dp), tint = Color.White.copy(alpha = 0.012f)) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 82.dp).clickable(onClick = onClick).padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, null, Modifier.size(22.dp), tint = BpColors.Text)
            Spacer(Modifier.height(8.dp))
            Text(title, color = BpColors.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
