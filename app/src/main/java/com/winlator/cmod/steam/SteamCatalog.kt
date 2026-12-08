package com.winlator.cmod.steam

import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.util.Locale

/** Windows depot selection. Metadata and access to a depot are separate checks. */
object SteamCatalog {
    fun desktopExecPath(path: String): String = path.replace("\\", "\\\\\\\\")

    /** appId is the app used for depot keys/request codes, including depotfromapp. */
    data class Depot(
        val id: Int,
        val manifest: Long,
        val size: Long = 0,
        val appId: Int = 0,
        val dlcAppId: Int = 0,
        val branch: String = "public",
    )

    fun passwordRequired(info: JSONObject, branch: String): Boolean {
        val entry = info.optJSONObject("depots")?.optJSONObject("branches")?.optJSONObject(branch)
        return branch != "public" && (entry?.optString("pwdrequired").isTrue() || entry?.optString("passwordrequired").isTrue())
    }

    private fun String?.isTrue() = this == "1" || this.equals("true", true)

    internal fun availableBranches(defined: Set<String>): List<String> =
        (listOf("public") + defined.filter { it != "public" }.sorted()).distinct()

    internal fun windowsOsAllowed(osList: String): Boolean =
        osList.isBlank() || osList.split(',').any { it.trim().equals("windows", true) }

    internal fun depotLanguageAllowed(depotLanguage: String, selectedLanguage: String): Boolean =
        depotLanguage.isBlank() || depotLanguage.equals(selectedLanguage, true)

    internal fun selectedDlcAllowed(dlcAppId: Int, selected: Set<Int>, owned: Set<Int>): Boolean =
        dlcAppId == 0 || (dlcAppId in selected && dlcAppId in owned)

    internal fun depotSourceAppId(depotFromApp: Int, ownerAppId: Int): Int = depotFromApp.takeIf { it > 0 } ?: ownerAppId

    fun branches(info: JSONObject): List<String> {
        val depots = info.optJSONObject("depots") ?: return listOf("public")
        val entries = depots.optJSONObject("branches") ?: JSONObject()
        val defined = entries.keys().asSequence().filter { entries.optJSONObject(it) != null }.toSet()
        // A declared branch can use public/shared depot manifests exclusively.
        return availableBranches(defined)
    }

    fun languages(info: JSONObject): List<String> {
        val depots = info.optJSONObject("depots") ?: return listOf("english")
        val names = depots.keys().asSequence().mapNotNull { key ->
            if (key.toIntOrNull() == null) return@mapNotNull null
            val depot = depots.optJSONObject(key) ?: return@mapNotNull null
            val config = depot.optJSONObject("config") ?: return@mapNotNull null
            if (!windows(config)) return@mapNotNull null
            config.optString("language").lowercase(Locale.ROOT).takeIf { it.isNotBlank() }
        }.toList()
        val supported = info.optJSONObject("common")?.optJSONObject("supported_languages") ?: JSONObject()
        val declared = supported.keys().asSequence().filter { language ->
            supported.optJSONObject(language)?.let { it.optString("supported").isTrue() } == true
        }.toList()
        return (listOf("english") + (names + declared).filter { it != "english" }.sorted()).distinct()
    }

    fun depots(info: JSONObject, branch: String = "public", language: String = "english"): List<Depot> =
        selectDepots(info, info.optInt("appid"), branch, language).also {
            require(it.isNotEmpty()) { "No Windows depots for the selected version and language" }
        }

    /** Pure resolver, also used for owned DLC and shared depots by SteamInstallOptions. */
    fun selectDepots(
        info: JSONObject,
        appId: Int,
        branch: String = "public",
        language: String = "english",
        selectedDlc: Set<Int> = emptySet(),
        ownedDlc: Set<Int> = emptySet(),
        appInfo: (Int) -> JSONObject = { error("Shared Steam depot metadata is unavailable") },
        betaKey: (Int, String) -> String? = { _, _ -> null },
        validateLanguage: Boolean = true,
    ): List<Depot> {
        val all = info.optJSONObject("depots") ?: error("No depot metadata")
        require(branch in branches(info)) { "Selected Steam version is unavailable" }
        require(!validateLanguage || language in languages(info)) { "Selected Steam language is unavailable" }
        require(selectedDlc.all { it in ownedDlc }) { "Selected Steam DLC is not owned by this account" }
        return all.keys().asSequence().mapNotNull { key ->
            val id = key.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val depot = all.optJSONObject(key) ?: return@mapNotNull null
            val config = depot.optJSONObject("config") ?: JSONObject()
            if (!matches(config, language)) return@mapNotNull null
            val dlcId = depot.optInt("dlcappid")
            if (!selectedDlcAllowed(dlcId, selectedDlc, ownedDlc)) return@mapNotNull null
            resolveDepot(id, depot, appId, branch, language, dlcId, appInfo, betaKey, mutableSetOf(appId))
        }.sortedBy { it.id }.toList()
    }

