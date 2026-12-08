package com.winlator.cmod.steam.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.steam.SteamDlc
import com.winlator.cmod.steam.SteamInstallOptions
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamUiSnapshot
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun SteamDlcPanel(
    appId: Int,
    pics: JSONObject,
    store: JSONObject,
    selection: SteamInstallOptions.Selection,
    state: SteamUiSnapshot,
    openStore: (Int) -> Unit,
    close: () -> Unit,
) {
    val context = LocalContext.current
    // Keep a saved, no-longer-published DLC visible so it can still be deselected.
    val ids = remember(pics, store, selection.dlc) { SteamDlc.ids(pics, store) + selection.dlc }
    var retry by remember(appId) { mutableIntStateOf(0) }
    var error by remember(appId) { mutableStateOf(false) }
    var loading by remember(appId) { mutableStateOf(false) }
    val entries by produceState(emptyList<SteamDlc.Entry>(), appId, ids, state.signedIn, state.gameActive, state.library, state.libraryLoading, retry) {
        value = emptyList(); error = false
        val session = SteamSession.session
        loading = state.signedIn && !state.gameActive && session != null && ids.isNotEmpty()
        if (loading && session != null) {
            val result = withContext(Dispatchers.IO) { runCatching { SteamDlc.entries(session, ids, !state.libraryLoading) } }
            value = result.getOrDefault(emptyList()); error = result.isFailure
        }
        loading = false
    }
    val rows = remember(ids, entries) { ids.sorted().map { id -> entries.firstOrNull { it.id == id } ?: SteamDlc.Entry(id, "DLC $id", SteamDlc.Ownership.UNKNOWN) } }
    val editable = !state.gameActive && SteamSession.downloadQueueSnapshot().none { it.id == appId }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(uiStr(R.string.steam_details_dlc_title), color = BpColors.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(uiStr(R.string.steam_details_dlc_hint), color = BpColors.Dim, fontSize = 13.sp)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = BpColors.Blue)
                if (!state.signedIn) Text(uiStr(R.string.steam_details_dlc_connect), color = BpColors.Dim, fontSize = 13.sp)
                if (error) Text(uiStr(R.string.steam_details_dlc_error), color = BpColors.Red, fontSize = 13.sp)
                if (rows.isEmpty()) Text(uiStr(R.string.steam_details_dlc_empty), color = BpColors.Dim, fontSize = 13.sp)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(rows, key = { it.id }) { dlc ->
                        val selected = dlc.id in selection.dlc
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(checked = selected, enabled = editable && (selected || dlc.ownership == SteamDlc.Ownership.OWNED), onCheckedChange = { checked ->
                                runCatching { SteamInstallOptions.setSelectedDlc(context, appId, if (checked) selection.dlc + dlc.id else selection.dlc - dlc.id) }
                                    .onFailure { error = true }
                            })
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(dlc.name, color = BpColors.Text, fontSize = 14.sp)
                                Text(uiStr(when (dlc.ownership) {
                                    SteamDlc.Ownership.OWNED -> R.string.steam_details_dlc_owned
                                    SteamDlc.Ownership.NOT_OWNED -> R.string.steam_details_dlc_not_owned
                                    SteamDlc.Ownership.UNKNOWN -> R.string.steam_details_dlc_unknown
                                }), color = if (dlc.ownership == SteamDlc.Ownership.OWNED) BpColors.BlueText else BpColors.Dim, fontSize = 12.sp)
                            }
                            TextButton(onClick = { openStore(dlc.id) }) { Text(uiStr(R.string.steam_bp_store_page), color = BpColors.BlueText, fontSize = 12.sp) }
                        }
                    }
                }
            }
        },
        containerColor = BpColors.Card,
        confirmButton = { TextButton(onClick = close) { Text(uiStr(R.string.steam_details_done), color = BpColors.BlueText) } },
        dismissButton = { TextButton(enabled = state.signedIn && !state.gameActive && !loading, onClick = { retry++ }) { Text(uiStr(R.string.steam_details_retry_ownership), color = BpColors.Dim) } },
    )
}
