package com.winlator.cmod.ui.screens

import android.content.ClipData
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.winlator.cmod.R
import com.winlator.cmod.core.LaunchReportManager
import com.winlator.cmod.ui.components.*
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
    var initialFile by remember { mutableStateOf("report.txt") }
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

    val report = summary
    var pickSession by remember { mutableStateOf(false) }
    fun sessionLabel(item: LaunchReportManager.Summary) = listOf(item.title,
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(item.startedAt)))
        .filter { it.isNotBlank() }.joinToString(" · ")
    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassSurface(Modifier.padding(12.dp).widthIn(max = 680.dp).fillMaxWidth().heightIn(max = 820.dp).fillMaxHeight(0.94f)) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).clip(GlassFieldShape).clickable(enabled = report != null && !busy) {
                    pickSession = true
                }.padding(horizontal = 5.dp, vertical = 3.dp)) {
                    Text(stringResource(R.string.launch_report_menu), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (report != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(sessionLabel(report), Modifier.weight(1f, fill = false), color = glassValueColor(),
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Filled.ExpandMore, stringResource(R.string.launch_report_history), Modifier.size(20.dp), tint = glassAccent())
                    }
                }
                GlassRoundIconButton(Icons.Filled.Refresh, stringResource(R.string.launch_report_refresh), enabled = !busy && !loading) { refresh++ }
                GlassRoundIconButton(Icons.Filled.Close, stringResource(R.string.close), enabled = !busy, tint = glassValueColor(), onClick = onDismiss)
            }
            if (busy || loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = glassAccent())
            if (failed || report == null) {
                Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp), contentAlignment = Alignment.Center) {
                    if (!loading) Text(stringResource(if (failed) R.string.launch_report_error else R.string.launch_report_empty), color = glassValueColor())
                }
            } else key(report.id) {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                val tabs = listOf(R.string.launch_report_overview, R.string.launch_report_files, R.string.launch_report_graphs)
                val open: (String) -> Unit = { if (!busy) { initialFile = it; viewerId = report.id } }
                Row(Modifier.padding(horizontal = 14.dp).clip(CircleShape).background(glassBadgeFill()).padding(4.dp)) {
                    tabs.forEachIndexed { index, label ->
                        val active = tab == index
                        Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(CircleShape)
                            .background(if (active) glassAccent() else Color.Transparent)
                            .selectable(active, role = Role.Tab) { tab = index }, contentAlignment = Alignment.Center) {
                            Text(stringResource(label), style = MaterialTheme.typography.labelLarge,
                                color = if (active) Color.White else glassValueColor(), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                key(tab) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        when (tab) {
                            0 -> ReportOverview(report, history, open)
                            1 -> ReportFolders(report.files, open = open)
                            else -> if ("performance.log" in report.files) ReportCharts(report)
                                else Text(stringResource(R.string.launch_report_no_samples), color = glassDescColor())
                        }
                    }
                }
                GlassDivider(insetStart = 0.dp)
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val padding = PaddingValues(horizontal = 6.dp, vertical = 13.dp)
                    GlassPill({ export(true) }, Modifier.weight(1f), !busy, padding) {
                        Icon(Icons.Filled.Share, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.launch_report_share), style = MaterialTheme.typography.labelLarge)
                    }
                    GlassSolidPill({ export(false) }, Modifier.weight(1.15f), !busy, padding) {
                        Icon(Icons.Filled.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.launch_report_save), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
    if (pickSession && report != null) GlassChoiceDialog(stringResource(R.string.launch_report_history),
        history.map { it.id to sessionLabel(it) }, report.id, { pickSession = false }) { id ->
        selectedId = id
        summary = history.firstOrNull { it.id == id }
        pickSession = false
    }
    viewerId?.let { id -> LaunchReportViewer(id = id, initialFile = initialFile, onDismiss = { viewerId = null; refresh++ }) }
}

@Composable
private fun ReportOverview(report: LaunchReportManager.Summary, history: List<LaunchReportManager.Summary>, open: (String) -> Unit) {
    val context = LocalContext.current
    val state = when (report.status) {
        "recording" -> R.string.launch_report_recording
        "crashed" -> R.string.launch_report_crashed
        "interrupted" -> if (report.androidReason.isNotEmpty() && report.androidReason != "UNKNOWN")
            R.string.launch_report_system_ended else R.string.launch_report_interrupted
        else -> if (report.windowObserved) R.string.launch_report_closed else R.string.launch_report_closed_early
    }
    val warning = if (glassIsDark()) Color(0xFFFFC56B) else Color(0xFF805300)
    val error = MaterialTheme.colorScheme.error
    ReportCard {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val tint = when (report.status) {
                    "crashed" -> error
                    "interrupted" -> warning
                    "closed" -> if (report.windowObserved) { if (glassIsDark()) Color(0xFF70DDB4) else Color(0xFF147355) } else warning
                    else -> glassAccent()
                }
                Box(Modifier.size(9.dp).background(tint, CircleShape))
                Text(stringResource(state), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (report.durationMs >= 0) Text(stringResource(R.string.launch_report_duration, report.durationMs / 1000.0),
                    style = MaterialTheme.typography.labelLarge, color = glassValueColor())
            }
            Text(stringResource(R.string.launch_report_last_stage, stringResource(reportStageLabel(report.lastStage))),
                style = MaterialTheme.typography.bodySmall, color = glassDescColor())
            GlassDivider(insetStart = 0.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(Triple(R.string.launch_report_error_label, report.errors, error),
                    Triple(R.string.launch_report_warning_label, report.warnings, warning)).forEach { (label, count, tint) ->
                    Column(Modifier.weight(1f)) {
                        Text(count.toString(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                            color = if (count > 0) tint else glassTitleColor())
                        Text(stringResource(label), style = MaterialTheme.typography.bodySmall, color = glassValueColor())
                    }
                }
            }
            if (report.groups > 0) Text(stringResource(R.string.launch_report_groups, report.groups, report.noise),
                style = MaterialTheme.typography.labelSmall, color = glassDescColor())
            if (report.droppedLines > 0) Text(stringResource(R.string.launch_report_dropped, report.droppedLines), color = warning)
        }
    }
    ReportCard {
        listOf("DIAGNOSIS.txt" to R.string.launch_report_diagnosis, "errors.log" to R.string.launch_report_errors,
            "timeline.log" to R.string.launch_report_timeline).forEach { (file, label) ->
            if (file in report.files) GlassRow(stringResource(label), onClick = { open(file) },
                desc = if (file == "errors.log") report.lastError else "")
        }
        GlassRow(stringResource(R.string.launch_report_details), onClick = { open("report.txt") })
    }
    if (report.androidReason.isNotEmpty()) Text(stringResource(R.string.launch_report_android_exit,
        stringResource(androidExitLabel(report.androidReason)), report.androidStatus ?: 0))
    report.launcherExitCode?.let { Text(stringResource(R.string.launch_report_process_exit, it), style = MaterialTheme.typography.bodySmall, color = glassValueColor()) }
    if (report.observed.isNotEmpty()) ReportCard {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.launch_report_observed), style = MaterialTheme.typography.labelMedium, color = glassDescColor())
            Text(report.observed, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val others = history.filter { it.id != report.id && it.gameKey == report.gameKey }
    if (others.isNotEmpty()) ReportComparison(report, others)
    GlassPillButton(stringResource(R.string.launch_report_copy_summary), icon = Icons.Filled.ContentCopy, onClick = {
        context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("CronyX", report.brief))
        Toast.makeText(context, R.string.launch_report_copied, Toast.LENGTH_SHORT).show()
    })
}