    private fun windows(config: JSONObject): Boolean = windowsOsAllowed(config.optString("oslist"))

    private fun matches(config: JSONObject, language: String): Boolean = windows(config) &&
        depotLanguageAllowed(config.optString("language"), language)

    private fun resolveDepot(
        id: Int, depot: JSONObject, appId: Int, branch: String, language: String, dlcId: Int,
        appInfo: (Int) -> JSONObject, betaKey: (Int, String) -> String?, visited: MutableSet<Int>,
    ): Depot? {
        if (!matches(depot.optJSONObject("config") ?: JSONObject(), language)) return null
        val sourceId = depotSourceAppId(depot.optInt("depotfromapp"), appId)
        val manifests = depot.optJSONObject("manifests")
        val encrypted = depot.optJSONObject("encryptedmanifests")
        // An encrypted selected manifest must be unlocked; never silently substitute public.
        for (name in listOf(branch, "public").distinct()) {
            val raw = manifests?.opt(name)
            if (raw != null && raw != JSONObject.NULL) {
                val gid = (if (raw is JSONObject) raw.optString("gid") else raw.toString()).toULongOrNull()
                require(gid != null && gid != 0uL) { "Invalid Steam manifest for depot $id" }
                return Depot(id, gid.toLong(), if (raw is JSONObject) raw.optLong("size").coerceAtLeast(0) else 0, sourceId, dlcId, name)
            }
            val secret = encrypted?.opt(name)
            if (secret != null && secret != JSONObject.NULL) {
                val key = betaKey(appId, name) ?: error("Unlock the selected Steam beta first")
                val gid = if (secret is JSONObject) secret.optString("gid") else secret.toString()
                return Depot(id, decryptManifest(gid, key), if (secret is JSONObject) secret.optLong("size").coerceAtLeast(0) else 0, sourceId, dlcId, name)
            }
        }
        if (sourceId == appId) return null
        check(visited.add(sourceId)) { "Cyclic Steam shared depot reference" }
        val sourceDepot = appInfo(sourceId).optJSONObject("depots")?.optJSONObject(id.toString())
            ?: error("Shared Steam depot $id is unavailable")
        return resolveDepot(id, sourceDepot, sourceId, branch, language, dlcId, appInfo, betaKey, visited)
    }

    fun decryptManifest(encryptedGid: String, betaKey: String): Long {
        require(betaKey.matches(Regex("[0-9a-fA-F]{64}"))) { "Invalid Steam beta key" }
        require(encryptedGid.isNotEmpty() && encryptedGid.length % 32 == 0 && encryptedGid.matches(Regex("[0-9a-fA-F]+"))) { "Invalid encrypted Steam manifest" }
        fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(bytes(betaKey), "AES"))
        val plain = cipher.doFinal(bytes(encryptedGid))
        require(plain.size == 8) { "Invalid Steam beta manifest size" }
        return ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN).long.also { require(it != 0L) { "Invalid Steam beta manifest" } }
    }
    fun installName(info: JSONObject): String {
        val name = info.getJSONObject("config").getString("installdir")
        require(name.isNotBlank() && name != "." && name != ".." && name.none { it in "/\\\r\n\"" }) { "Invalid install directory" }
        return name
    }
    fun executables(info: JSONObject, dir: File): List<String> {
        val launch = info.optJSONObject("config")?.optJSONObject("launch") ?: return emptyList()
        return launch.keys().asSequence().mapNotNull { key ->
            val entry = launch.optJSONObject(key) ?: return@mapNotNull null
            val os = entry.optJSONObject("config")?.optString("oslist").orEmpty()
            if (os.isNotEmpty() && "windows" !in os.split(',')) return@mapNotNull null
            val exe = entry.optString("executable").replace('\\', '/')
            val candidate = File(dir, exe).canonicalFile
            if (exe.isEmpty() || !candidate.toPath().startsWith(dir.canonicalFile.toPath()) || !candidate.isFile || !exe.endsWith(".exe", true)) null else exe
        }.distinct().toList()
    }
}
