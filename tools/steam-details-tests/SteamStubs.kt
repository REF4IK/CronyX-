package com.winlator.cmod.steam

import android.content.Context
import com.winlator.cmod.feature.stores.steam.ludashisteam.LudashiSteamSession
import org.json.JSONObject

object SteamCredentials {
    var userId = 1L
    fun load(context: Context): JSONObject = JSONObject().put("id", userId)
}

object SteamSession {
    var session: LudashiSteamSession? = null
    var signedIn = true
    var gameActive = false
    var downloading = false
    var libraryLoading = false
    var tasks = emptyList<Task>()
    data class Task(val id: Int)
    fun downloadQueueSnapshot() = tasks
}

object SteamStoreMetadata {
    var store = JSONObject()
    fun fetch(id: Int): JSONObject = store
}
