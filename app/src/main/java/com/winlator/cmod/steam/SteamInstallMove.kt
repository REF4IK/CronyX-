package com.winlator.cmod.steam

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.core.ContainerSessionGate
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Moves an idle installation and updates only links managed by our Steam launcher. */
object SteamInstallMove {
    @Volatile var busy = false
        private set

    @Synchronized private fun reserve() { check(!busy) { "Another Steam transfer is active" }; busy = true }

    fun move(context: Context, appId: Int, destinationRoot: File, progress: (Long, Long) -> Unit): SteamInstallTransfer.Result {
        SteamSession.requireInstallationTaskIdle(context, appId) { reserve() }
        val locked = mutableListOf<Int>()
        try {
            check(!SteamSession.gameActive && !SteamSession.downloading && !SteamNativeCloud.busy && !SteamWorkshop.busy) {
                "Close games and finish Steam transfers first"
            }
            check(SteamLaunch.modeStatus(appId)?.busy != true) { "Wait for Steam game preparation to finish" }
            val record = File(context.filesDir, "steam-library/$appId.json")
            val original = record.readText()
            val info = JSONObject(original)
            val source = SteamStorage.directory(context, info)
            val oldRoot = SteamStorage.installationRoot(context, info)
            check(source.parentFile == oldRoot && source.isDirectory && !Files.isSymbolicLink(source.toPath())) { "Invalid Steam installation directory" }
            val shared = record.parentFile?.listFiles().orEmpty().any { file ->
                file != record && file.extension == "json" && file.nameWithoutExtension.toIntOrNull() != null &&
                    runCatching { SteamStorage.directory(context, JSONObject(file.readText())) == source }.getOrDefault(false)
            }
            check(!shared) { "Another installed game shares this directory" }
            require(destinationRoot.isAbsolute) { "Choose an absolute destination folder" }
            val target = File(destinationRoot.canonicalFile, source.name)
            val links = mutableListOf<File>()
            for (container in ContainerManager(context).containers) {
                check(ContainerSessionGate.edit(container.id)) { "Close all containers before moving Steam content" }
                locked.add(container.id)
                val candidates = listOf(
                    File(container.rootDir, ".wine/drive_c/LudashiGames/$appId"),
                    File(container.rootDir, ".wine/drive_c/Program Files (x86)/Steam/steamapps/common/${SteamCatalog.installName(info)}"),
                )
                links.addAll(candidates.filter { Files.isSymbolicLink(it.toPath()) && it.canonicalFile == source })
            }
            return SteamInstallTransfer.move(source, target, progress) { destination ->
                check(record.readText() == original) { "Installation record changed during transfer" }
                val switched = mutableListOf<File>()
                try {
                    links.forEach { link ->
                        check(Files.isSymbolicLink(link.toPath()) && link.canonicalFile == source) { "Steam launch path changed during transfer" }
                        replaceLink(link, destination)
                        switched.add(link)
                    }
                    val updated = JSONObject(original).put("ludashiInstallPath", destination.canonicalPath)
                        .put("ludashiInstallRoot", destination.canonicalFile.parent)
                    val atomic = AtomicFile(record)
                    val stream = atomic.startWrite()
                    try { stream.write(updated.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
                    catch (error: Throwable) { atomic.failWrite(stream); throw error }
                } catch (error: Throwable) {
                    switched.asReversed().forEach { link -> runCatching { replaceLink(link, source) }.onFailure { error.addSuppressed(it) } }
                    throw error
                }
            }.also { Handler(Looper.getMainLooper()).post { SteamGames.changed() } }
        } finally {
            locked.forEach(ContainerSessionGate::edited)
            busy = false
        }
    }

    private fun replaceLink(link: File, destination: File) {
        val stage = File(link.parentFile, ".steam-link-${UUID.randomUUID()}").toPath()
        try {
            Files.createSymbolicLink(stage, destination.toPath())
            try { Files.move(stage, link.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(stage, link.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(stage) }
    }
}
