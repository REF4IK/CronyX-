package com.winlator.cmod.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.winlator.cmod.R
import com.winlator.cmod.core.LaunchReportManager
import com.winlator.cmod.core.LaunchReportStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch

private val logErrors = Regex("(?i)\\b(err|error|fatal|exception|failed)\\b|E/")
private val logWarnings = Regex("(?i)\\b(warn|warning|fixme)\\b|W/")

@Composable
internal fun LaunchReportViewer(id: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember(id) { mutableStateOf(emptyList<String>()) }
    var selected by rememberSaveable(id) { mutableStateOf("report.txt") }
    var fragment by remember(id) { mutableStateOf<LaunchReportStore.Fragment?>(null) }
    var loadedFile by remember(id) { mutableStateOf<String?>(null) }
    var loadedFromStart by remember(id) { mutableStateOf(false) }
    var query by rememberSaveable(id) { mutableStateOf("") }
    var fromStart by rememberSaveable(id) { mutableStateOf(false) }
    var wrap by rememberSaveable(id) { mutableStateOf(true) }
    var follow by rememberSaveable(id) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var hit by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val horizontal = rememberScrollState()
    val lines = remember(fragment) { fragment?.text?.lines() ?: emptyList() }
    val matches = remember(lines, query) {
        if (query.isBlank()) emptyList() else lines.indices.filter { lines[it].contains(query, ignoreCase = true) }
    }

    fun error() { Toast.makeText(context, R.string.launch_report_error, Toast.LENGTH_LONG).show() }

    LaunchedEffect(id, selected, fromStart, refresh) {
        loading = true
        failed = false
        if (loadedFile != selected || loadedFromStart != fromStart) fragment = null
        try {
            files = LaunchReportManager.files(context, id).await()
            fragment = LaunchReportManager.read(context, id, selected, fromStart).await()
            loadedFile = selected
            loadedFromStart = fromStart
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = true }
        finally { loading = false }
    }
    LaunchedEffect(follow, id, selected, fromStart) {
        while (follow) { delay(2000); refresh++ }
    }
    LaunchedEffect(query, selected, fromStart) { hit = 0 }
    LaunchedEffect(fragment, follow) {
        if (follow && !fromStart && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex)
    }
    LaunchedEffect(hit, query, matches) {
        if (matches.isNotEmpty()) list.animateScrollToItem(matches[hit.coerceIn(matches.indices)])
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.97f).fillMaxHeight(0.95f), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.close)) }
                    Text(stringResource(R.string.launch_report_view_files), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = { refresh++ }, enabled = !loading) { Icon(Icons.Filled.Refresh, stringResource(R.string.launch_report_refresh)) }
                }
                ReportPicker(stringResource(R.string.launch_report_file), selected, files.map { it to it }, onSelect = { selected = it; follow = false })
                OutlinedTextField(
                    value = query, onValueChange = { query = it; follow = false }, singleLine = true,
                    label = { Text(stringResource(R.string.launch_report_search)) }, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (matches.isEmpty()) "0" else "${hit.coerceIn(matches.indices) + 1}/${matches.size}")
                            IconButton(onClick = { hit = (hit - 1 + matches.size) % matches.size }, enabled = matches.isNotEmpty()) {
                                Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.launch_report_previous_match))
                            }
                            IconButton(onClick = { hit = (hit + 1) % matches.size }, enabled = matches.isNotEmpty()) {
                                Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.launch_report_next_match))
                            }
                        }
                    }
                )
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = fromStart, onClick = { fromStart = !fromStart; follow = false }, label = {
                        Text(stringResource(if (fromStart) R.string.launch_report_head else R.string.launch_report_tail))
                    })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = wrap, onClick = { wrap = !wrap }, label = { Text(stringResource(R.string.launch_report_wrap)) })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = follow, onClick = { follow = !follow; fromStart = false }, label = { Text(stringResource(R.string.launch_report_follow)) })
                    IconButton(onClick = {
                        fragment?.let { part ->
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText(selected, part.text))
                            Toast.makeText(context, R.string.launch_report_copied, Toast.LENGTH_SHORT).show()
                        }
                    }, enabled = fragment != null && !loading) { Icon(Icons.Filled.ContentCopy, stringResource(R.string.launch_report_copy_fragment)) }
                    IconButton(onClick = {
                        if (!busy) {
                            busy = true
                            val name = selected
                            scope.launch {
                                try {
                                    val file = LaunchReportManager.exportFile(context, id, name).await()
                                    val uri = FileProvider.getUriForFile(context, context.packageName + ".tileprovider", file)
                                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        clipData = ClipData.newRawUri(name, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }, context.getString(R.string.launch_report_share_file)))
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) { error() }
                                finally { busy = false }
                            }
                        }
                    }, enabled = fragment != null && !busy && !loading) { Icon(Icons.Filled.Share, stringResource(R.string.launch_report_share_file)) }
                }
                Text(stringResource(R.string.launch_report_search_scope), style = MaterialTheme.typography.labelSmall)
                fragment?.let { part ->
                    if (part.clipped) Text(stringResource(R.string.launch_report_fragment_limit, part.totalBytes / 1024), style = MaterialTheme.typography.labelSmall)
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        loading && fragment == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        failed -> Text(stringResource(R.string.launch_report_error))
                        else -> LazyColumn(
                            state = list,
                            modifier = Modifier.fillMaxSize().then(if (wrap) Modifier else Modifier.horizontalScroll(horizontal))
                        ) {
                            itemsIndexed(lines) { index, line ->
                                val color = when {
                                    line.contains(logErrors) -> MaterialTheme.colorScheme.error
                                    line.contains(logWarnings) -> if (MaterialTheme.colorScheme.background.red < 0.5f) Color(0xFFFFC56B) else Color(0xFF805300)
                                    else -> MaterialTheme.colorScheme.onSurface
                                }
                                val highlight = MaterialTheme.colorScheme.tertiaryContainer
                                val text = remember(line, query, highlight) {
                                    buildAnnotatedString {
                                        append(line)
                                        if (query.isNotBlank()) {
                                            var at = line.indexOf(query, ignoreCase = true)
                                            while (at >= 0) {
                                                addStyle(SpanStyle(background = highlight), at, at + query.length)
                                                at = line.indexOf(query, at + query.length, ignoreCase = true)
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text, color = color, fontFamily = FontFamily.Monospace, fontSize = 12.sp, softWrap = wrap,
                                    modifier = Modifier.background(if (matches.isNotEmpty() && index == matches[hit.coerceIn(matches.indices)]) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).padding(vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
