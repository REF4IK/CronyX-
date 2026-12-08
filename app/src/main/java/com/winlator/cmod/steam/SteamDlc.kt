package com.winlator.cmod.steam

import com.winlator.cmod.feature.stores.steam.ludashisteam.LudashiSteamSession
import org.json.JSONArray
import org.json.JSONObject

/** Only a current license containing the app proves DLC ownership. PICS alone does not. */
object SteamDlc {
    enum class Ownership { OWNED, NOT_OWNED, UNKNOWN }
    data class Entry(val id: Int, val name: String, val ownership: Ownership)

    // ELicenseFlags: failed renewal, pending/expired/cancelled, fraud lock,
    // not activated, pending refund, cancelled by partner. Borrowed licenses remain valid.
    private const val INVALID_FLAGS = 0x2 or 0x4 or 0x8 or 0x10 or 0x20 or 0x400 or 0x800 or 0x2000 or 0x40000

    internal fun ownershipFromPackages(
        appId: Int,
        packagesByApp: Map<Int, Set<Int>>,
        licensedPackages: Set<Int>,
        ready: Boolean,
    ): Ownership = when {
        packagesByApp[appId]?.any { it in licensedPackages } == true -> Ownership.OWNED
        ready -> Ownership.NOT_OWNED
        else -> Ownership.UNKNOWN
    }

    internal fun validLicense(flags: Int, minuteLimit: Int, minutesUsed: Int): Boolean =
        flags and INVALID_FLAGS == 0 && (minuteLimit <= 0 || minutesUsed < minuteLimit)

    fun ownership(appId: Int, snapshot: JSONObject, licenses: JSONArray?, ready: Boolean): Ownership {
        if (licenses == null) return Ownership.UNKNOWN
        val validPackages = (0 until licenses.length()).mapNotNull { index ->
            val license = licenses.optJSONObject(index) ?: return@mapNotNull null
            if (!validLicense(license.optInt("flags"), license.optInt("minuteLimit"), license.optInt("minutesUsed"))) return@mapNotNull null
            license.optInt("packageId").takeIf { it > 0 }
        }.toSet()
        val apps = snapshot.optJSONArray("owned_apps") ?: return if (ready) Ownership.NOT_OWNED else Ownership.UNKNOWN
        val packagesByApp = mutableMapOf<Int, Set<Int>>()
        for (index in 0 until apps.length()) {
            val app = apps.optJSONObject(index) ?: continue
            val sources = app.optJSONArray("src_packages") ?: continue
            packagesByApp[app.optInt("id")] = (0 until sources.length()).mapNotNull { sources.optInt(it).takeIf { id -> id > 0 } }.toSet()
        }
        return ownershipFromPackages(appId, packagesByApp, validPackages, ready)
    }

    fun ids(info: JSONObject, store: JSONObject = JSONObject()): Set<Int> = buildSet {
        info.optJSONObject("extended")?.optString("listofdlc")?.split(',')?.forEach { it.trim().toIntOrNull()?.takeIf { id -> id > 0 }?.let(::add) }
        val depots = info.optJSONObject("depots") ?: JSONObject()
        depots.keys().forEach { key -> depots.optJSONObject(key)?.optInt("dlcappid")?.takeIf { it > 0 }?.let(::add) }
        val list = store.optJSONArray("dlc")
        if (list != null) for (index in 0 until list.length()) list.optInt(index).takeIf { it > 0 }?.let(::add)
    }

    /** Blocking; use the service worker or Dispatchers.IO. */
    fun entries(session: LudashiSteamSession, ids: Set<Int>, ready: Boolean): List<Entry> {
        check(SteamSession.session === session && SteamSession.signedIn && !SteamSession.gameActive) { "Connect Steam to check DLC ownership" }
        val licenses = session.getLicenseList()?.let(::JSONArray) ?: error("Steam licenses are unavailable")
        var snapshot = JSONObject(session.getLibrarySnapshotJson())
        val names = mutableMapOf<Int, String>()
        val apps = snapshot.optJSONArray("owned_apps")
        if (apps != null) for (index in 0 until apps.length()) {
            val app = apps.optJSONObject(index) ?: continue
            app.optString("name").takeIf { it.isNotBlank() }?.let { names[app.optInt("id")] = it }
        }
        // Fetch names in batches. Access tokens and metadata do not grant ownership here.
        ids.filter { it !in names }.chunked(50).forEach { batch ->
            val raw = session.getPicsAppProductInfo(batch, List(batch.size) { 0L })
            val metadata = raw?.let(::JSONArray) ?: return@forEach
            for (index in 0 until metadata.length()) {
                val app = metadata.optJSONObject(index) ?: continue
                app.optJSONObject("appinfo")?.optJSONObject("common")?.optString("name")
                    ?.takeIf { it.isNotBlank() }?.let { names[app.optInt("appid")] = it }
            }
        }
        check(SteamSession.session === session && SteamSession.signedIn && !SteamSession.gameActive) { "Steam account changed while checking DLC" }
        // Product-info calls may populate names, but only src_packages joined to licenses count.
        snapshot = JSONObject(session.getLibrarySnapshotJson())
        return ids.sorted().map { id -> Entry(id, names[id].orEmpty().ifBlank { "DLC $id" }, ownership(id, snapshot, licenses, ready)) }
    }

    /** Base metadata or the DLC's published parent must associate the DLC with this game. */
    fun belongsTo(baseId: Int, base: JSONObject, dlcId: Int, dlc: JSONObject, declared: Set<Int> = ids(base)): Boolean =
        dlcId in declared || dlc.optJSONObject("common")?.optInt("parent") == baseId
}
