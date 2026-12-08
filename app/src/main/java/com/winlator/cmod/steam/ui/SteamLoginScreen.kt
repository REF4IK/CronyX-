package com.winlator.cmod.steam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamSettings
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.steam.steamStatusText
import com.winlator.cmod.steam.SteamQrCode
import com.winlator.cmod.ui.components.GlassChip
import com.winlator.cmod.ui.components.GlassFieldShape
import com.winlator.cmod.ui.components.GlassPill
import com.winlator.cmod.ui.components.GlassSolidPill
import com.winlator.cmod.ui.components.GlassSurface
import com.winlator.cmod.ui.components.glassFieldColors
import com.winlator.cmod.ui.components.glassTitleColor
import com.winlator.cmod.ui.theme.WinZShapes
import com.winlator.cmod.ui.uiStr

/** Вход: аккаунт / QR / Steam Guard — стеклянная карточка поверх градиента. */
@Composable
fun SteamLoginScreen(state: SteamUiSnapshot, onBack: () -> Unit) {
    val context = LocalContext.current
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var qr by rememberSaveable { mutableStateOf(false) }
    var rememberSession by rememberSaveable { mutableStateOf(SteamSettings.rememberSession(context)) }
    DisposableEffect(Unit) {
        onDispose { if (!SteamSession.savedAccount && SteamSession.signingIn) SteamSession.cancelLogin() }
    }
    LaunchedEffect(qr, state.ready) {
        if (qr && state.ready && !SteamSession.signingIn) SteamSession.loginQr(rememberSession)
    }
    Box(
        Modifier.fillMaxSize().background(SteamFallbackGradient()),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, uiStr(R.string.steam_ui_back), tint = glassTitleColor())
                }
                Icon(Icons.Outlined.SportsEsports, null, Modifier.size(40.dp), tint = Color.White)
                Text("CronyX", style = MaterialTheme.typography.headlineSmall, color = glassTitleColor())
            }
            GlassSurface(Modifier.fillMaxWidth(), shape = WinZShapes.ExtraLarge, padded = true) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(uiStr(R.string.steam_ui_login_title), style = MaterialTheme.typography.titleLarge, color = glassTitleColor())
                    Text(
                        uiStr(R.string.steam_ui_login_intro),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Row(Modifier.fillMaxWidth().clip(GlassFieldShape).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(false to R.string.steam_login_account, true to R.string.steam_login_qr).forEach { (value, label) ->
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                GlassChip(
                                    text = uiStr(label),
                                    onClick = { if (qr != value) { SteamSession.cancelLogin(); password = ""; code = ""; qr = value } },
                                    accent = qr == value,
                                )
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = rememberSession,
                            enabled = !state.busy,
                            onCheckedChange = { value ->
                                rememberSession = value
                                SteamSettings.setRememberSession(context, value)
                            },
                        )
                        Column(Modifier.weight(1f)) {
                            Text(uiStr(R.string.steam_auth_remember_me), color = glassTitleColor())
                            if (!rememberSession) Text(
                                uiStr(R.string.steam_auth_temporary_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    when {
                        qr -> {
                            SteamQrCode(state.qrUrl, 220.dp)
                            Text(uiStr(if (state.authRemoteInteraction) R.string.steam_auth_qr_scanned else R.string.steam_qr_scan), style = MaterialTheme.typography.titleMedium, color = glassTitleColor())
                            Text(
                                uiStr(if (state.authRemoteInteraction) R.string.steam_auth_qr_scanned_help else R.string.steam_qr_help),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            GlassPill(
                                onClick = { SteamSession.cancelLogin(); SteamSession.loginQr(rememberSession) },
                                enabled = state.ready && !state.gameActive,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(uiStr(R.string.steam_qr_refresh))
                            }
                        }
                        state.guard.isNotEmpty() -> {
                            Text(steamStatusText(state.guard), style = MaterialTheme.typography.titleSmall, color = glassTitleColor())
                            OutlinedTextField(
                                code, { code = it },
                                singleLine = true,
                                label = { Text(uiStr(R.string.steam_ui_guard_code)) },
                                shape = GlassFieldShape,
                                colors = glassFieldColors(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassSolidPill(
                                onClick = { SteamSession.guard.submit(code); code = "" },
                                enabled = code.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(uiStr(R.string.steam_ui_confirm_code)) }
                        }
                        else -> {
                            OutlinedTextField(
                                username, { username = it },
                                placeholder = { Text(uiStr(R.string.steam_ui_account_name)) },
                                leadingIcon = { Icon(Icons.Outlined.PersonOutline, null) },
                                singleLine = true,
                                enabled = !state.busy,
                                shape = GlassFieldShape,
                                colors = glassFieldColors(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                password, { password = it },
                                placeholder = { Text(uiStr(R.string.steam_ui_password)) },
                                leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { visible = !visible }) {
                                        Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, uiStr(R.string.steam_ui_show_password))
                                    }
                                },
                                singleLine = true,
                                enabled = !state.busy,
                                shape = GlassFieldShape,
                                colors = glassFieldColors(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassSolidPill(
                                onClick = { SteamSession.login(username, password, rememberSession); password = ""; visible = false },
                                enabled = state.ready && !state.busy && username.isNotBlank() && password.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                            ) {
                                if (state.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Color.White)
                                else Text(uiStr(R.string.steam_ui_sign_in))
                            }
                        }
                    }
                    if (state.authError.isNotEmpty()) Text(steamStatusText(state.authError), color = MaterialTheme.colorScheme.error)
                    Text(steamStatusText(state.status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!state.gameActive && !state.ready && !state.busy) {
                            TextButton(onClick = { SteamSession.reconnect() }) { Text(uiStr(R.string.steam_ui_reconnect), color = glassTitleColor()) }
                        }
                        if (!qr && (state.busy || state.guard.isNotEmpty())) {
                            TextButton(onClick = { SteamSession.cancelLogin() }) { Text(uiStr(R.string.steam_ui_cancel_login), color = glassTitleColor()) }
                        }
                    }
                }
            }
        }
    }
}
