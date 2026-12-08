package com.winlator.cmod.steam

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Persisted intent for the next install/update; recorded installed options stay in appinfo. */
object SteamInstallOptions {
    data class Selection(val branch: String, val language: String, val dlc: Set<Int>)

    private fun prefs(context: Context) = context.getSharedPreferences("steam-settings", 0)
    private fun account(context: Context) = SteamCredentials.load(context)?.optLong("id") ?: 0L
    private fun dlcKey(context: Context, id: Int) = "install-dlc-${account(context)}-$id"
    private fun betaKeyName(context: Context, id: Int, branch: String) = "install-beta-key-${account(context)}-$id-$branch"
    private fun editable(id: Int) = check(!SteamSession.gameActive && SteamSession.downloadQueueSnapshot().none { it.id == id }) {
        "Cancel the existing task for this game and close games before changing install options"
    }
    private fun installedInfo(context: Context, id: Int): JSONObject? = runCatching {
        JSONObject(java.io.File(context.filesDir, "steam-library/$id.json").readText())
    }.getOrNull()

    fun branch(context: Context, id: Int): String = prefs(context).getString("install-branch-$id", null)
        ?: installedInfo(context, id)?.optString("ludashiInstallBranch")?.takeIf { it.isNotBlank() } ?: "public"
    fun language(context: Context, id: Int): String = prefs(context).getString("install-language-$id", null)
        ?: installedInfo(context, id)?.optString("ludashiInstallLanguage")?.takeIf { it.isNotBlank() } ?: "english"
    fun selectedDlc(context: Context, id: Int): Set<Int> = prefs(context).getStringSet(dlcKey(context, id), null)
        ?.mapNotNull { it.toIntOrNull()?.takeIf { value -> value > 0 } }?.toSet()
        ?: installedInfo(context, id)?.let(::recordedDlc).orEmpty()
    fun selection(context: Context, id: Int) = Selection(branch(context, id), language(context, id), selectedDlc(context, id))

    fun setBranch(context: Context, id: Int, value: String) {
        editable(id)
        require(id > 0 && value.isNotBlank())
        prefs(context).edit().putString("install-branch-$id", value).apply()
    }
    fun setLanguage(context: Context, id: Int, value: String) {
        editable(id)
        require(id > 0 && value.isNotBlank())
        prefs(context).edit().putString("install-language-$id", value).apply()
    }
    fun setSelectedDlc(context: Context, id: Int, values: Set<Int>) {
        editable(id)
        require(id > 0 && values.all { it > 0 })
        prefs(context).edit().putStringSet(dlcKey(context, id), values.map { it.toString() }.toSet()).apply()
    }

    fun betaKey(context: Context, id: Int, branch: String): String? = prefs(context).getString(betaKeyName(context, id, branch), null)
    /** Save the server-issued branch key, never the entered password. */
    fun saveBetaKey(context: Context, id: Int, branch: String, key: String) {
        editable(id)
        require(key.matches(Regex("[0-9a-fA-F]{64}"))) { "Invalid Steam beta key" }
        prefs(context).edit().putString(betaKeyName(context, id, branch), key).apply()
    }

    /** Blocking CM password check; never treats an arbitrary password as a branch key. */
    fun unlockBeta(context: Context, id: Int, branch: String, password: String) {
        editable(id)
        val session = SteamSession.session ?: error("Connect Steam before unlocking a beta")
        val owner = account(context)
        check(SteamSession.signedIn && owner > 0) { "Connect Steam before unlocking a beta" }
        val response = session.checkAppBetaPassword(id, password) ?: error("Steam beta password check timed out")
        val json = JSONObject(response)
        check(json.optInt("eresult") == 1) { "Steam rejected the beta password" }
        val key = json.optJSONObject("betas")?.optString(branch).orEmpty()
        check(key.matches(Regex("[0-9a-fA-F]{64}"))) { "The password does not unlock the selected beta" }
        check(SteamSession.session === session && SteamSession.signedIn && account(context) == owner) { "Steam account changed while unlocking a beta" }
        saveBetaKey(context, id, branch, key)
        setBranch(context, id, branch)
    }

    fun recordedDlc(info: JSONObject): Set<Int> {
        val array = info.optJSONArray("ludashiInstallDlc") ?: info.optJSONArray("ludashiInstallSelectedDlcDepots") ?: return emptySet()
        return (0 until array.length()).mapNotNull { array.optInt(it).takeIf { value -> value > 0 } }.toSet()
    }

