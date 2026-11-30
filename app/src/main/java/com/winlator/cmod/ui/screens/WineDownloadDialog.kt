package com.winlator.cmod.ui.screens

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.contents.ContentProfile
import com.winlator.cmod.contents.ContentsManager
import com.winlator.cmod.contents.Downloader
import com.winlator.cmod.core.MmkvPreferences
import com.winlator.cmod.ui.components.GlassAlertDialog
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassCardBorder
import com.winlator.cmod.ui.components.GlassCard
import com.winlator.cmod.ui.components.glassCardFill
import com.winlator.cmod.ui.components.glassTitleColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val WINE_CONTENTS_URL =
    "https://github.com/REF4IK/Components-Adrenotools-/releases/download/1/contents.json"

/** Wine list from Contents: installed profiles and downloadable ones, in the app's glass style. */
@Composable
fun WineDownloadDialog(ctx: Context, onDismiss: () -> Unit, onInstalled: () -> Unit) {
    val scope = rememberCoroutineScope()
    val contentsManager = remember { ContentsManager(ctx) }
    var profiles by remember { mutableStateOf<List<ContentProfile>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf<String?>(null) }

    fun sorted(list: List<ContentProfile>): List<ContentProfile> =
        list.sortedWith(compareByDescending<ContentProfile> { it.remoteUrl == null }
            .thenByDescending { it.verCode }
            .thenBy { it.verName })

    fun refresh(fetchRemote: Boolean) {
        scope.launch {
            loading = true
            message = null
            val list = withContext(Dispatchers.IO) {
                contentsManager.syncContents()
                if (fetchRemote) {
                    val url = MmkvPreferences().getString("downloadable_contents_url", WINE_CONTENTS_URL)
                        ?: WINE_CONTENTS_URL
                    Downloader.downloadString(url)?.let { contentsManager.setRemoteProfiles(it) }
                }
                contentsManager.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_WINE) ?: emptyList()
            }
            profiles = sorted(list)
            loading = false
        }
    }

    fun install(profile: ContentProfile) {
        val url = profile.remoteUrl ?: return
        val key = ContentsManager.getEntryName(profile)
        busyKey = key
        progress = 0f
        message = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val output = File(ctx.cacheDir, "wine-" + key.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".tmp")
                val downloaded = Downloader.downloadFile(url, output, object : Downloader.DownloadProgressListener {
                    override fun onProgress(downloaded: Long, total: Long) {
                        if (total > 0) progress = downloaded.toFloat() / total
                    }
                })
                if (!downloaded) {
                    output.delete()
                    return@withContext false
                }
                var success = false
                contentsManager.extraContentFile(Uri.fromFile(output), object : ContentsManager.OnInstallFinishedCallback {
                    override fun onFailed(reason: ContentsManager.InstallFailedReason, e: Exception?) {}
                    override fun onSucceed(extracted: ContentProfile) {
                        contentsManager.finishInstallContent(extracted, object : ContentsManager.OnInstallFinishedCallback {
                            override fun onFailed(reason: ContentsManager.InstallFailedReason, e: Exception?) {}
                            override fun onSucceed(profile: ContentProfile) {
                                success = true
                            }
                        })
                    }
                })
                output.delete()
                success
            }
            busyKey = null
            if (ok) {
                onInstalled()
                refresh(false)
            } else {
                message = ctx.getString(R.string.install_failed)
            }
        }
    }

    LaunchedEffect(Unit) { refresh(true) }

    GlassAlertDialog(
        onDismissRequest = { if (busyKey == null) onDismiss() },
        title = stringResource(R.string.wine_download_title),
        confirmText = stringResource(R.string.close),
        onConfirm = onDismiss,
        dismissText = stringResource(R.string.refresh),
        onDismiss = { if (busyKey == null) refresh(true) },
        confirmEnabled = busyKey == null,
        dismissEnabled = busyKey == null,
        captureUnderlay = false,
    ) {
        when {
            loading -> Box(
                Modifier.fillMaxWidth().height(96.dp),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            profiles.isEmpty() -> Text(
                stringResource(R.string.no_content_found),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(profiles, key = { ContentsManager.getEntryName(it) }) { profile ->
                    val entry = ContentsManager.getEntryName(profile)
                    val installed = profile.remoteUrl == null ||
                        ContentsManager.getInstallDir(ctx, profile).exists()
                    GlassCard(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = glassCardFill(),
                            contentColor = glassTitleColor(),
                        ),
                        shape = RoundedCornerShape(GlassTokens.CardRadius),
                        border = glassCardBorder(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.icon_wine),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    profile.verName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    stringResource(R.string.version_code) + ": " + profile.verCode,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!profile.desc.isNullOrBlank()) {
                                    Text(
                                        profile.desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (busyKey == entry) {
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    )
                                }
                            }
                            when {
                                busyKey == entry -> CircularProgressIndicator(Modifier.size(18.dp))
                                installed -> Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = stringResource(R.string.installed),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                else -> IconButton(
                                    onClick = { install(profile) },
                                    enabled = busyKey == null,
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Download,
                                        contentDescription = stringResource(R.string.download),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        message?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}
