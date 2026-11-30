package com.winlator.cmod.steam

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.winlator.cmod.steam.ui.SteamFallbackGradient
import com.winlator.cmod.steam.ui.SteamSettingsScreen
import com.winlator.cmod.steam.ui.performSteamSignOut
import com.winlator.cmod.ui.components.GlassBackdropHost
import com.winlator.cmod.ui.theme.WinZTheme

/** Legacy-шелл настроек (манифест): хостит тот же стеклянный экран настроек Steam. */
class StoreSettingsActivity : ImmersiveSteamActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            WinZTheme(forceDark = true) {
                GlassBackdropHost(backdrop = { Box(Modifier.fillMaxSize().background(SteamFallbackGradient())) }) {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    SteamSettingsScreen(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        openSection = { tab ->
                            startActivity(Intent(this@StoreSettingsActivity, SteamActivity::class.java).putExtra("steam_tab", tab))
                        },
                        signOut = { performSteamSignOut(this@StoreSettingsActivity) { finish() } },
                    )
                }
                }
            }
        }
    }
}
