package com.winlator.cmod.steam

import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import com.winlator.cmod.core.TarCompressorUtils
import com.winlator.cmod.feature.stores.steam.ludashisteam.CaBundleExtractor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Optional Goldberg regular mode. Never modifies an original without keeping a backup. */
object SteamGoldberg {
    private fun root(context: Context) = File(context.filesDir, "steam-components/goldberg")
    private const val downloadUrl = "https://github.com/Other-backup/winlator-imagefs-v2/releases/download/ludashi-goldberg-v1/goldberg.tzst"
    private const val expectedSha256 = "5b4cefb163cec0388411d13277a1ebf3bedeee462436e78717ce31fafdfdbb66"
    private const val INVENTORY_LIMIT = 4 * 1024 * 1024
    private const val INVENTORY_TTL = 24 * 60 * 60 * 1000L
    private val inventoryAttempts = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    @JvmOverloads @Synchronized fun ensureInstalled(context: Context, progress: ((String, Long, Long) -> Unit)? = null) {
        if (File(root(context), "regular/x64/steam_api64.dll").isFile &&
            File(root(context), "regular/x86/steam_api.dll").isFile) return
        val archive = File(context.cacheDir, "goldberg-download.tzst")
        try {
            val connection = URL(downloadUrl).openConnection().apply {
                connectTimeout = 15000
                readTimeout = 60000
            }
            val expected = connection.contentLengthLong
            var received = 0L
            progress?.invoke("download", 0L, expected)
            connection.getInputStream().use { input ->
                archive.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        received += count
                        progress?.invoke("download", received, expected)
                    }
                }
            }
            progress?.invoke("verify", 0L, 0L)
            val digest = MessageDigest.getInstance("SHA-256")
            archive.inputStream().use { input ->
                val bytes = ByteArray(65536)
                while (true) {
                    val count = input.read(bytes)
                    if (count == -1) break
                    digest.update(bytes, 0, count)
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                .equals(expectedSha256, true)) { "The downloaded Goldberg component failed integrity verification." }
            root(context).mkdirs()
            progress?.invoke("extract", 0L, 0L)
            check(TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, archive, root(context), null)) {
                "Goldberg extraction failed."
            }
            check(File(root(context), "regular/x64/steam_api64.dll").isFile &&
                File(root(context), "regular/x86/steam_api.dll").isFile) {
                "Goldberg files are incomplete."
            }
        } catch (error: java.io.IOException) {
            throw IllegalStateException("Unable to download Goldberg from Other-backup. Check your connection and retry.", error)
        } finally {
            archive.delete()
        }
    }
    private val dllIndex = java.util.concurrent.ConcurrentHashMap<String, List<File>>()
    fun invalidate(game: File) { dllIndex.remove(game.canonicalPath) }
    private fun apiDlls(game: File): List<File> {
        val root = game.canonicalFile
        return dllIndex.getOrPut(root.path) {
            root.walkTopDown().onEnter { it.canonicalFile.toPath().startsWith(root.toPath()) }
                .filter { it.isFile && it.canonicalFile.toPath().startsWith(root.toPath()) }
                .map { if (it.name.endsWith(".ludashi-original")) File(it.parentFile, it.name.removeSuffix(".ludashi-original")) else it }
                .filter { it.name.lowercase() in setOf("steam_api.dll", "steam_api64.dll") }.distinctBy { it.path }.toList()
        }
    }
    fun settingsDirectories(game: File) = apiDlls(game).map { File(it.parentFile, "steam_settings") }.distinct()
    fun restore(game: File) {
        apiDlls(game).forEach { target ->
            File(target.parentFile, target.name + ".ludashi-original").takeIf { it.isFile }?.copyTo(target, true)
        }
    }
    @JvmOverloads fun prepare(context: Context, game: File, id: Int, progress: ((String, Long, Long) -> Unit)? = null) {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Prepare Steam games on a worker thread" }
        val dlls = apiDlls(game).filter { it.isFile }
        check(dlls.isNotEmpty()) { "No Steam API DLL found for regular Goldberg mode. Use SteamLudashi or Raw for this game." }
        ensureInstalled(context, progress)
        progress?.invoke("prepare", 0L, 0L)
        dlls.forEach { dll ->
            val backup = File(dll.parentFile, dll.name + ".ludashi-original")
            if (!backup.exists()) dll.copyTo(backup)
            val arch = if (dll.name.equals("steam_api64.dll", true)) "x64" else "x86"
            File(root(context), "regular/$arch/${dll.name.lowercase()}").copyTo(dll, true)
            File(dll.parentFile, "steam_appid.txt").writeText(id.toString())
        }
        prepareInventory(context, game, id)
    }

    /** Archive properties must be strings for Goldberg; definitions never grant owned items. */
    internal fun inventoryItems(archive: String): String {
        require(archive.length <= INVENTORY_LIMIT && archive.toByteArray(Charsets.UTF_8).size <= INVENTORY_LIMIT)
        val definitions = JSONArray(archive)
        require(definitions.length() <= 10000)
        val items = JSONObject()
        for (index in 0 until definitions.length()) {
            val definition = definitions.optJSONObject(index) ?: continue
            val id = definition.opt("itemdefid")?.toString()?.trim()?.takeIf { it.toLongOrNull()?.let { value -> value > 0 } == true } ?: continue
            require(definition.length() <= 128)
            val properties = JSONObject()
            definition.keys().forEach { key -> if (key != "itemdefid") properties.put(key, definition.opt(key)?.toString() ?: "") }
            items.put(id, properties)
        }
        return items.toString().also { require(it.toByteArray(Charsets.UTF_8).size <= INVENTORY_LIMIT) }
    }

    /** Fetch only on the existing signed-in app transport, before its game handoff. */
    fun prepareInventory(context: Context, game: File, id: Int) {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        try {
            val cacheDirectory = File(root(context), "inventory")
            val cache = File(cacheDirectory, "$id.json")
            var items = readInventory(cache)
            val now = System.currentTimeMillis()
            val fresh = items != null && now - cache.lastModified() in 0 until INVENTORY_TTL
            val retry = inventoryAttempts[id]?.let { now - it !in 0 until 15 * 60 * 1000L } ?: true
            val session = SteamSession.session
            @Suppress("DEPRECATION")
            val online = (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.activeNetworkInfo?.isConnected == true
            if (!fresh && retry && session != null && online && SteamSession.signedIn && !SteamSession.gameActive && !SteamSession.downloading) {
                inventoryAttempts[id] = now
                if (inventoryAttempts.size > 64) inventoryAttempts.entries.minByOrNull { it.value }?.let { inventoryAttempts.remove(it.key, it.value) }
                val result = AtomicReference<String?>(null)
                val finished = CountDownLatch(1)
                val account = SteamCredentials.load(context)?.optLong("id") ?: 0L
                SteamSession.work {
                    try {
                        if (SteamSession.session === session && SteamSession.signedIn && !SteamSession.gameActive && !SteamSession.downloading &&
                            account > 0 && SteamCredentials.load(context)?.optLong("id") == account) {
                            val archive = session.getItemDefArchive(id, CaBundleExtractor.ensureBundle(context))
                            if (SteamSession.session === session && SteamSession.signedIn && !SteamSession.gameActive &&
                                SteamCredentials.load(context)?.optLong("id") == account && archive != null) result.set(inventoryItems(archive))
                        }
                    } catch (error: Exception) { android.util.Log.w("SteamGoldberg", "Inventory definitions unavailable", error) }
                    catch (error: LinkageError) { android.util.Log.w("SteamGoldberg", "Inventory native method unavailable", error) }
                    finally { finished.countDown() }
                }
                // Native has separate 30s CM and 30s HTTPS budgets. Timed-out work
                // never writes a game directory or a cache after this caller leaves.
                if (finished.await(65, TimeUnit.SECONDS)) result.get()?.let { generated ->
                    items = generated
                    check(cacheDirectory.mkdirs() || cacheDirectory.isDirectory)
                    atomicText(cache, generated)
                    cacheDirectory.listFiles().orEmpty().filter { it.extension == "json" && it.nameWithoutExtension.toIntOrNull() != null }
                        .sortedByDescending { it.lastModified() }.drop(32).forEach { it.delete() }
                }
            }
            val definitions = items ?: return
            settingsDirectories(game).forEach { directory ->
                require(directory.canonicalFile.toPath().startsWith(game.canonicalFile.toPath()))
                check(directory.mkdirs() || directory.isDirectory)
                atomicText(File(directory, "items.json"), definitions)
                // Keep an existing user's emulator inventory instead of resetting it.
                val defaults = File(directory, "default_items.json")
                if (!defaults.exists()) atomicText(defaults, "{}")
            }
        } catch (error: InterruptedException) { Thread.currentThread().interrupt() }
        catch (error: Exception) { android.util.Log.w("SteamGoldberg", "Inventory setup skipped", error) }
        catch (error: LinkageError) { android.util.Log.w("SteamGoldberg", "Inventory setup unavailable", error) }
    }

    private fun readInventory(file: File): String? = runCatching {
        if (!file.isFile || file.length() > INVENTORY_LIMIT) return null
        file.readText().also { JSONObject(it) }
    }.getOrNull()

    private fun atomicText(file: File, text: String) {
        if (file.isFile && file.length() <= INVENTORY_LIMIT && file.readText() == text) return
        val temporary = File.createTempFile(".inventory-", ".tmp", file.parentFile)
        try {
            temporary.writeText(text, Charsets.UTF_8)
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }
}
