package com.winlator.cmod.steam

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.container.Shortcut
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

object SteamGames {
    private val revision = mutableIntStateOf(0)
    val version get() = revision.intValue
    @JvmStatic fun displayName(shortcut: Shortcut): String = cleanTitle(shortcut.name, shortcut.getExtra("steamAppId"))
    fun cleanTitle(title: String, id: String): String = if (id.toIntOrNull() != null) title.removeSuffix(" [$id]") else title
    @JvmStatic fun launchTitle(context: Context, path: String?, title: String): String = runCatching {
        val lines = File(path ?: return title).readLines()
        val id = lines.firstOrNull { it.startsWith("steamAppId=") }?.substringAfter('=') ?: return title
        cleanTitle(title, id)
    }.getOrDefault(title)
    private data class CachedShortcut(val shortcut: Shortcut, val modified: Long, val length: Long, val containerModified: Long)
    private val shortcutCache = mutableMapOf<String, CachedShortcut>()
    private val shortcutLocations = mutableMapOf<String, Pair<Int, File>>()
    @Synchronized fun changed() { shortcutCache.clear(); revision.intValue++ }
    fun info(context: Context, id: Int) = JSONObject(File(context.filesDir, "steam-library/$id.json").readText())
    fun directory(context: Context, id: Int): File = SteamStorage.directory(context, info(context, id))

    data class InstalledDepot(
        val id: Int,
        val manifest: ULong,
        val size: Long,
        val appId: Int,
        val branch: String,
        val dlcAppId: Int = 0,
    )
    data class InstalledLaunch(val branch: String, val language: String, val buildId: String, val depots: List<InstalledDepot>)

    /** Read the completed installation, never the pending branch/language preferences. */
    fun installedLaunch(info: JSONObject): InstalledLaunch {
        val recorded = info.optJSONObject("ludashiInstallDepotManifests")
        val primaryAppId = info.optInt("appid")
        val branch = info.optString("ludashiInstallBranch").takeIf { it.isNotBlank() }
            ?: recorded?.keys()?.asSequence()?.mapNotNull { recorded.optJSONObject(it) }
                ?.firstOrNull { it.optInt("dlcAppId", it.optInt("dlcappid")) == 0 &&
                    (it.optInt("appId", it.optInt("depotfromapp")) == 0 || it.optInt("appId", it.optInt("depotfromapp")) == primaryAppId) }
                ?.optString("branch")?.takeIf { it.isNotBlank() }
            ?: "public"
        val language = info.optString("ludashiInstallLanguage").ifBlank { "english" }
        val metadata = info.optJSONObject("depots")
        val buildId = (info.optString("ludashiInstallBuildId").takeIf { it.isNotBlank() }
            ?: metadata?.optJSONObject("branches")?.optJSONObject(branch)?.optString("buildid"))
            ?.toULongOrNull()?.toString() ?: "0"
        val depots = if (recorded != null) recorded.keys().asSequence().map { key ->
            val id = requireNotNull(key.toIntOrNull()?.takeIf { it > 0 })
            val entry = recorded.opt(key)
            val manifest = requireNotNull((if (entry is JSONObject) entry.optString("manifest") else entry?.toString())?.toULongOrNull())
            require(manifest != 0uL)
            val depot = metadata?.optJSONObject(key)
            val manifests = depot?.optJSONObject("manifests")
            val installed = manifests?.keys()?.asSequence()?.mapNotNull { manifests.optJSONObject(it) }
                ?.firstOrNull { it.optString("gid").toULongOrNull() == manifest }
            val size = (entry as? JSONObject)?.optLong("size", installed?.optLong("size") ?: 0)
                ?: installed?.optLong("size") ?: 0
            val installedEntry = entry as? JSONObject
            val depotAppId = installedEntry?.let { it.optInt("appId", it.optInt("depotfromapp")) }
                ?.takeIf { it > 0 }
                ?: depot?.optInt("depotfromapp")?.takeIf { it > 0 }
                ?: info.optInt("appid")
            val depotBranch = installedEntry?.optString("branch")?.takeIf { it.isNotBlank() } ?: branch
            val dlcAppId = installedEntry?.let { it.optInt("dlcAppId", it.optInt("dlcappid")) }
                ?: depot?.optInt("dlcappid") ?: 0
            require(depotAppId > 0)
            InstalledDepot(id, manifest, size.coerceAtLeast(0), depotAppId, depotBranch, dlcAppId.coerceAtLeast(0))
        }.sortedBy { it.id }.toList() else {
            // Old records contain the original appinfo snapshot and only downloaded base depots.
            SteamCatalog.depots(info, branch, language).map {
                InstalledDepot(it.id, it.manifest.toULong(), it.size.coerceAtLeast(0),
                    it.appId.takeIf { appId -> appId > 0 } ?: info.optInt("appid"), it.branch, it.dlcAppId)
            }
        }
        require(depots.isNotEmpty())
        return InstalledLaunch(branch, language, buildId, depots)
    }

