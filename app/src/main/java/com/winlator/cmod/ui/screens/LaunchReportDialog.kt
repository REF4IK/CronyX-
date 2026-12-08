package com.winlator.cmod.ui.screens

import android.content.ClipData
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.winlator.cmod.R
import com.winlator.cmod.core.LaunchReportManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun LaunchReportDialog(onDismiss: () -> Unit, containerId: Int = -1, gameKey: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var summary by remember { mutableStateOf<LaunchReportManager.Summary?>(null) }
    var history by remember { mutableStateOf<List<LaunchReportManager.Summary>>(emptyList()) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var viewerId by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }

    fun error(exception: Exception) {
        Log.w("LaunchReport", "Report export failed", exception)
        Toast.makeText(context, R.string.launch_report_error, Toast.LENGTH_LONG).show()
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val path = pendingPath
        pendingPath = null
        if (uri != null && path != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    val file = File(path).canonicalFile
                    val exports = File(context.cacheDir, "launch-report-exports").canonicalFile
                    check(file.parentFile == exports && file.isFile)
                    file.inputStream().use { input ->
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: throw java.io.IOException("Cannot open destination")
                        output.use { input.copyTo(it) }
                    }
                }
                Toast.makeText(context, R.string.launch_report_saved, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error(e) }
            finally { busy = false }
        }
    }

    fun export(share: Boolean) {
        val report = summary ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                val file = LaunchReportManager.export(context, report.id).await()
                if (share) {
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".tileprovider", file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("Launch report", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, context.getString(R.string.launch_report_share)))
                } else {
                    pendingPath = file.absolutePath
                    save.launch("CronyX-launch-${report.id.take(8)}.zip")
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error(e) }
            finally { busy = false }
        }
    }

    LaunchedEffect(containerId, gameKey, refresh) {
        loading = true
        failed = false
        try {
            history = LaunchReportManager.history(context, containerId, gameKey).await()
            summary = history.firstOrNull { it.id == selectedId } ?: history.firstOrNull()
            selectedId = summary?.id
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = true; Log.w("LaunchReport", "Cannot read report", e) }
        finally { loading = false }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Filled.BugReport, contentDescription = null) },
        title = { Text(stringResource(R.string.launch_report_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val report = summary
                when {
                    loading -> CircularProgressIndicator()
                    failed -> Text(stringResource(R.string.launch_report_error))
                    report == null -> Text(stringResource(R.string.launch_report_empty))
                    else -> {
                        ReportPicker(
                            label = stringResource(R.string.launch_report_history),
                            value = report.title + " · " + DateFormat.getDateTimeInstance().format(Date(report.startedAt)),
                            entries = history.map { it.id to (it.title + " · " + DateFormat.getDateTimeInstance().format(Date(it.startedAt))) },
                            enabled = !busy,
                            onSelect = { id -> selectedId = id; summary = history.firstOrNull { it.id == id } }
                        )
                        val state = when (report.status) {
                            "recording" -> R.string.launch_report_recording
                            "crashed" -> R.string.launch_report_crashed
                            "interrupted" -> if (report.androidReason.isNotEmpty() && report.androidReason != "UNKNOWN")
                                R.string.launch_report_system_ended else R.string.launch_report_interrupted
                            else -> if (report.windowObserved) R.string.launch_report_closed else R.string.launch_report_closed_early
                        }
                        Text(stringResource(state))
                        Text(stringResource(R.string.launch_report_last_stage, stringResource(reportStageLabel(report.lastStage))))
                        if (report.androidReason.isNotEmpty()) Text(stringResource(
                            R.string.launch_report_android_exit, stringResource(androidExitLabel(report.androidReason)), report.androidStatus ?: 0
                        ))
                        report.launcherExitCode?.let { Text(stringResource(R.string.launch_report_process_exit, it)) }
                        if (report.observed.isNotEmpty()) {
                            Text(stringResource(R.string.launch_report_observed))
                            Text(report.observed)
                        }
                        OutlinedButton(onClick = { viewerId = report.id }, enabled = !busy) {
                            Text(stringResource(R.string.launch_report_view_files))
                        }
                        Text(stringResource(R.string.launch_report_contents))
                        Text(stringResource(R.string.launch_report_debug_hint))
                        if (report.droppedLines > 0) Text(stringResource(R.string.launch_report_dropped, report.droppedLines))
                    }
                }
                TextButton(onClick = { refresh++ }, enabled = !busy && !loading) { Text(stringResource(R.string.launch_report_refresh)) }
                if (busy) CircularProgressIndicator()
            }
        },
        confirmButton = {
            TextButton(onClick = { export(true) }, enabled = summary != null && !busy) {
                Text(stringResource(R.string.launch_report_share))
            }
        },
        dismissButton = {
            TextButton(onClick = { if (summary == null) onDismiss() else export(false) }, enabled = !busy) {
                Text(stringResource(if (summary == null) R.string.close else R.string.launch_report_save))
            }
        }
    )
    viewerId?.let { id -> LaunchReportViewer(id = id, onDismiss = { viewerId = null; refresh++ }) }
}

@Composable
internal fun ReportPicker(label: String, value: String, entries: List<Pair<String, String>>, enabled: Boolean = true, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("$label: $value", maxLines = 2)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            entries.forEach { (id, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { expanded = false; onSelect(id) })
            }
        }
    }
}

private fun androidExitLabel(reason: String): Int = when (reason) {
    "JAVA_CRASH" -> R.string.launch_exit_java
    "NATIVE_CRASH" -> R.string.launch_exit_native
    "ANR" -> R.string.launch_exit_anr
    "LOW_MEMORY" -> R.string.launch_exit_memory
    "SIGNALED" -> R.string.launch_exit_signal
    "USER_REQUESTED", "USER_STOPPED" -> R.string.launch_exit_user
    "EXIT_SELF" -> R.string.launch_exit_self
    else -> R.string.launch_exit_other
}

private fun reportStageLabel(stage: String): Int = when (stage) {
    "preparing_wine" -> R.string.stage_preparing_wine
    "preparing_graphics" -> R.string.stage_extracting_driver
    "preparing_audio" -> R.string.stage_configuring_audio
    "starting_environment" -> R.string.stage_starting_x_server
    "waiting_for_window", "guest_execution_requested", "guest_pid_observed", "guest_pid_unavailable" -> R.string.stage_waiting_launch
    "first_application_frame", "game_window_observed" -> R.string.launch_report_window_observed
    "first_frame_observed" -> R.string.launch_report_frame_observed
    "exit_requested", "activity_destroyed" -> R.string.launch_report_stage_exit
    "launch_rejected" -> R.string.launch_report_stage_rejected
    "restarting_guest" -> R.string.launch_report_stage_restart
    else -> R.string.starting_up
}
