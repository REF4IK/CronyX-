package com.winlator.cmod.steam

import android.content.Context
import com.winlator.cmod.R
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.EnvVars
import com.winlator.cmod.core.TarCompressorUtils
import com.winlator.cmod.core.WineRegistryEditor
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.lang.ref.WeakReference
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Adapts Ludashi's resident Steam launcher to Ludashi's existing Wine launch path. */
object SteamLaunch {
    private const val ROOT = SteamShortcut.ROOT
    private data class Handoff(val id: Int, val containerId: Int, val mode: String, val shortcutPath: String, var prepared: Boolean = false)
    private var handoffOwner = WeakReference<Context>(null)
    private var activeHandoff: Handoff? = null
    data class ModeProgress(val stage: String = "prepare", val done: Long = 0, val total: Long = 0, val busy: Boolean = true, val error: String = "")
    private val modeProgress = mutableStateMapOf<Int, ModeProgress>()
    private val modeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    fun modeStatus(id: Int): ModeProgress? = modeProgress[id]
    fun switchMode(context: Context, shortcut: Shortcut, mode: String, onFailure: (String) -> Unit = {}) {
        val id = SteamShortcut.appId(shortcut) ?: return
        if (modeStatus(id)?.busy == true) return
        modeProgress[id] = ModeProgress()
        modeScope.launch {
            val changed = runCatching {
                prepareConfigured(context.applicationContext, shortcut, mode) { stage, done, total ->
                    main.post { if (modeProgress[id]?.busy == true) modeProgress[id] = ModeProgress(stage, done, total) }
                }
            }
            main.post {
                val failure = changed.exceptionOrNull()?.message
                modeProgress[id] = ModeProgress(busy = false, error = failure.orEmpty())
                SteamGames.changed()
                if (failure != null) onFailure(failure)
            }
        }
    }
    @JvmOverloads @Synchronized fun createShortcut(context: Context, container: Container, id: Int, info: JSONObject, exe: String,
                       progress: ((String, Long, Long) -> Unit)? = null): File {
        check(!SteamInstallMove.busy) { context.getString(R.string.steam_launch_connect_moving) }
        check(com.winlator.cmod.core.ContainerSessionGate.edit(container.id)) { "Exit the container before preparing Steam" }
        try { return stageShortcut(context, container, id, info, exe, progress) }
        finally { com.winlator.cmod.core.ContainerSessionGate.edited(container.id) }
    }
    private fun stageShortcut(context: Context, container: Container, id: Int, info: JSONObject, exe: String,
                               progress: ((String, Long, Long) -> Unit)?): File {
        check(!SteamInstallMove.busy) { context.getString(R.string.steam_launch_connect_moving) }
        check(SteamSettings.enabled(context)) { "Steam is disabled" }
        require(id > 0)
        val installName = SteamCatalog.installName(info)
        val game = SteamStorage.directory(context, info)
        val executable = exe.replace('\\', '/')
        require(executable.isNotBlank() && executable.none { it in "\r\n\u0000\"" })
        require(File(game, executable).canonicalFile.toPath().startsWith(game.toPath()))
        require(File(game, executable).isFile)
        val mode = SteamSettings.mode(context, id)
        check(!SteamSession.gameActive) { "Exit the running Steam game before changing launch mode" }
        val file = SteamGames.shortcutFile(container, id, "Steam-$id")
        val userArgs = if (file.isFile) SteamShortcut.gameArgs(Shortcut(container, file)) else ""
        require(userArgs.none { it in "\r\n\u0000" }) { context.getString(R.string.steam_launch_connect_args_invalid) }
        SteamGoldberg.restore(game)
        if (mode != "RealSteam") {
            if (mode == "Goldberg") SteamGoldberg.prepare(context, game, id, progress)
            val link = File(container.rootDir, ".wine/drive_c/LudashiGames/$id")
            link.parentFile?.mkdirs()
            if (!Files.exists(link.toPath())) Files.createSymbolicLink(link.toPath(), game.toPath())
            check(link.canonicalFile == game) { "Game path differs from the configured installation" }
            return writeShortcut(container, file, id, "C:\\LudashiGames\\$id\\${executable.replace('/', '\\')}", userArgs, mode)
        }
        val prefix = File(container.rootDir, ".wine")
        val steam = File(prefix, "drive_c/Program Files (x86)/Steam")
        require(!Files.isSymbolicLink(steam.toPath())) { "Use a container without an existing Steam installation" }
        val stamp = File(steam, ".ludashi-steam")
        require(!File(steam, "steam.exe").exists() || stamp.exists()) { "Use a container without an existing Steam installation" }
        steam.mkdirs()
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        if (!stamp.isFile || stamp.readText() != version) {
            progress?.invoke("client", 0L, 0L)
            check(TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context,
                "ludashisteam/bionic/valve-steam-x86_64.tzst", steam)) { "Steam client extraction failed" }
            for (name in listOf("steam.exe", "steamservice.exe", "steamservice.dll", "service_current_versions.vdf", "service_minimum_versions.vdf")) {
                val dest = if (name == "steam.exe") File(steam, name) else File(steam, "bin/$name")
                dest.parentFile?.mkdirs()
                context.assets.open("ludashisteam/bionic/$name").use { input -> dest.outputStream().use { input.copyTo(it) } }
            }
            val service = File(prefix, "drive_c/Program Files (x86)/Common Files/Steam/steamservice.exe")
            service.parentFile?.mkdirs(); File(steam, "bin/steamservice.exe").copyTo(service, true)
            for ((folder, deps) in listOf("system32" to listOf("tier0_s64.dll", "vstdlib_s64.dll"), "syswow64" to listOf("tier0_s.dll", "vstdlib_s.dll"))) {
                for (dep in deps) File(steam, dep).takeIf { it.isFile }?.copyTo(File(prefix, "drive_c/windows/$folder/$dep").apply { parentFile?.mkdirs() }, true)
            }
            stamp.writeText(version)
        }
        val link = File(steam, "steamapps/common/$installName")
        link.parentFile?.mkdirs()
        if (!Files.exists(link.toPath())) Files.createSymbolicLink(link.toPath(), game.toPath())
        check(link.canonicalFile == game) { "A different installation already occupies $installName" }
        fun vdf(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
        File(steam, "steamapps/appmanifest_$id.acf").writeText("\"AppState\"\n{\n\"appid\" \"$id\"\n\"Universe\" \"1\"\n\"name\" \"${vdf(info.optJSONObject("common")?.optString("name") ?: installName)}\"\n\"StateFlags\" \"4\"\n\"installdir\" \"${vdf(installName)}\"\n}\n")
        val spec = File(steam, "ludashi-game-$id.txt")
        spec.writeText(specText(id, installName, executable))
        WineRegistryEditor(File(prefix, "user.reg")).use { registry ->
            registry.setCreateKeyIfNotExist(true)
            registry.setStringValue("Software\\Valve\\Steam", "SteamPath", ROOT)
            registry.setStringValue("Software\\Valve\\Steam", "SteamExe", "$ROOT\\steam.exe")
        }
        return writeShortcut(container, file, id, "$ROOT\\steam.exe", userArgs, mode)
    }
    internal fun specText(id: Int, installName: String, exe: String): String {
        val path = "$ROOT\\steamapps\\common\\$installName\\${exe.replace('/', '\\')}"
        require(id > 0 && path.none { it in "\r\n\u0000" } && path.toByteArray(Charsets.UTF_8).size <= 1022)
        return "$path\n$id\n"
    }
    /** The only launcher argument is the spec; the game args are forwarded through env. */
    @JvmStatic fun commandArgs(shortcut: Shortcut): String {
        return SteamShortcut.launchArgs(shortcut)
    }
    private fun writeShortcut(container: Container, file: File, id: Int, target: String, args: String, mode: String): File {
        val exec = "Exec=wine ${SteamCatalog.desktopExecPath(target)}"
        // Shortcut runtime forwards execArgs as argv. The bundled launcher expects
        // argv[1] to be the spec; user args are forwarded separately through env.
        val storedArgs = SteamShortcut.storedArgs(id, mode, args)
        if (file.isFile) file.writeText(file.readLines().joinToString("\n") { if (it.startsWith("Exec=")) exec else it } + "\n")
        else file.writeText("[Desktop Entry]\nName=Steam $id\n$exec\nType=Application\n\n[Extra Data]\n")
        Shortcut(container, file).apply {
            putExtra("steamAppId", id.toString()); putExtra("steamLaunchMode", mode)
            putExtra("execArgs", storedArgs)
            putExtra("steamArgsFormat", if (mode == "RealSteam") SteamShortcut.SPEC_ARGS_FORMAT else SteamShortcut.USER_ARGS_FORMAT)
            saveData()
        }
        return file
    }
    /** Rebuild the launch target when the Play selector changes the saved mode. */
    @JvmOverloads @Synchronized fun prepareConfigured(context: Context, shortcut: Shortcut, mode: String,
                          progress: ((String, Long, Long) -> Unit)? = null): Shortcut {
        check(!SteamInstallMove.busy) { context.getString(R.string.steam_launch_connect_moving) }
        val id = requireNotNull(SteamShortcut.appId(shortcut))
        val exe = shortcut.getExtra("steamExecutable")
        check(exe.isNotBlank() && shortcut.getExtra("steamConfigured") == "1") { "Configure the game executable first" }
        check(!SteamSession.gameActive) { context.getString(R.string.steam_launch_connect_active) }
        val previousMode = SteamSettings.mode(context, id)
        val shortcutMode = shortcut.getExtra("steamLaunchMode", "RealSteam")
        if (shortcutMode == mode) {
            if (mode == "Goldberg") {
                check(com.winlator.cmod.core.ContainerSessionGate.edit(shortcut.container.id)) { "Exit the container before preparing Steam" }
                try { SteamGoldberg.prepareInventory(context, SteamGames.directory(context, id), id) }
                finally { com.winlator.cmod.core.ContainerSessionGate.edited(shortcut.container.id) }
            }
            SteamSettings.setMode(context, id, mode)
            return shortcut
        }
        SteamSettings.setMode(context, id, mode)
        return try {
            val file = createShortcut(context, shortcut.container, id, SteamGames.info(context, id), exe, progress)
            Shortcut(shortcut.container, file).apply {
                putExtra("steamExecutable", exe); putExtra("steamConfigured", "1"); saveData()
                SteamGames.changed()
            }
        } catch (error: Exception) {
            SteamSettings.setMode(context, id, previousMode)
            if (!SteamSession.gameActive && !SteamInstallMove.busy && com.winlator.cmod.core.ContainerSessionGate.edit(shortcut.container.id)) {
                try {
                    runCatching {
                        val game = SteamGames.directory(context, id)
                        SteamGoldberg.restore(game)
                        if (shortcutMode == "Goldberg") SteamGoldberg.prepare(context, game, id)
                    }.onFailure { error.addSuppressed(it) }
                } finally { com.winlator.cmod.core.ContainerSessionGate.edited(shortcut.container.id) }
            }
            throw error
        }
    }
    @JvmStatic fun isSteamShortcut(shortcut: Shortcut?): Boolean = SteamShortcut.appId(shortcut) != null
    @JvmStatic fun canLaunch(context: Context, shortcut: Shortcut?): Boolean {
        if (SteamInstallMove.busy) return false
        val id = SteamShortcut.appId(shortcut) ?: return true
        return shortcut!!.getExtra("steamConfigured") == "1" && !SteamNativeCloud.busy && shortcut.getExtra("steamLaunchMode", "RealSteam") == SteamSettings.mode(context, id) && SteamSettings.enabled(context) && (shortcut.getExtra("steamLaunchMode", "RealSteam") != "RealSteam" || SteamCredentials.load(context) != null)
    }
    @JvmStatic @Synchronized fun apply(context: Context, shortcut: Shortcut?, env: EnvVars) {
        check(!SteamInstallMove.busy) { context.getString(R.string.steam_launch_connect_moving) }
        val owner = context as? com.winlator.cmod.XServerDisplayActivity
        val id = SteamShortcut.appId(shortcut) ?: run {
            if (owner != null && SteamSession.pauseForCustomGame(context)) {
                activeHandoff = null; handoffOwner.clear()
                owner.markSteamSessionPaused()
            }
            return
        }
        check(shortcut?.getExtra("steamConfigured") == "1") { "Configure the Steam launch method and executable before playing" }
        val configured = shortcut!!
        val mode = configured.getExtra("steamLaunchMode", "RealSteam")
        check(mode == SteamSettings.mode(context, id)) { "Configure the game launch mode first" }
        val handoff = Handoff(id, configured.container.id, mode, configured.file.canonicalPath)
        val held = activeHandoff
        val restarting = SteamSession.gameActive && owner != null && handoffOwner.get() === owner && held != null &&
            held.id == id && held.containerId == configured.container.id && held.mode == mode && held.shortcutPath == handoff.shortcutPath
        check(!SteamSession.gameActive || restarting) { context.getString(R.string.steam_launch_connect_active) }
        val info = SteamGames.info(context, id)
        val game = SteamStorage.directory(context, info)
        val executable = configured.getExtra("steamExecutable").replace('\\', '/')
        require(executable.isNotBlank() && executable.none { it in "\r\n\u0000\"" } &&
            File(game, executable).canonicalFile.toPath().startsWith(game.toPath()) && File(game, executable).isFile) {
            context.getString(R.string.steam_launch_connect_missing_executable)
        }
        val args = SteamShortcut.gameArgs(configured)
        require(args.none { it in "\r\n\u0000" }) { context.getString(R.string.steam_launch_connect_args_invalid) }
        val installed = if (mode == "RealSteam") runCatching { SteamGames.installedLaunch(info) }.getOrElse {
            throw IllegalStateException(context.getString(R.string.steam_launch_connect_record_invalid), it)
        } else null
        val saved = if (mode == "RealSteam") SteamCredentials.load(context) ?: error("Sign in to Steam before launching this game") else null
        if (!restarting) {
            SteamSession.beginGame(context)
            activeHandoff = handoff
            handoffOwner = WeakReference(owner)
            owner?.markSteamSessionPaused()
        }
        val currentHandoff = activeHandoff!!
        if (!currentHandoff.prepared) {
            // Do not rewrite loaded game DLLs while the same Activity restarts Wine.
            SteamGoldberg.restore(game)
            if (mode == "Goldberg") SteamGoldberg.prepare(context, game, id)
            currentHandoff.prepared = true
        }
        SteamAchievements.begin(context, configured)
        if (mode != "RealSteam") { SteamSocial.status.value = com.winlator.cmod.ui.uiStr(R.string.steam_friends_empty); return }
        val steam = File(configured.container.rootDir, ".wine/drive_c/Program Files (x86)/Steam")
        File(steam, "ludashi-game-$id.txt").writeText(specText(id, SteamCatalog.installName(info), executable))
        env.put("LUDASHI_STEAM_GAMEEXE_FILE", SteamShortcut.specPath(id))
        env.put("LUDASHI_STEAM_USER_ARGS", args)
        env.put("LUDASHI_STEAM_TOKEN", saved!!.getString("token"))
        env.put("LUDASHI_STEAM_USERNAME", saved.getString("account"))
        env.put("LUDASHI_STEAM_STEAMID", saved.getLong("id"))
        env.put("LUDASHI_STEAM_APPID", id)
        if (SteamSocial.enabled(context) || SteamAchievements.enabled(context)) SteamSocial.beginGuest(context, env, id)
        if (!restarting) SteamCloud.begin(context, configured) else {
            // Keep the existing observer; a fresh Wine launcher needs fresh handoff files.
            val drive = File(configured.container.rootDir, ".wine/drive_c")
            listOf("ludashi-steam-cloud-status.txt", "ludashi-steam-cloud-conflict.txt", "ludashi-steam-cloud-conflict-answer.txt",
                "ludashi-steam-shutdown-complete.txt", "ludashi-steam-launcher-ready.txt", "ludashi-launcher.shutdown")
                .forEach { File(drive, it).delete() }
        }
        env.put("LUDASHI_STEAM_AGENT_CLOUD", "1")
        env.put("LUDASHI_STEAM_LANGUAGE", installed!!.language)
        env.put("LUDASHI_STEAM_APP_NAME", info.optJSONObject("common")?.optString("name").orEmpty())
        env.put("LUDASHI_STEAM_BUILD_ID", installed.buildId)
        env.put("LUDASHI_STEAM_DEPOTS", installed.depots.joinToString(",") {
            "${it.id}:${it.manifest}:${it.size}" + if (it.dlcAppId > 0) ":${it.dlcAppId}" else ""
        })
        // These are the bundled launcher's existing ACF env formats. The selected
        // branch is represented by its recorded build id and per-depot manifest.
        env.put("LUDASHI_STEAM_SHARED_DEPOTS", installed.depots.filter { it.appId != id }
            .distinctBy { it.id }.joinToString(",") { "${it.id}:${it.appId}" })
        env.put("SteamAppId", id)
        env.put("SteamGameId", id)
        env.put("PROTON_DISABLE_LSTEAMCLIENT", "1")
        val overrides = env.get("WINEDLLOVERRIDES").split(';').filter { it.isNotEmpty() && !it.substringBefore('=').trim().equals("lsteamclient", true) }
        env.put("WINEDLLOVERRIDES", (overrides + "lsteamclient=").joinToString(";"))
    }
}