    internal fun shortcutFile(container: Container, id: Int, name: String): File {
        container.desktopDir.mkdirs()
        container.desktopDir.listFiles()?.firstOrNull {
            it.extension == "desktop" && SteamShortcut.appId(Shortcut(container, it)) == id
        }?.let { return it }
        var file = File(container.desktopDir, "$name.desktop")
        var suffix = 0
        while (file.exists()) {
            suffix++
            file = File(container.desktopDir, "$name [$id]${if (suffix == 1) "" else " ($suffix)"}.desktop")
        }
        return file
    }
    @Synchronized fun shortcut(context: Context, id: Int): Shortcut? {
        revision.intValue
        val key = "${context.filesDir.path}:$id"
        val preferred = context.getSharedPreferences("steam-settings", 0).getInt("steam-container-$id", -1)
        val cached = shortcutCache[key]
        if (cached != null && (preferred < 0 || cached.shortcut.container.id == preferred)) {
            val file = cached.shortcut.file
            if (file.isFile && file.lastModified() == cached.modified && file.length() == cached.length && cached.shortcut.container.configFile.lastModified() == cached.containerModified) return cached.shortcut
        }
        val containers = ContainerManager(context).containers.sortedBy { if (it.id == preferred) 0 else 1 }
        for (container in containers) {
            val known = shortcutLocations[key]?.takeIf { it.first == container.id && it.second.isFile }?.second
            val candidates = (listOfNotNull(known) + container.desktopDir.listFiles().orEmpty().filter { it.extension == "desktop" }).distinct()
            val shortcut = candidates.firstNotNullOfOrNull { file ->
                val hasId = runCatching { file.useLines { lines -> lines.any { it.trim() == "steamAppId=$id" } } }.getOrDefault(false)
                if (hasId) Shortcut(container, file).takeIf { SteamShortcut.appId(it) == id } else null
            } ?: continue
            val match = shortcut.file
            shortcutLocations[key] = container.id to match
            shortcutCache[key] = CachedShortcut(shortcut, match.lastModified(), match.length(), container.configFile.lastModified())
            return shortcut
        }
        shortcutCache.remove(key); shortcutLocations.remove(key)
        return null
    }
    fun configured(context: Context, id: Int) = shortcut(context, id)?.getExtra("steamConfigured") == "1"
    fun draft(context: Context, id: Int, container: com.winlator.cmod.container.Container): Shortcut {
        container.desktopDir.mkdirs()
        val name = info(context, id).optJSONObject("common")?.optString("name").orEmpty()
            .replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(100).ifBlank { "Steam" }
        val file = shortcutFile(container, id, name)
        if (!file.exists()) file.writeText("[Desktop Entry]\nName=Steam-$id\nExec=wine C:\\\\unconfigured.exe\nType=Application\n\n[Extra Data]\nsteamAppId=$id\nsteamConfigured=0\n")
        return Shortcut(container, file)
    }
    fun uninstall(context: Context, id: Int) {
        SteamSession.requireInstallationTaskIdle(context, id)
        check(!SteamSession.gameActive && !SteamSession.downloading) { "Close Steam games and pause downloads before uninstalling" }
        check(!SteamInstallMove.busy && !SteamNativeCloud.busy && !SteamWorkshop.busy) {
            context.getString(com.winlator.cmod.R.string.steam_launch_connect_content_busy)
        }
        val shortcuts = ContainerManager(context).loadShortcuts().filter { SteamShortcut.appId(it) == id }
        val locked = mutableListOf<Int>()
        try {
            for (container in shortcuts.map { it.container }.distinctBy { it.id }) {
                check(com.winlator.cmod.core.ContainerSessionGate.edit(container.id)) { "Exit the container before uninstalling" }
                locked.add(container.id)
            }
            val dir = directory(context, id)
            val shared = File(context.filesDir, "steam-library").listFiles().orEmpty().any { file ->
                val otherId = file.nameWithoutExtension.toIntOrNull()
                otherId != null && otherId != id && file.extension == "json" && runCatching { directory(context, otherId) == dir }.getOrDefault(false)
            }
            check(!shared) { "Another installed Steam game shares this directory; uninstall the shared installation manually" }
            val root = SteamStorage.installationRoot(context, info(context, id)).toPath()
            check(dir.toPath().startsWith(root) && dir.toPath() != root) { "Invalid Steam installation directory" }
            if (dir.exists()) Files.walk(dir.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
            check(File(context.filesDir, "steam-library/$id.json").delete()) { "Could not remove Steam installation record" }
            context.getSharedPreferences("steam-settings", 0).edit().remove("pending-root-$id").apply()
            shortcuts.forEach { check(it.file.delete()) { "Could not remove game shortcut" } }
        } finally { locked.forEach { com.winlator.cmod.core.ContainerSessionGate.edited(it) } }
    }
}
