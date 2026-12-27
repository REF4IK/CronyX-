package com.winlator.cmod.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.core.BenchmarkCenter
import java.text.DateFormat
import java.util.Date
import org.json.JSONObject
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.BenchmarkHistory
import com.winlator.cmod.core.LaunchReportManager
import kotlinx.coroutines.*
import com.winlator.cmod.ui.components.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.clip

@Composable
internal fun BenchmarkPanel(center: BenchmarkCenter, dismiss: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GameSectionTitle(stringResource(R.string.bench_title))
        Text(center.title, color = Color.White, fontSize = 16.sp)
        if (center.remaining > 0) {
            Text(if (center.remaining > center.duration) stringResource(R.string.bench_countdown, center.remaining - center.duration)
                else stringResource(R.string.bench_left, center.remaining), color = Color.White)
            LinearProgressIndicator(progress = { (1f - center.remaining.toFloat() / center.duration).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth())
            if (center.canSave) Button(onClick = center::finishNow) { Text(btext("Завершить и сохранить", "Finish and save")) }
            Row {
                Button(onClick = dismiss) { Text(stringResource(R.string.bench_resume)) }
                TextButton(onClick = center::cancel) { Text(stringResource(android.R.string.cancel)) }
            }
        } else if (center.available) {
            Button(onClick = { if (center.start()) dismiss() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.bench_start) + " · " + stringResource(R.string.bench_seconds, center.duration))
            }
            if (center.error != 0) Text(stringResource(center.error), color = Color(0xFFFFCA91))
        } else Text(stringResource(R.string.bench_unsupported), color = Color(0xFFFFCA91))
        Text(stringResource(if (center.remaining == 0) R.string.bench_hint else R.string.bench_source), color = Color.LightGray, fontSize = 12.sp)
        center.latest?.let { ResultChart(it) }
    }
}

