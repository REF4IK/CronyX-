package com.winlator.cmod.steam

import android.content.Context
import androidx.compose.runtime.*
import com.winlator.cmod.ui.library.LibraryItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable fun rememberSteamLibrary(context: Context, json: String, enabled: Boolean = true, filterType: String = "game"): List<LibraryItem> {
    val changes = SteamGames.version
    val artwork = SteamLibrary.artworkVersion
    val items by produceState(emptyList<LibraryItem>(), json, enabled, changes, artwork, filterType) {
        value = if (enabled) withContext(Dispatchers.IO) { SteamLibrary.items(context, json, filterType) } else emptyList()
    }
    return items
}

internal data class SteamUserSnapshot(val profile: JSONObject = JSONObject(), val owned: Map<Int, JSONObject> = emptyMap(), val achievements: Map<Int, List<SteamUserData.Achievement>> = emptyMap(), val account: Long = 0L)
@Composable internal fun rememberSteamUserSnapshot(context: Context): SteamUserSnapshot {
    val steam = observeSteam()
    val account = SteamUserData.accountId(context)
    LaunchedEffect(account, steam.signedIn, steam.gameActive, steam.libraryLoading) {
        if (steam.signedIn && !steam.gameActive) SteamUserData.onSignedIn(context)
    }
    val revision = SteamUserData.contentRevision.intValue
    val snapshot by produceState(SteamUserSnapshot(), account, revision) {
        value = withContext(Dispatchers.IO) {
            val games = SteamUserData.owned(context, account)
            SteamUserSnapshot(SteamUserData.profile(context, account), (0 until games.length()).mapNotNull { games.optJSONObject(it) }.associateBy { it.optInt("appId") }, SteamUserData.cachedAchievements(context, account), account)
        }
    }
    // A produceState retains its previous value until IO completes; never show it to the next user.
    return if (snapshot.account == account) snapshot else SteamUserSnapshot()
}

internal data class SteamGameSnapshot(val ready: Boolean = false, val info: JSONObject = JSONObject(), val play: JSONObject? = null, val achievements: List<SteamUserData.Achievement>? = null, val account: Long = 0L, val appId: Int = 0)
@Composable internal fun rememberSteamGameSnapshot(context: Context, id: Int): SteamGameSnapshot {
    val steam = observeSteam()
    val account = SteamUserData.accountId(context)
    LaunchedEffect(account, id, steam.signedIn, steam.gameActive) {
        if (steam.signedIn && !steam.gameActive) SteamUserData.refreshAchievements(context, id)
    }
    val revision = SteamUserData.contentRevision.intValue
    val snapshot by produceState(SteamGameSnapshot(), id, account, revision) {
        value = withContext(Dispatchers.IO) {
            SteamGameSnapshot(true, runCatching { SteamGames.info(context, id) }.getOrDefault(JSONObject()), SteamUserData.game(context, id, account),
                SteamUserData.achievementData(context, id, account)?.let { SteamUserData.parseAchievements(it, id) }, account, id)
        }
    }
    return if (snapshot.account == account && snapshot.appId == id) snapshot else SteamGameSnapshot()
}
