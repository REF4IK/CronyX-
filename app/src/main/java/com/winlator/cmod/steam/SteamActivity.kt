package com.winlator.cmod.steam

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.winlator.cmod.steam.ui.SteamBigPictureApp
import com.winlator.cmod.steam.ui.SteamFallbackGradient
import com.winlator.cmod.steam.ui.SteamSettingsScreen
import com.winlator.cmod.steam.ui.performSteamSignOut
import com.winlator.cmod.ui.applyAppFullscreen
import com.winlator.cmod.ui.components.GlassBackdropHost
import com.winlator.cmod.ui.theme.WinZTheme
import java.io.File

/**
 * Точка входа Steam — Big Picture в стиле liquid glass.
 * Контракты сохранены: steam_app_id → деталь, steam_tab → таб,
 * return_to_steam_library (XServerDisplayActivity) возвращается сюда.
 */
class SteamActivity : ImmersiveSteamActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyAppFullscreen(this)
        startForegroundService(Intent(this, SteamService::class.java))
        val selectedId = intent.getIntExtra("steam_app_id", 0)
        val initialTab = intent.getIntExtra("steam_tab", 0)
        setContent {
            WinZTheme(forceDark = true) {
                if (!SteamSettings.enabled(this)) {
                    // Steam выключен — показываем только настройки (включение реактивно открывает Big Picture).
                    GlassBackdropHost(backdrop = {
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(SteamFallbackGradient()))
                    }) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxSize().padding(16.dp),
                    ) {
                        SteamSettingsScreen(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            openSection = { tab ->
                                startActivity(Intent(this@SteamActivity, SteamActivity::class.java).putExtra("steam_tab", tab))
                            },
                            signOut = { performSteamSignOut(this@SteamActivity) { finish() } },
                        )
                    }
                    }
                } else if (selectedId > 0 && isInstalled(selectedId)) {
                    SteamBigPictureApp(initialDetailId = selectedId, initialTab = 0, onExit = { finish() })
                } else {
                    SteamBigPictureApp(initialDetailId = 0, initialTab = initialTab, onExit = { finish() })
                }
            }
        }
    }
    private fun isInstalled(id: Int) = File(filesDir, "steam-library/$id.json").isFile
}
