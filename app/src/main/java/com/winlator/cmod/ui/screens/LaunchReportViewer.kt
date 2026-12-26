package com.winlator.cmod.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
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
import com.winlator.cmod.core.LaunchReportLogRouter.Folder
import com.winlator.cmod.core.LaunchReportStore
import com.winlator.cmod.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch

private val logErrors = Regex("(?i)\\b(err|error|fatal|exception|failed)\\b|E/")
private val logWarnings = Regex("(?i)\\b(warn|warning|fixme)\\b|W/")

@Composable
internal fun LaunchReportViewer(id: String, initialFile: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember(id) { mutableStateOf(emptyList<String>()) }
    var selected by rememberSaveable(id, initialFile) { mutableStateOf(initialFile) }
    var picking by rememberSaveable(id) { mutableStateOf(false) }
    var searching by rememberSaveable(id) { mutableStateOf(false) }
    fun back() {
        when {
            picking -> picking = false
            searching -> searching = false
            else -> onDismiss()
        }
    }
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
        if (matches.isNotEmpty() && !follow) list.animateScrollToItem(matches[hit.coerceIn(matches.indices)])
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassSurface(Modifier.padding(8.dp).widthIn(max = 1080.dp).fillMaxWidth().fillMaxHeight(0.97f)) {
            Column(Modifier.padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassRoundIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.close), tint = glassValueColor(), onClick = ::back)
                    if (picking) Text(stringResource(R.string.launch_report_files), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    else {
                        Row(Modifier.weight(1f).clip(GlassFieldShape).clickable { picking = true }.padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(Folder.of(selected).label()), color = glassDescColor(), style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(selected, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.Filled.ExpandMore, stringResource(R.string.launch_report_files), tint = glassAccent())
                        }
                        GlassRoundIconButton(Icons.Filled.Search, stringResource(R.string.launch_report_search),
                            tint = if (searching || query.isNotEmpty()) glassAccent() else glassValueColor()) { searching = !searching }
                    }
                    GlassRoundIconButton(Icons.Filled.Refresh, stringResource(R.string.launch_report_refresh), enabled = !loading) { refresh++ }
                }
                if (picking) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (files.isEmpty()) Text(stringResource(if (failed) R.string.launch_report_error else R.string.launch_report_files))
                        ReportFolders(files, selected) { name ->
                            picking = false
                            if (name != selected) {
                                selected = name
                                follow = false
                                fragment = null
                                query = ""
                                searching = false
                                scope.launch { list.scrollToItem(0); horizontal.scrollTo(0) }
                            }
                        }
                    }
                    return@Column
                }
                if (searching) OutlinedTextField(
                    value = query, onValueChange = { query = it; follow = false }, singleLine = true,
                    shape = GlassFieldShape, colors = glassFieldColors(),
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
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassChip(stringResource(if (fromStart) R.string.launch_report_head else R.string.launch_report_tail),
                        onClick = { fromStart = !fromStart; follow = false }, icon = Icons.Filled.SwapVert)
                    GlassChip(stringResource(R.string.launch_report_wrap), accent = wrap, onClick = { wrap = !wrap })
                    GlassChip(stringResource(R.string.launch_report_follow), accent = follow, onClick = { follow = !follow; fromStart = false })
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
                                        type = if (name.endsWith(".csv")) "text/csv" else "text/plain"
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
                if (searching) Text(stringResource(R.string.launch_report_search_scope), style = MaterialTheme.typography.labelSmall, color = glassDescColor())
                fragment?.let { part ->
                    if (part.clipped) Text(stringResource(R.string.launch_report_fragment_limit, part.totalBytes / 1024), style = MaterialTheme.typography.labelSmall)
                }
                Box(Modifier.padding(top = 6.dp).weight(1f).fillMaxWidth().clip(GlassFieldShape).background(glassSheetFill()).padding(10.dp)) {
                    when {
                        loading && fragment == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        failed -> Text(stringResource(R.string.launch_report_error))
                        else -> LazyColumn(
                            state = list,
                            modifier = Modifier.fillMaxSize().then(if (wrap) Modifier else Modifier.horizontalScroll(horizontal))
                        ) {
                            itemsIndexed(lines) { index, line ->
                                val color = when {
                                    line.startsWith("NOISE ") || line.startsWith("INFO ") -> glassDescColor()
                                    line.startsWith("WARNING ") -> if (glassIsDark()) Color(0xFFFFC56B) else Color(0xFF805300)
                                    line.startsWith("CRITICAL ") -> MaterialTheme.colorScheme.error
                                    line.contains(logErrors) -> MaterialTheme.colorScheme.error
                                    line.contains(logWarnings) -> if (glassIsDark()) Color(0xFFFFC56B) else Color(0xFF805300)
                                    else -> glassTitleColor()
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
