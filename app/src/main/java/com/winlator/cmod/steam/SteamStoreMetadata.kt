package com.winlator.cmod.steam

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Store/Cloud lookups; UI-free, reused by the Big Picture detail screen. */
internal object SteamStoreMetadata {
    fun fetch(id: Int): JSONObject {
        val connection = URL("https://store.steampowered.com/api/appdetails?appids=$id&cc=us&l=english").openConnection() as HttpURLConnection
        connection.connectTimeout = 10000
        connection.readTimeout = 12000
        connection.setRequestProperty("Accept", "application/json")
        return try {
            if (connection.responseCode != 200) return JSONObject()
            val text = connection.inputStream.bufferedReader().use { it.readText().take(1500000) }
            JSONObject(text).optJSONObject(id.toString())?.optJSONObject("data") ?: JSONObject()
        } finally { connection.disconnect() }
    }
    fun cloudListing(id: Int): JSONObject {
        val future = CompletableFuture<JSONObject>()
        SteamSession.work {
            try {
                check(SteamSession.signedIn && !SteamSession.gameActive)
                future.complete(JSONObject(SteamSession.session?.getCloudFileList(id) ?: error("Steam Cloud unavailable")))
            } catch (error: Throwable) { future.completeExceptionally(error) }
        }
        return future.get(35, TimeUnit.SECONDS)
    }
}
