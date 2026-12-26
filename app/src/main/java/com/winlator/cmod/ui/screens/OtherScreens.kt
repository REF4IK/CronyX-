package com.winlator.cmod.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R

// Note: InputControlsScreen is defined in InputControlsScreen.kt (real implementation)

@Composable
fun SavesScreen() {
    PlaceholderScreen(
        title = stringResource(R.string.saves),
        subtitle = "Manage your cloud saves"
    )
}

@Composable
fun ContentsScreen() {
    PlaceholderScreen(
        title = stringResource(R.string.contents),
        subtitle = "Browse and manage content packs"
    )
}

@Composable
fun AdrenotoolsScreen() {
    PlaceholderScreen(
        title = stringResource(R.string.adrenotools_gpu_drivers),
        subtitle = "Manage Adrenotools GPU drivers"
    )
}


