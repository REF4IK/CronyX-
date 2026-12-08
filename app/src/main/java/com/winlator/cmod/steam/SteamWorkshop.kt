package com.winlator.cmod.steam

import android.content.Context
import com.winlator.cmod.R
import com.winlator.cmod.feature.stores.steam.ludashisteam.CaBundleExtractor
import com.winlator.cmod.feature.stores.steam.ludashisteam.LudashiDownloadListener
import com.winlator.cmod.feature.stores.steam.ludashisteam.LudashiSteamSession
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Explicit Workshop downloads. Subscription changes belong to Steam Community. */
object SteamWorkshop {
    data class Game(val appId: Int, val name: String)
    data class Item(
        val id: String,
        val appId: Int,
        val title: String,
        val fileName: String,
        val previewUrl: String,
        val size: Long,
        val manifestId: Long,
        val updated: Long,
    ) {
        val communityUrl get() = "https://steamcommunity.com/sharedfiles/filedetails/?id=$id"
        val downloadable get() = manifestId != 0L
    }
    enum class Phase { Preparing, Downloading, Verifying, Cancelling, Complete, Cancelled, Failed }
    data class Transfer(
        val appId: Int,
        val itemId: String,
        val title: String,
        val directory: String,
        val phase: Phase = Phase.Preparing,
        val done: Long = 0L,
        val total: Long = 0L,
        val error: String = "",
    ) {
        val active get() = when (phase) {
            Phase.Preparing, Phase.Downloading, Phase.Verifying, Phase.Cancelling -> true
            else -> false
        }
    }

    private class Job(val item: Item, val root: File, val owner: Any) {
        var session: LudashiSteamSession? = null
        lateinit var listener: LudashiDownloadListener
        @Volatile var cancelled = false
    }
    private val lock = Any()
    private var job: Job? = null
    private val _transfer = MutableStateFlow<Transfer?>(null)
    val transfer = _transfer.asStateFlow()
    val busy get() = _transfer.value?.active == true

    fun communityUrl(appId: Int): String = "https://steamcommunity.com/app/$appId/workshop/"

    /** Reads installation records only; no library crawl or network request. */
    fun installedGames(context: Context): List<Game> = File(context.filesDir, "steam-library").listFiles().orEmpty().mapNotNull { file ->
        val id = file.nameWithoutExtension.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        if (!file.isFile || file.extension != "json") return@mapNotNull null
        runCatching {
            val info = JSONObject(file.readText())
            if (!SteamStorage.directory(context, info).isDirectory) return@runCatching null
            Game(id, info.optJSONObject("common")?.optString("name").orEmpty().ifBlank { "Steam $id" })
        }.getOrNull()
    }.sortedBy { it.name.lowercase() }

    fun directory(context: Context, appId: Int): File {
        val prefs = context.getSharedPreferences("steam-settings", 0)
        prefs.getString("workshop-root-$appId", null)?.let { return File(it).canonicalFile }
        val info = runCatching { SteamGames.info(context, appId) }.getOrNull()
        val root = if (info != null) SteamStorage.installationRoot(context, info) else SteamStorage.root(context).canonicalFile
        val library = if (root.name.equals("common", true)) root.parentFile ?: root else root
        return File(library, "workshop/content/$appId").canonicalFile
    }

    /** The selected folder contains <publishedFileId>/ subdirectories for this app. */
    fun setDirectory(context: Context, appId: Int, selected: File?) = synchronized(lock) {
        require(appId > 0)
        check(!busy) { uiStr(R.string.steam_workshop_connect_busy) }
        val prefs = context.getSharedPreferences("steam-settings", 0)
        if (selected == null) {
            prefs.edit().remove("workshop-root-$appId").apply()
        } else {
            require(selected.isAbsolute) { uiStr(R.string.steam_workshop_connect_folder_error) }
            val root = selected.canonicalFile
            check(root.isDirectory && root.canWrite()) { uiStr(R.string.steam_workshop_connect_folder_error) }
            File.createTempFile(".steam-workshop-", ".tmp", root).let { probe ->
                try { probe.writeText("Workshop") } finally { probe.delete() }
            }
            prefs.edit().putString("workshop-root-$appId", root.path).apply()
        }
    }

