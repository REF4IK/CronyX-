package com.winlator.cmod.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.winlator.cmod.ui.UiStrings

/** Steam screens use the app's Material3 theme instead of Ludashi's separate palette. */
@Composable
fun WinZTheme(forceDark: Boolean = false, content: @Composable () -> Unit) {
    UiStrings.install(LocalContext.current)
    // forceDark: Big Picture живёт поверх тёмного hero-арта — светлое стекло
    // на нём нечитаемо, поэтому Steam-экраны всегда тёмные.
    WinlatorTheme(darkTheme = forceDark, forceDark = forceDark, content = content)
}
