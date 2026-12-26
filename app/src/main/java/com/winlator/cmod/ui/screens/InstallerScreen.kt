package com.winlator.cmod.ui.screens

import android.os.SystemClock
import android.text.format.Formatter
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.ui.components.GlassSurface
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassTitleColor
import com.winlator.cmod.xenvironment.ImageFsInstaller
import kotlinx.coroutines.delay

@Composable
fun InstallerScreen(
    progress: Int,
    isFinished: Boolean,
    stage: ImageFsInstaller.Stage = ImageFsInstaller.Stage.INSTALLING,
    download: ImageFsInstaller.Download? = null,
) {
    val compact = LocalConfiguration.current.screenHeightDp < 500
    val currentFile = download?.takeIf { stage == ImageFsInstaller.Stage.DOWNLOADING }
    // Smooth progress bar animation
    val animatedProgress by animateFloatAsState(
        targetValue = progress / 100f,
        animationSpec = tween(durationMillis = 300, easing = LinearOutSlowInEasing),
        label = "progress"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = if (compact) 12.dp else 32.dp)
            ) {
                // App Logo
                Image(
                    painter = painterResource(id = R.drawable.logowi),
                    contentDescription = "Winlator Logo",
                    modifier = Modifier
                        .width(200.dp)
                        .height(if (compact) 56.dp else 150.dp)
                        .clip(RoundedCornerShape(16.dp)),
                    contentScale = ContentScale.Fit
                )

                Spacer(modifier = Modifier.height(if (compact) 8.dp else 32.dp))

                // Unpacking Text Status
                Text(
                    text = if (isFinished) {
                        stringResource(id = R.string.inst_setup_finished)
                    } else if (stage == ImageFsInstaller.Stage.DOWNLOADING) {
                        stringResource(id = R.string.downloading_system_files)
                    } else {
                        stringResource(id = R.string.installing_system_files)
                    },
                    color = glassTitleColor(),
                    textAlign = TextAlign.Center,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(8.dp))

                if (currentFile != null) {
                    key(currentFile) { DownloadDetails(currentFile) }
                } else {
                    Text(
                        text = stringResource(id = R.string.inst_please_wait),
                        color = glassDescColor(),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }

                Spacer(modifier = Modifier.height(if (compact) 10.dp else 24.dp))

                // Progress
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Percentage Text
                Text(
                    text = if (currentFile != null) stringResource(R.string.inst_overall_progress, progress) else "$progress%",
                    color = glassTitleColor(),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}

@Composable
private fun DownloadDetails(file: ImageFsInstaller.Download) {
    val context = LocalContext.current
    var received by remember { mutableLongStateOf(file.downloaded) }
    var speed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(file) {
        var previousTime = SystemClock.elapsedRealtime()
        while (received < file.size) {
            delay(500)
            val now = SystemClock.elapsedRealtime()
            val bytes = file.downloaded.coerceIn(0L, file.size)
            // A server that ignores a resume request starts the file over.
            speed = (bytes - received).coerceAtLeast(0L) * 1000L / (now - previousTime).coerceAtLeast(1L)
            received = bytes
            previousTime = now
        }
    }
    Text(file.name, color = glassTitleColor(), fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp, textAlign = TextAlign.Center)
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(R.string.inst_file_size, Formatter.formatShortFileSize(context, received),
            Formatter.formatShortFileSize(context, file.size)),
        color = glassDescColor(), fontSize = 14.sp, textAlign = TextAlign.Center
    )
    Text(stringResource(R.string.inst_download_speed, Formatter.formatShortFileSize(context, speed)),
        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
}
