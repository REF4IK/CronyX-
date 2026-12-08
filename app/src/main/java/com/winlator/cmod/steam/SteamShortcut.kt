package com.winlator.cmod.steam

import com.winlator.cmod.container.Shortcut

/** Store metadata does not opt a local executable into the Steam launch workflow. */
object SteamShortcut {
    const val ROOT = "C:\\Program Files (x86)\\Steam"
    internal const val USER_ARGS_FORMAT = "user"
    internal const val SPEC_ARGS_FORMAT = "spec"
    fun specPath(id: Int) = "$ROOT\\ludashi-game-$id.txt"

    @JvmStatic fun appId(shortcut: Shortcut?): Int? = shortcut?.let {
        launchAppId(it.path, it::getExtra)
    }

    /** Older RealSteam shortcuts stored the launcher spec in the user's argument field. */
    fun gameArgs(shortcut: Shortcut): String {
        val id = appId(shortcut) ?: return shortcut.getExtra("execArgs")
        return gameArgs(id, shortcut::getExtra)
    }

    fun launchArgs(shortcut: Shortcut): String {
        val id = appId(shortcut) ?: return shortcut.getExtra("execArgs")
        return if (shortcut.getExtra("steamLaunchMode").ifBlank { "RealSteam" } == "RealSteam") {
            "\"${specPath(id)}\""
        } else gameArgs(id, shortcut::getExtra)
    }

    internal fun storedArgs(id: Int, mode: String, args: String): String =
        if (mode == "RealSteam") "\"${specPath(id)}\"" + if (args.isEmpty()) "" else " $args" else args

    fun putGameArgs(shortcut: Shortcut, args: String) {
        val id = requireNotNull(appId(shortcut))
        require(args.none { it in "\r\n\u0000" })
        val mode = shortcut.getExtra("steamLaunchMode", "RealSteam")
        shortcut.putExtra("execArgs", storedArgs(id, mode, args))
        shortcut.putExtra("steamArgsFormat", if (mode == "RealSteam") SPEC_ARGS_FORMAT else USER_ARGS_FORMAT)
    }

    internal fun gameArgs(id: Int, extra: (String) -> String): String {
        val raw = extra("execArgs")
        if (extra("steamArgsFormat") == USER_ARGS_FORMAT || extra("steamLaunchMode").ifBlank { "RealSteam" } != "RealSteam") return raw
        val text = raw.trimStart()
        val path = specPath(id)
        val end = if (text.startsWith('"')) {
            val closing = text.indexOf('"', 1)
            if (closing < 0 || !text.substring(1, closing).replace('/', '\\').equals(path, true)) return raw
            closing + 1
        } else {
            if (!text.replace('/', '\\').startsWith(path, true)) return raw
            path.length
        }
        if (end < text.length && !text[end].isWhitespace()) return raw
        return text.substring(end).trimStart()
    }

    fun infoAppId(shortcut: Shortcut): Int? = infoAppId(shortcut::getExtra)

    fun saveInfoAppId(shortcut: Shortcut, id: Int?) {
        updateInfoAppId(shortcut.path, id, shortcut::getExtra, shortcut::putExtra)
        shortcut.saveData()
    }

    internal fun launchAppId(path: String, extra: (String) -> String): Int? {
        val id = extra("steamAppId").toIntOrNull()?.takeIf { it > 0 } ?: return null
        // Shortcut's legacy unescape can strip the separator from the draft placeholder.
        val legacyDraft = path.replace('/', '\\').equals("C:\\unconfigured.exe", ignoreCase = true) ||
            path.equals("C:unconfigured.exe", ignoreCase = true)
        val managed = extra("steamLaunchMode").isNotBlank() ||
            extra("steamConfigured").isNotBlank() || extra("steamExecutable").isNotBlank() ||
            legacyDraft
        return id.takeIf { managed }
    }

    internal fun infoAppId(extra: (String) -> String): Int? =
        extra("steamInfoAppId").toIntOrNull()?.takeIf { it > 0 }
            ?: extra("steamAppId").toIntOrNull()?.takeIf { it > 0 }

    internal fun updateInfoAppId(
        path: String,
        id: Int?,
        extra: (String) -> String,
        putExtra: (String, String?) -> Unit,
    ) {
        val managed = launchAppId(path, extra) != null
        putExtra("steamInfoAppId", id?.takeIf { it > 0 }?.toString())
        // Migrate the old metadata-only field; managed launch IDs must stay intact.
        if (!managed) putExtra("steamAppId", null)
    }
}