@Composable
internal fun ShortcutBenchmarkDialog(shortcut: Shortcut, dismiss: () -> Unit, launch: (Int, Int) -> Unit) {
    val context = LocalContext.current
    val key = remember(shortcut) { LaunchReportManager.gameKey(shortcut.container.id, shortcut) }
    val store = remember(key) { BenchmarkHistory(context, key, "${shortcut.container.id}:${shortcut.name}") }
    var seconds by remember(key) { mutableIntStateOf(store.prefs.getInt("duration:$key", 60)) }
    var warmup by remember(key) { mutableIntStateOf(store.prefs.getInt("warmup:$key", 0)) }
    var rows by remember(key) { mutableStateOf(store.load()) }
    var detail by remember(key) { mutableStateOf<JSONObject?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var section by remember { mutableIntStateOf(0) }
    var level by remember { mutableIntStateOf(store.prefs.getInt("level:$key",1)) }
    var hud by remember { mutableStateOf(store.prefs.getBoolean("hud:$key",true)) }
    var alpha by remember { mutableFloatStateOf(store.prefs.getInt("alpha:$key",170).toFloat()) }
    var repeat by remember { mutableIntStateOf(store.prefs.getInt("repeats:$key",1)) }
    val scope = rememberCoroutineScope()
    fun select(item: JSONObject) {
        scope.launch { detail = withContext(Dispatchers.IO) { store.expand(item) } }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                BenchmarkHistory.writer.execute {
                    val updated = store.load()
                    scope.launch {
                        if (updated.firstOrNull()?.optLong("date") != rows.firstOrNull()?.optLong("date")) {
                            section=1; updated.firstOrNull()?.let { select(it) }
                        }
                        rows = updated
                    }
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val back = { if (detail != null) detail = null else dismiss() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(10.dp).widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight(.96f),
            color = MaterialTheme.colorScheme.background, contentColor = glassTitleColor(), shape = RoundedCornerShape(26.dp)) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Speed,null,Modifier.size(44.dp).background(glassAccent().copy(alpha=.14f),RoundedCornerShape(15.dp)).padding(9.dp),tint=glassAccent())
                    Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                        Text(stringResource(R.string.bench_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(shortcut.name, color = glassDescColor(), maxLines = 1, overflow=TextOverflow.Ellipsis, fontSize=13.sp)
                    }
                    TextButton(onClick = back) { Text(stringResource(if (detail == null) R.string.close else R.string.bench_back)) }
                }
                Spacer(Modifier.height(6.dp))
                if (detail == null) BenchTabs(listOf(btext("Новый тест","New test"),btext("История","History")+" · ${rows.size}",btext("Сравнить","Compare")),section) { section=it }
                key(detail,section) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val result = detail
                        if (result != null) ReportView(result,shortcut,store) { rows=store.load(); detail=null; section=1 }
                        else if (section==1) {
                            ImportReport(store) { rows=store.load() }
                            BenchmarkList(rows.sortedByDescending { it.optBoolean("favorite") }, { select(it) }, { confirm = true })
                        } else if (section==2) CompareRuns(rows,store) else {
                            BenchCard {
                            Text(stringResource(R.string.bench_duration),fontWeight=FontWeight.Bold)
                            val times=BenchmarkCenter.durations.take(7).map { if(it<60) stringResource(R.string.bench_seconds,it) else "${it/60} "+btext("мин","min") } + btext("Вручную","Manual")
                            times.chunked(4).forEachIndexed { line, labels ->
                                BenchOptions(labels,BenchmarkCenter.durations.indexOf(seconds)-4*line) { seconds=BenchmarkCenter.durations[it+4*line] }
                            }
                            if(seconds==3600) Text(btext("До остановки, максимум 1 час","Until stopped, up to 1 hour"),color=glassDescColor())
                            else {
                                Text(btext("Повторы","Runs"),fontWeight=FontWeight.SemiBold)
                                BenchOptions(listOf("1×","2×","3×","4×","5×"),repeat-1) { repeat=it+1 }
                            }
                            }
                            BenchCard {
                            Choices(R.string.bench_warmup, BenchmarkCenter.delays, warmup) { warmup = it }
                            Text(stringResource(if (warmup == 0) R.string.bench_manual_hint else R.string.bench_auto_hint), color = glassDescColor(), fontSize = 13.sp)
                            }
                            BenchCard {
                            Text(btext("Сбор данных","Monitoring"),fontWeight=FontWeight.Bold)
                            BenchOptions(listOf(btext("Лёгкий","Light"),btext("Полный","Full"),btext("Эксперт","Expert")),level) { level=it }
                            Text(when(level) {
                                0 -> btext("Кадры, температуры, ОЗУ и заряд.","Frames, temperatures, RAM and battery.")
                                1 -> btext("Также ядра CPU, GPU, энергия и память процессов.","Adds CPU cores, GPU, energy and process memory.")
                                else -> btext("Также ввод-вывод и таймеры Vulkan X11. Возможна дополнительная нагрузка.","Adds I/O and Vulkan X11 timings. May affect performance.")
                            },color=glassDescColor(),fontSize=13.sp)
                            HorizontalDivider(color=glassDescColor().copy(alpha=.2f))
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text(btext("Индикатор поверх игры","Recording overlay"),Modifier.weight(1f)); Switch(hud,{hud=it})
                            }
                            if (hud) { Text(btext("Непрозрачность фона","Background opacity")+" ${(alpha/2.55).toInt()}%"); Slider(alpha,{alpha=it},valueRange=25f..255f) }
                            }
                            Text(stringResource(R.string.bench_unsupported), color = glassDescColor(), fontSize = 12.sp)
                        }
                    }
                }
                if(detail==null && section==0) {
                            GlassSolidPill(onClick = {
                                store.prefs.edit().putInt("duration:$key", seconds).putInt("warmup:$key", warmup)
                                    .putInt("level:$key",level).putInt("repeats:$key",repeat).putBoolean("hud:$key",hud).putInt("alpha:$key",alpha.toInt()).apply()
                                launch(seconds, warmup)
                            }, modifier = Modifier.padding(vertical=8.dp).fillMaxWidth().heightIn(min=50.dp)) {
                                Icon(Icons.Filled.PlayArrow,null)
                                Text(stringResource(R.string.bench_launch),fontWeight=FontWeight.SemiBold)
                            }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.bench_clear)) }, text = { Text(shortcut.name) },
        confirmButton = { TextButton(onClick = { store.clear(); rows = emptyList(); confirm = false }) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) } })
}

@Composable
internal fun BenchCard(content:@Composable ColumnScope.()->Unit) {
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(9.dp),content=content)
    }
}

@Composable private fun Choices(label: Int, options: List<Int>, current: Int, select: (Int) -> Unit) {
    Text(stringResource(label), fontWeight = FontWeight.SemiBold)
    BenchOptions(options.map { if(it==0) stringResource(R.string.bench_manual) else stringResource(R.string.bench_seconds,it) },options.indexOf(current)) { select(options[it]) }
}

