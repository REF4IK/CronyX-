package com.winlator.cmod.steam

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Only local download options/metadata are stored here; credentials remain in SteamCredentials. */
internal object SteamDownloadJournal {
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "steam-download-queue.json"))

    fun load(context: Context): List<SteamDownloadQueueItem> {
        val journal = file(context)
        if (!journal.baseFile.isFile) return emptyList()
        val entries = JSONArray(journal.openRead().bufferedReader().use { it.readText() })
        return (0 until entries.length()).map { index ->
            val entry = entries.getJSONObject(index)
            val depots = entry.getJSONArray("depots")
            val selected = entry.optJSONArray("selectedDlcDepots") ?: JSONArray()
            val request = SteamDownloadRequest(
                entry.getInt("id"), entry.getLong("accountId"), entry.getString("name"),
                entry.getString("directory"), entry.getJSONObject("metadata").toString(),
                entry.getString("branch"), entry.getString("language"), entry.getBoolean("forceVerify"),
                entry.getBoolean("installedBefore"), SteamDownloadOperation.valueOf(entry.getString("operation")),
                (0 until depots.length()).map { depotIndex -> depots.getJSONObject(depotIndex).let {
                    SteamDownloadDepot(it.getInt("id"), it.getString("manifest").toULong().toLong(), it.optLong("size"), it.optInt("appId"), it.optString("branch", entry.getString("branch")), it.optInt("dlcAppId"))
                } },
                (0 until selected.length()).map { selected.getInt(it) }.toSet(),
            )
            SteamDownloadQueueItem(request, SteamDownloadState.valueOf(entry.getString("state")), entry.optString("error"), entry.optLong("done"), entry.optLong("total"))
        }
    }

    fun save(context: Context, items: List<SteamDownloadQueueItem>) {
        val entries = JSONArray()
        items.forEach { item ->
            val request = item.request
            val depots = JSONArray()
            request.depots.forEach { depots.put(JSONObject().put("id", it.id).put("manifest", it.manifest.toULong().toString()).put("size", it.size).put("appId", it.appId).put("branch", it.branch).put("dlcAppId", it.dlcAppId)) }
            entries.put(JSONObject().put("id", request.id).put("accountId", request.accountId).put("name", request.name)
                .put("directory", request.directory).put("metadata", JSONObject(request.metadata))
                .put("branch", request.branch).put("language", request.language).put("forceVerify", request.forceVerify)
                .put("installedBefore", request.installedBefore).put("operation", request.operation.name)
                .put("depots", depots).put("selectedDlcDepots", JSONArray(request.selectedDlcDepots.toList()))
                .put("state", item.state.name).put("error", item.error).put("done", item.done).put("total", item.total))
        }
        val journal = file(context)
        val output = journal.startWrite()
        try { output.write(entries.toString().toByteArray(Charsets.UTF_8)); journal.finishWrite(output) }
        catch (error: Throwable) { journal.failWrite(output); throw error }
    }
}