    fun changed(selection: Selection, installedInfo: JSONObject): Boolean =
        selection.branch != installedInfo.optString("ludashiInstallBranch", "public") ||
            selection.language != installedInfo.optString("ludashiInstallLanguage", "english") ||
            selection.dlc != recordedDlc(installedInfo)

    /** Agent3 records this snapshot only after all selected depot groups complete. */
    fun record(info: JSONObject, selectedDlc: Set<Int>): JSONObject =
        info.put("ludashiInstallDlc", JSONArray(selectedDlc.sorted()))

    /**
     * Blocking download contract. Recheck current licenses, resolve DLC and depotfromapp,
     * then group by Depot.appId AND Depot.branch for downloadApp. Denied depots are errors.
     */
    fun depots(context: Context, id: Int, info: JSONObject, branch: String, language: String): List<SteamCatalog.Depot> =
        depots(context, id, info, branch, language, selectedDlc(context, id))

    fun depots(context: Context, id: Int, info: JSONObject, branch: String, language: String, requestedDlc: Set<Int>): List<SteamCatalog.Depot> {
        val session = SteamSession.session ?: error("Connect Steam before installing")
        check(SteamSession.signedIn && !SteamSession.gameActive) { "Connect Steam before installing" }
        if (SteamCatalog.passwordRequired(info, branch)) check(betaKey(context, id, branch) != null) { "Unlock the selected Steam beta first" }
        val selection = requestedDlc.toSet()
        val declaredDlc = if (selection.isEmpty()) emptySet() else SteamDlc.ids(info, runCatching { SteamStoreMetadata.fetch(id) }.getOrDefault(JSONObject()))
        check(selection.all { it in declaredDlc }) { "Selected DLC is not listed for this game" }
        val cache = mutableMapOf(id to info)
        val library = JSONObject(session.getLibrarySnapshotJson())
        val apps = library.optJSONArray("owned_apps") ?: JSONArray()
        val tokens = (0 until apps.length()).mapNotNull { index ->
            val app = apps.optJSONObject(index) ?: return@mapNotNull null
            app.optInt("id") to (app.optString("access_token").toULongOrNull()?.toLong() ?: 0L)
        }.toMap()
        fun metadata(appId: Int): JSONObject = cache.getOrPut(appId) {
            val raw = session.getPicsAppInfo(appId, tokens[appId] ?: 0L) ?: error("Steam metadata is unavailable for app $appId")
            JSONObject(raw).getJSONObject("appinfo")
        }
        val owned = if (selection.isEmpty()) emptySet() else {
            val licenses = session.getLicenseList()?.let(::JSONArray) ?: error("Steam licenses are unavailable")
            selection.filter { SteamDlc.ownership(it, library, licenses, !SteamSession.libraryLoading) == SteamDlc.Ownership.OWNED }.toSet()
        }
        check(selection.all { it in owned }) { "Selected DLC ownership is unconfirmed; refresh DLC licenses" }
        val key: (Int, String) -> String? = { appId, version -> betaKey(context, appId, version) }
        val base = SteamCatalog.selectDepots(info, id, branch, language, selection, owned, ::metadata, key)
        val extra = selection.sorted().flatMap { dlcId ->
            val dlc = metadata(dlcId)
            check(SteamDlc.belongsTo(id, info, dlcId, dlc, declaredDlc)) { "The selected DLC does not belong to this game" }
            if (dlc.optJSONObject("depots") == null) emptyList() else {
                // DLC may publish only public while the parent is on beta. Its neutral
                // content also works with any language of the parent game.
                val dlcBranch = branch.takeIf { it in SteamCatalog.branches(dlc) } ?: "public"
                val dlcLanguage = language.takeIf { it in SteamCatalog.languages(dlc) } ?: "english"
                SteamCatalog.selectDepots(dlc, dlcId, dlcBranch, dlcLanguage, setOf(dlcId), owned, ::metadata, key, validateLanguage = false).map { it.copy(dlcAppId = dlcId) }
            }
        }
        check(SteamSession.session === session && SteamSession.signedIn && !SteamSession.gameActive) { "Steam account changed while selecting depots" }
        val result = (base + extra).groupBy { it.id }.map { (_, copies) ->
            // Parent-specific manifests win over a DLC's public-only duplicate.
            copies.first()
        }.sortedBy { it.id }
        check(result.isNotEmpty()) { "No Windows depots for the selected version and language" }
        return result
    }
}