@Composable private fun BenchOptions(labels:List<String>,selected:Int,change:(Int)->Unit) {
    Row(horizontalArrangement=Arrangement.spacedBy(5.dp),modifier=Modifier.height(IntrinsicSize.Min)) {
        labels.forEachIndexed { i,text ->
            Surface(selected=i==selected,onClick={change(i)},modifier=Modifier.weight(1f).fillMaxHeight(),
                shape=RoundedCornerShape(14.dp),color=if(i==selected) glassAccent() else glassBadgeFill(),
                contentColor=if(i==selected) Color.White else glassTitleColor()) {
                Box(Modifier.heightIn(min=48.dp),contentAlignment=Alignment.Center) {
                    Text(text,textAlign=TextAlign.Center,fontSize=13.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun BenchmarkList(rows: List<JSONObject>, select: (JSONObject) -> Unit, clear: () -> Unit) {
        if (rows.isEmpty()) BenchCard { Text(stringResource(R.string.bench_empty), color = glassDescColor()) }
        else {
            rows.forEach { row ->
                val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(row.optLong("date")))
                val duration = row.optJSONArray("series")?.length() ?: row.optInt("seconds")
                GlassSurface(Modifier.fillMaxWidth().clip(RoundedCornerShape(GlassTokens.CardRadius)).clickable { select(row) }) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    if (row.optBoolean("partial")) Text(btext("Незавершённый тест","Incomplete run"),color=MaterialTheme.colorScheme.error)
                    if (row.optBoolean("imported")) Text(btext("Импорт","Imported"))
                    Text((if(row.optBoolean("favorite")) "★ " else "") + row.optString("name").ifEmpty { date }+" · ${stringResource(R.string.bench_seconds, duration)}", color = glassDescColor(), fontSize = 12.sp)
                    Text("%.1f FPS   ·   1%% low: %.1f".format(row.optDouble("fps"), row.optDouble("low")), color = glassAccent(),fontSize=18.sp,fontWeight=FontWeight.Bold)
                    Text(row.optString("config"), color = glassValueColor(), fontSize = 12.sp)
                    row.optJSONObject("components")?.let { c ->
                        Text(listOf("CPU", "Driver", "DirectX", "DXVK").map { c.optString(it) }.filter { it.isNotBlank() }.joinToString(" · "), color = glassDescColor(), fontSize = 12.sp)
                    }
                    }
                }
            }
            TextButton(onClick = clear) { Text(stringResource(R.string.bench_clear), color = MaterialTheme.colorScheme.error) }
        }
}

@Composable
internal fun BenchmarkDetail(row: JSONObject, tab: Int) {
    val seconds = row.optJSONArray("series")?.length() ?: 0
    Text(DateFormat.getDateTimeInstance().format(Date(row.optLong("date"))) + " · " + stringResource(R.string.bench_seconds, seconds))
    if (tab==0) BenchCard { ResultChart(row,true) }
    Text("1%% low: %.1f FPS".format(row.optDouble("low")) + if (row.has("frames"))
        "  ·  " + stringResource(R.string.bench_frames, row.optInt("frames"), row.optInt("warmup")) else "")
    Text(stringResource(R.string.bench_source), color = glassDescColor(), fontSize = 12.sp)
    Text(row.optString("config"), color = glassAccent())
    val components = row.optJSONObject("components")
    if (tab==9 && components != null) {
        Text(stringResource(R.string.bench_config), fontWeight = FontWeight.Bold)
        val emulators = listOf("Box64","FEXCore","Cross86")
        val active = components.optString("CPU").lowercase()
        fun unused(k:String) = k in emulators && !active.contains(k.lowercase().take(3))
        var other=false
        for (key in components.keys().asSequence().sortedBy { unused(it) }) {
            if (unused(key) && !other) { other=true; Text(btext("Другие профили","Other presets"),fontWeight=FontWeight.Bold) }
            Row(Modifier.fillMaxWidth()) {
                Text(key, Modifier.weight(.4f), color = glassDescColor(), fontSize = 13.sp)
                Text(components.optString(key), Modifier.weight(.6f), fontSize = 13.sp)
            }
        }
    }
    if (tab !in 3..7) return
    Text(stringResource(R.string.bench_sensors), fontWeight = FontWeight.Bold)
    val samples = row.optJSONArray("samples")
    if (samples == null) { Text(stringResource(R.string.bench_na)); return }
    val total = samples.optJSONObject(0)?.optInt("total") ?: 0
    val metrics = when(tab) {
        3 -> listOf("load" to "%", "appCpuPctOneCore" to "%", "appThreads" to "") + (0..31).flatMap { i -> listOf("core$i" to "%", "cpu${i}MHz" to "MHz") }.filter { (k,_) -> (0 until samples.length()).any { samples.optJSONObject(it)?.has(k)==true } }
        4 -> listOf("gpuMHz" to "MHz","gpuPct" to "%","easuMs" to "ms","sceneMs" to "ms","effectsMs" to "ms","fgMs" to "ms")
        5 -> listOf("ram" to "MiB","freeRamMiB" to "MiB","appRssKiB" to "KiB","guestTreeRssKiB" to "KiB","nativeHeapMiB" to "MiB","javaHeapMiB" to "MiB","swapFreeKiB" to "KiB","appSwapKiB" to "KiB","appPeakRssKiB" to "KiB")
        6 -> listOf("cpu" to "°C","battery" to "°C","gpu" to "°C","thermalStatus" to "","headroom" to "")
        else -> listOf("charge" to "%","watts" to "W","volts" to "V","mA" to "mA","plugged" to "")
    }
    val labels = androidx.compose.ui.res.stringArrayResource(R.array.bench_metrics)
    metrics.forEach { (field, unit) ->
        val points = remember(row, field) {
            (0 until samples.length()).mapNotNull { i ->
                val s = samples.optJSONObject(i) ?: return@mapNotNull null
                val value = s.optDouble(field).takeIf { it.isFinite() } ?: return@mapNotNull null
                s.optInt("t") to value
            }
        }
        BenchCard {
            val pos=listOf("cpu","battery","gpu","ram","load","charge","gpuMHz").indexOf(field)
            Text((labels.getOrNull(pos) ?: metricTitle(field)) + if (field == "ram" && total > 0) " · $total MiB" else "", fontWeight = FontWeight.Medium)
            val sourceKey=when(field) { "cpu" -> "cpuC"; "gpu" -> "gpuC"; else -> field }
            val source=row.optJSONObject("sources")?.optString("sensor.$sourceKey").orEmpty()
            if (source.isNotEmpty()) Text(if (source.startsWith("KGSL")) btext("KGSL · оценка занятости GPU",source) else source,
                color=glassDescColor(),fontSize=12.sp)
            if (points.isEmpty()) Text(stringResource(R.string.bench_na), color = glassDescColor())
            else {
                val values = points.map { it.second }
                val min = values.minOrNull()!!
                val max = values.maxOrNull()!!
                val color=glassAccent()
                Text("%.1f → %.1f %s".format(values.first(), values.last(), unit), color = color)
                val axis=remember(points,unit,color) { BenchAxis(values,unit,color) }
                BenchAxes(Modifier.fillMaxWidth().height(126.dp),axis,(seconds-1).coerceAtLeast(0).toFloat(),compact=true) {
                Canvas(Modifier.fillMaxSize()) {
                    val dx = size.width / (seconds - 1).coerceAtLeast(1)
                    var previous = Offset.Zero
                    points.forEachIndexed { i, (second, value) ->
                        if(second !in 0 until seconds) return@forEachIndexed
                        val p = Offset(second * dx, size.height * axis.y(value))
                        if (i > 0 && points[i - 1].first == second - 1) drawLine(color, previous, p, 2.dp.toPx())
                        else drawCircle(color, 1.5.dp.toPx(), p)
                        previous = p
                    }
                }
                }
                Text(stringResource(R.string.bench_stats, min, values.average(), max), fontSize = 12.sp, color = glassDescColor())
            }
        }
    }
}

@Composable
internal fun ResultChart(row: JSONObject, themed:Boolean=false) {
    val series = row.optJSONArray("series") ?: return
    val values = remember(row) { List(series.length()) { series.optInt(it) } }
    val peak = values.maxOrNull() ?: return
    val accent = if(themed) glassAccent() else Color(0xFF72E1D2)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text("%.1f FPS".format(row.optDouble("fps")), color = accent, fontSize = 21.sp)
        Text(stringResource(R.string.bench_ms, row.optDouble("ms")), color = if(themed) glassTitleColor() else Color.White, fontSize = 13.sp)
    }
    val axis=remember(values,accent) { BenchAxis(values.map(Int::toDouble),"FPS",accent,zero=true) }
    BenchAxes(Modifier.fillMaxWidth().height(146.dp).background(accent.copy(alpha=.07f)),axis,values.lastIndex.toFloat(),compact=true) {
    Canvas(Modifier.fillMaxSize()) {
        val dx = size.width / values.lastIndex.coerceAtLeast(1)
        values.forEachIndexed { i, fps ->
            val x = i * dx
            drawLine(accent, Offset(x, size.height), Offset(x, size.height * axis.y(fps.toDouble())), minOf(dx * .8f,8.dp.toPx()))
        }
    }
    }
    Text(stringResource(R.string.bench_range, values.minOrNull() ?: 0, peak), color = if(themed) glassDescColor() else Color.LightGray, fontSize = 12.sp)
}
