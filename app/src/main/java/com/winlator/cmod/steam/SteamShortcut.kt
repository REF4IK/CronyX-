package com.winlator.cmod.steam

import com.winlator.cmod.container.Shortcut

/** Store metadata does not opt a local executable into the Steam launch workflow. */
object SteamShortcut {
    @JvmStatic fun appId(shortcut: Shortcut?): Int? = shortcut?.let {
        launchAppId(it.path, it::getExtra)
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