@Composable
private fun ReportComparison(current: LaunchReportManager.Summary, others: List<LaunchReportManager.Summary>) {
    var compareId by remember(current.id) { mutableStateOf("") }
    val previous = others.firstOrNull { it.id == compareId }
    val none = stringResource(R.string.launch_report_compare_off)
    fun date(report: LaunchReportManager.Summary) = DateFormat.getDateTimeInstance().format(Date(report.startedAt))
    var picking by remember { mutableStateOf(false) }
    val label = stringResource(R.string.launch_report_compare)
    ReportCard { GlassRow(label, desc = previous?.let { date(it) } ?: none, icon = Icons.Filled.CompareArrows, onClick = { picking = true }) }
    if (picking) GlassChoiceDialog(label, listOf("" to none) + others.map { it.id to date(it) }, compareId, { picking = false }) {
        compareId = it
        picking = false
    }
    if (previous != null) {
        val changes = remember(current, previous) {
            (previous.comparison.keys + current.comparison.keys).sorted().mapNotNull { key ->
                val before = previous.comparison[key]
                val after = current.comparison[key]
                if (before == after) null else "$key: ${before ?: "—"} → ${after ?: "—"}"
            }.joinToString("\n")
        }
        Text(stringResource(R.string.launch_report_compare_direction), style = MaterialTheme.typography.labelMedium)
        Text(changes.ifEmpty { "—" }, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ReportCharts(report: LaunchReportManager.Summary) {
    val context = LocalContext.current
    var series by remember(report) { mutableStateOf<Map<String, List<Offset>>?>(null) }
    LaunchedEffect(report) {
        try {
            val part = LaunchReportManager.read(context, report.id, "performance.log", false).await()
            series = withContext(Dispatchers.Default) {
                val points = linkedMapOf<String, MutableList<Offset>>()
                val fields = setOf("presentFps", "p95FrameMs", "gpuPct", "gpuMHz", "gpuSensorC", "cpuSensorC", "freeRamMiB", "guestTreeRssKiB", "appCpuPctOneCore")
                part.text.lineSequence().forEach { row ->
                    val ms = row.substringBefore(" ms").toFloatOrNull() ?: return@forEach
                    for (pair in row.split("  ")) {
                        val key = pair.substringBefore('=')
                        if (key !in fields) continue
                        val value = pair.substringAfter('=').toFloatOrNull() ?: continue
                        if (value.isFinite()) points.getOrPut(key) { mutableListOf() }.add(Offset(ms, value))
                    }
                }
                points
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { series = emptyMap() }
    }
    val charts = series
    if (charts == null) { CircularProgressIndicator(); return }
    if (charts.isEmpty()) { Text(stringResource(R.string.launch_report_no_samples)); return }
    val color = glassAccent()
    val marker = MaterialTheme.colorScheme.error
    val from = charts.values.minOf { it.first().x }
    val to = charts.values.maxOf { it.last().x }
    Text(stringResource(R.string.launch_report_chart_time, from.toLong(), to.toLong()), style = MaterialTheme.typography.labelSmall)
    val labels = linkedMapOf(
        "presentFps" to "Vulkan Present · FPS", "p95FrameMs" to "P95 · ms",
        "gpuPct" to "GPU · %", "gpuMHz" to "GPU · MHz", "gpuSensorC" to "GPU · °C",
        "cpuSensorC" to "CPU · °C", "freeRamMiB" to stringResource(R.string.launch_report_free_ram),
        "guestTreeRssKiB" to stringResource(R.string.launch_report_guest_rss),
        "appCpuPctOneCore" to stringResource(R.string.launch_report_app_cpu)
    )
    for ((key, title) in labels) {
        val points = charts[key] ?: continue
        val low = points.minOf { it.y }
        val high = points.maxOf { it.y }
        ReportCard {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Text("%.1f – %.1f".format(low, high), color = glassValueColor(), style = MaterialTheme.typography.labelMedium)
            }
            Canvas(Modifier.fillMaxWidth().padding(14.dp).height(62.dp)) {
                fun x(ms: Float) = (ms - from) / (to - from).coerceAtLeast(1f) * size.width
                for (ms in report.errorTimes) if (ms.toFloat() in from..to) {
                    val pos = x(ms.toFloat())
                    drawLine(marker.copy(alpha = 0.55f), Offset(pos, 0f), Offset(pos, size.height), 1.dp.toPx())
                }
                var last = Offset.Zero
                points.forEachIndexed { i, point ->
                    val y = if (high == low) 0.5f else (high - point.y) / (high - low)
                    val pixel = Offset(x(point.x), (0.05f + y * 0.9f) * size.height)
                    if (i > 0 && point.x - points[i - 1].x <= 3500f) drawLine(color, last, pixel, 2.dp.toPx())
                    else drawCircle(color, 2.dp.toPx(), pixel)
                    last = pixel
                }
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