    /** Blocking off the UI thread. The existing subscription response already includes item details. */
    fun subscriptions(context: Context, appId: Int): List<Item> = withSession(context) { session ->
        val raw = session.getSubscribedWorkshopItems(appId) ?: error(uiStr(R.string.steam_workshop_connect_load_error))
        parseItems(appId, raw)
    }

    internal fun parseItems(appId: Int, raw: String): List<Item> {
        val items = JSONArray(raw)
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("publishedFileId").toULongOrNull()?.takeIf { it != 0uL }?.toString() ?: return@mapNotNull null
            if (item.optInt("appId", appId) != appId) return@mapNotNull null
            Item(id, appId, item.optString("title").ifBlank { id }, item.optString("fileName"),
                item.optString("previewUrl"), item.optLong("fileSizeBytes").coerceAtLeast(0),
                item.optString("hcontentFile").toULongOrNull()?.toLong() ?: 0L, item.optLong("timeUpdated"))
        }.distinctBy { it.id }
    }

    fun installed(context: Context, item: Item, root: File): Boolean = runCatching {
        val record = JSONObject(record(context, item).readText())
        record.optString("manifest") == item.manifestId.toULong().toString() &&
            record.optString("directory") == target(root, item).path && target(root, item).isDirectory
    }.getOrDefault(false)

    /** Returns after queuing setup. Completion/progress are observable even if the panel closes. */
    fun download(context: Context, item: Item, root: File, owner: Any): Boolean {
        val current = synchronized(lock) {
            if (job != null) return false
            val reserved = Job(item, root, owner)
            job = reserved
            _transfer.value = Transfer(item.appId, item.id, item.title, File(root, item.id).path, total = item.size)
            try {
                // Publish our reservation before observing competing move/download gates.
                checkAvailable(context)
                check(!SteamSession.downloading && !LudashiSteamSession.hasActiveDownload()) { uiStr(R.string.steam_workshop_connect_busy) }
            } catch (error: Throwable) {
                finish(reserved, Phase.Failed, error.message ?: uiStr(R.string.steam_workshop_connect_busy))
                throw error
            }
            reserved
        }
        val app = context.applicationContext
        SteamSession.work {
            try {
                if (synchronized(lock) { current.cancelled }) { finish(current, Phase.Cancelled); return@work }
                checkAvailable(app)
                check(!SteamSession.downloading && !LudashiSteamSession.hasActiveDownload()) { uiStr(R.string.steam_workshop_connect_busy) }
                check(item.downloadable) { uiStr(R.string.steam_workshop_connect_community_only) }
                val session = SteamSession.session ?: error(uiStr(R.string.steam_workshop_connect_sign_in))
                val destination = target(root, item)
                check(destination.mkdirs() || destination.isDirectory) { uiStr(R.string.steam_workshop_connect_folder_error) }
                val ca = CaBundleExtractor.ensureBundle(app)
                check(ca.isNotEmpty()) { uiStr(R.string.steam_workshop_connect_download_error) }
                current.listener = object : LudashiDownloadListener {
                    override fun onProgress(depotId: Int, depotDone: Long, depotTotal: Long, depotsDone: Int, depotsTotal: Int, verifying: Boolean) {
                        synchronized(lock) {
                            if (job !== current) return
                            val previous = _transfer.value ?: return
                            _transfer.value = previous.copy(done = depotDone.coerceAtLeast(0), total = depotTotal.coerceAtLeast(0),
                                phase = if (current.cancelled) Phase.Cancelling else if (verifying) Phase.Verifying else Phase.Downloading)
                        }
                    }

                    override fun onComplete(success: Boolean, error: String, bytesWritten: Long, depotsCompleted: Int, depotsSkipped: Int) {
                        synchronized(lock) {
                            if (job !== current) return
                            try {
                                if (success && !current.cancelled && depotsCompleted + depotsSkipped > 0) {
                                    val record = record(app, item)
                                    check(record.parentFile?.mkdirs() == true || record.parentFile?.isDirectory == true)
                                    val temp = File.createTempFile("${item.id}-", ".tmp", record.parentFile)
                                    try {
                                        temp.writeText(JSONObject().put("manifest", item.manifestId.toULong().toString())
                                            .put("directory", destination.path).put("updated", item.updated).toString())
                                        Files.move(temp.toPath(), record.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                                    } finally { temp.delete() }
                                    finish(current, Phase.Complete)
                                } else finish(current, if (current.cancelled) Phase.Cancelled else Phase.Failed,
                                    if (current.cancelled) "" else uiStr(R.string.steam_workshop_connect_download_error))
                            } catch (_: Exception) {
                                finish(current, Phase.Failed, uiStr(R.string.steam_workshop_connect_record_error))
                            }
                        }
                    }
                }
                synchronized(lock) {
                    if (current.cancelled) { finish(current, Phase.Cancelled); return@work }
                    checkAvailable(app)
                    check(!SteamSession.downloading && !LudashiSteamSession.hasActiveDownload()) { uiStr(R.string.steam_workshop_connect_busy) }
                    current.session = session
                    val tier = SteamDownloadSettings.tier(app)
                    session.downloadWorkshopItem(item.appId, item.manifestId, destination.path, ca, current.listener,
                        SteamDownloadSettings.network(tier), SteamDownloadSettings.processing(tier))
                }
            } catch (error: Exception) {
                finish(current, if (current.cancelled) Phase.Cancelled else Phase.Failed,
                    error.message ?: uiStr(R.string.steam_workshop_connect_download_error))
            } catch (_: LinkageError) {
                finish(current, Phase.Failed, uiStr(R.string.steam_workshop_connect_native_error))
            }
        }
        return true
    }

    /** A UI owner can cancel only its own Workshop request, never a game download. */
    fun cancel(owner: Any): Boolean = synchronized(lock) {
        val current = job?.takeIf { it.owner === owner } ?: return@synchronized false
        current.cancelled = true
        _transfer.value = _transfer.value?.copy(phase = Phase.Cancelling)
        current.session?.cancelWorkshopDownload(current.listener)
        true
    }

    private fun finish(current: Job, phase: Phase, error: String = "") = synchronized(lock) {
        if (job === current) {
            _transfer.value = _transfer.value?.let { it.copy(phase = phase, error = error,
                done = if (phase == Phase.Complete) it.total else it.done) }
            job = null
        }
    }

    private fun target(root: File, item: Item): File {
        require(root.isAbsolute && item.id.toULongOrNull()?.let { it != 0uL } == true) { uiStr(R.string.steam_workshop_connect_folder_error) }
        val base = root.canonicalFile
        val child = File(base, item.id)
        val target = child.canonicalFile
        check(!Files.isSymbolicLink(child.toPath()) && target.parentFile == base) { uiStr(R.string.steam_workshop_connect_folder_error) }
        return target
    }

    private fun record(context: Context, item: Item) = File(context.filesDir, "steam-workshop/${item.appId}/${item.id}.json")

    private fun checkAvailable(context: Context) {
        check(SteamSettings.enabled(context) && SteamSession.signedIn && !SteamSession.gameActive) { uiStr(R.string.steam_workshop_connect_sign_in) }
        check(!SteamNativeCloud.busy && !SteamInstallMove.busy) { uiStr(R.string.steam_workshop_connect_busy) }
    }

    private fun <T> withSession(context: Context, block: (LudashiSteamSession) -> T): T {
        val result = CompletableFuture<T>()
        SteamSession.work {
            try {
                checkAvailable(context)
                val session = SteamSession.session ?: error(uiStr(R.string.steam_workshop_connect_sign_in))
                val value = block(session)
                check(SteamSession.session === session && SteamSession.signedIn) { uiStr(R.string.steam_workshop_connect_sign_in) }
                result.complete(value)
            } catch (error: Exception) { result.completeExceptionally(error) }
            catch (_: LinkageError) { result.completeExceptionally(IllegalStateException(uiStr(R.string.steam_workshop_connect_native_error))) }
        }
        return try { result.get() } catch (error: ExecutionException) { throw error.cause ?: error }
    }
}
