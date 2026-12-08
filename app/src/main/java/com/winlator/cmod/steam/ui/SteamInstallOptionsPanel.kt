package com.winlator.cmod.steam.ui

import android.content.SharedPreferences
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamCatalog
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamInstallOptions
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Also observes writes outside this screen; setters immediately update the Apply action. */
@Composable
internal fun rememberSteamInstallSelection(id: Int, signedIn: Boolean): State<SteamInstallOptions.Selection> {
    val context = LocalContext.current
    val account = remember(signedIn, SteamSession.session) { SteamCredentials.load(context)?.optLong("id") ?: 0L }
    val prefs = remember(context) { context.getSharedPreferences("steam-settings", 0) }
    val result = remember(context, id, account) { mutableStateOf(SteamInstallOptions.selection(context, id)) }
    DisposableEffect(prefs, id, account) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "install-branch-$id" || key == "install-language-$id" || key == "install-dlc-$account-$id") {
                result.value = SteamInstallOptions.selection(context, id)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        result.value = SteamInstallOptions.selection(context, id)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return result
}

@Composable
internal fun SteamInstallOptionsPanel(
    id: Int,
    pics: JSONObject,
    installedInfo: JSONObject,
    installed: Boolean,
    selection: SteamInstallOptions.Selection,
    state: SteamUiSnapshot,
    busy: Boolean,
    onDlc: () -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var branchMenu by remember(id) { mutableStateOf(false) }
    var languageMenu by remember(id) { mutableStateOf(false) }
    var betaBranch by remember(id) { mutableStateOf<String?>(null) }
    var password by remember(id) { mutableStateOf("") }
    var checking by remember(id) { mutableStateOf(false) }
    var betaError by remember(id) { mutableStateOf(false) }
    val hasTask = SteamSession.downloadQueueSnapshot().any { it.id == id }
    val editable = !hasTask && !state.gameActive && !busy
    val branches = remember(pics) { SteamCatalog.branches(pics) }
    val languages = remember(pics) { SteamCatalog.languages(pics) }
    fun change(action: () -> Unit) { runCatching(action).onFailure { onError(it.message ?: uiStr(R.string.ui_unknown_error)) } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(uiStr(R.string.steam_details_install_options), color = BpColors.Text, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                BpChip(uiStr(R.string.steam_store_version) + ": " + selection.branch, onClick = if (editable && pics.optJSONObject("depots") != null) ({ branchMenu = true }) else null)
                DropdownMenu(branchMenu && editable, { branchMenu = false }, containerColor = BpColors.Card) {
                    branches.forEach { option ->
                        val locked = SteamCatalog.passwordRequired(pics, option)
                        DropdownMenuItem(
                            text = { Text(option, color = BpColors.Text) },
                            leadingIcon = if (locked) ({ Icon(Icons.Outlined.Lock, uiStr(R.string.steam_details_beta_password), tint = BpColors.Dim) }) else null,
                            onClick = {
                                branchMenu = false
                                if (locked) { betaBranch = option; password = ""; betaError = false }
                                else change { SteamInstallOptions.setBranch(context, id, option) }
                            },
                        )
                    }
                }
            }
            Box {
                BpChip(uiStr(R.string.steam_store_language) + ": " + selection.language, onClick = if (editable && pics.optJSONObject("depots") != null) ({ languageMenu = true }) else null)
                DropdownMenu(languageMenu && editable, { languageMenu = false }, containerColor = BpColors.Card) {
                    languages.forEach { option ->
                        DropdownMenuItem(text = { Text(option, color = BpColors.Text) }, onClick = {
                            languageMenu = false
                            change { SteamInstallOptions.setLanguage(context, id, option) }
                        })
                    }
                }
            }
            BpButton(uiStr(R.string.steam_details_dlc_selection, selection.dlc.size), icon = Icons.Outlined.Extension, onClick = onDlc)
        }
        if (installed && SteamInstallOptions.changed(selection, installedInfo)) {
            Text(uiStr(R.string.steam_details_options_pending), color = BpColors.Dim, fontSize = 12.sp)
            BpButton(uiStr(R.string.steam_store_apply_options), enabled = editable && state.signedIn && installedInfo.length() > 0) { SteamSession.update(id) }
        }
    }
    if (betaBranch != null) {
        AlertDialog(
            onDismissRequest = { if (!checking) { betaBranch = null; password = "" } },
            title = { Text(uiStr(R.string.steam_details_unlock_beta, betaBranch.orEmpty()), color = BpColors.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(password, { password = it }, enabled = !checking && editable, singleLine = true,
                        label = { Text(uiStr(R.string.steam_details_beta_password)) }, visualTransformation = PasswordVisualTransformation())
                    if (checking) LinearProgressIndicator(Modifier.fillMaxWidth(), color = BpColors.Blue)
                    if (betaError) Text(uiStr(R.string.steam_details_beta_failed), color = BpColors.Red, fontSize = 13.sp)
                    if (!state.signedIn) Text(uiStr(R.string.steam_ui_enable_signin), color = BpColors.Dim, fontSize = 13.sp)
                }
            },
            containerColor = BpColors.Card,
            confirmButton = {
                TextButton(enabled = !checking && editable && state.signedIn && password.isNotEmpty(), onClick = {
                    val version = betaBranch ?: return@TextButton
                    val entered = password
                    checking = true; betaError = false; password = ""
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { SteamInstallOptions.unlockBeta(context, id, version, entered) } }
                        checking = false
                        if (result.isSuccess) betaBranch = null else betaError = true
                    }
                }) { Text(uiStr(R.string.steam_details_unlock), color = BpColors.BlueText) }
            },
            dismissButton = { TextButton(enabled = !checking, onClick = { betaBranch = null; password = "" }) { Text(uiStr(R.string.steam_ui_cancel), color = BpColors.Dim) } },
        )
    }
}
