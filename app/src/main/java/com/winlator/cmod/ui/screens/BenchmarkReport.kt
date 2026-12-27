package com.winlator.cmod.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.BenchmarkHistory
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.*
import com.winlator.cmod.ui.components.*

private val mint:Color @Composable get() = glassAccent()
private val amber:Color @Composable get() = if(glassIsDark()) Color(0xFFFFBE74) else Color(0xFF934900)
@Composable internal fun btext(ru:String,en:String) = if (LocalConfiguration.current.locales[0].language=="ru") ru else en

@Composable internal fun BenchTabs(labels:List<String>,selected:Int,change:(Int)->Unit) {
    val scroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(vertical=5.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i,label ->
            GlassChip(label,modifier=Modifier.heightIn(min=48.dp),onClick={change(i)},accent=i==selected)
        }
    }
}

@Composable internal fun metricTitle(k:String):String = when(k) {
    "sceneMs" -> btext("Композиция с фильтром","Composition including filter")
    "effectsMs" -> btext("Эффекты и копирование","Effects and copy")
    "easuMs" -> "FSR · EASU"
    "fgMs" -> "Frame Generation / frame"
    "gpuPct" -> "GPU %"
    "guestTreeRssKiB" -> btext("Процессы Wine · сумма RSS","Wine processes · summed RSS")
    "appCpuPctOneCore" -> btext("CronyX · 100% = одно ядро","CronyX · 100% = one core")
    "plugged" -> btext("Питание · 0 = батарея","Power source · 0 = battery")
    "thermalStatus" -> "Android Thermal Status (0–6)"
    else -> k.replace(Regex("([a-z])([A-Z])"),"$1 $2").replaceFirstChar { it.uppercase() }
}

private fun JSONObject.num(k:String) = optDouble(k).takeIf { it.isFinite() }?.let { "%.2f".format(it) } ?: "—"
private fun JSONObject.valuesFor(k:String):List<Double> {
    val a=optJSONArray(k) ?: return emptyList()
    return List(a.length()) { a.optDouble(it,0.0) }
}
private fun JSONObject.samples():List<JSONObject> {
    val a=optJSONArray("samples") ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}
private fun JSONObject.metric(k:String) = samples().mapNotNull { it.optDouble(k).takeIf(Double::isFinite) }

@Composable internal fun ReportView(row:JSONObject, shortcut:Shortcut, store:BenchmarkHistory, back:()->Unit) {
    if (!row.has("series")) { Text(btext("Файл отчёта недоступен","Report file unavailable")); return }
    var tab by remember { mutableIntStateOf(0) }
    val fps=remember { row.valuesFor("series") }
    if(fps.isEmpty()) return
    val tabs = btext("Обзор|FPS|Время кадра|CPU|GPU|ОЗУ|Нагрев|Энергия|События|Компоненты|Экспорт и профиль",
        "Overview|FPS|Frametime|CPU|GPU|RAM|Heat|Energy|Events|Components|Export and profile").split('|')
    if(row.optBoolean("partial")) Text(btext("Незавершённый замер","Incomplete run"),color=amber)
    BenchTabs(tabs,tab) { tab=it }
    if (tab==10) { ReportActions(row,shortcut,store,back); return }
    if(tab==0) {
        BenchmarkDetail(row,tab)
        SaveHtml(row,shortcut)
    } else Text("${row.num("fps")} FPS    ·    1% low ${row.num("low")}",color=mint,fontSize=18.sp)
    if (tab in 1..8) InteractiveTrace(row,tab)
    if (tab==0 || tab==1) {
        Text(btext("Вход X11 / Wayland","X11 / Wayland input")+": "+if(row.optDouble("inputFPS",0.0)>0) row.num("inputFPS")+" FPS" else "—")
        Text(btext("Без генерации: ","Original presents: ")+row.num("originalFPS")+" FPS   ·   FG: "+row.optString("generatedCount","—"))
        Text(btext("Подтверждено дисплеем (оценка)","Display feedback (estimate)")+": "+if(row.has("displayed")) "%.1f FPS".format(row.optDouble("displayed")/fps.size) else "—")
        Text(btext("Начало / середина / конец","First / middle / last third")+": ${row.num("early")} / ${row.num("middle")} / ${row.num("late")} FPS")
        val thermal = remember { row.metric("thermalStatus") }
        val clocks = remember { row.metric("gpuMHz") }
        if(thermal.size>2 && thermal.last()>thermal.first() && thermal.last()>=2 && clocks.size>2 && clocks.last()<clocks.first() && row.optDouble("late")<.9*row.optDouble("early"))
            Text(btext("Возможно тепловое ограничение: статус Android ухудшился, частота GPU и FPS упали. Сравните одинаковые сцены.","Possible thermal limiting: Android status worsened while GPU clock and FPS fell. Compare matching scenes."),color=amber)
        val memory=remember { row.metric("appRssKiB") }
        if(memory.size>1) Text("Δ RSS · %.1f MiB".format((memory.last()-memory.first())/1024))
        if(memory.size>=60 && memory.last()>memory.first()*1.2 && memory.chunked(15).map { it.average() }.zipWithNext().all { it.second>it.first }) Text(btext("Устойчивый рост RSS. Проверьте повторным тестом.","Sustained RSS growth. Repeat the test to confirm."),color=amber)
    }
    if(tab==1) {
        Text("Median ${row.num("median")}  ·  σ ${row.num("sigma")} FPS")
        val stability=100*(1-row.optDouble("sigma")/row.optDouble("fps"))
        if(stability.isFinite()) Text(btext("Стабильность","Stability")+" %.1f%%  ·  max(0, 1 − σ/AVG)".format(stability.coerceAtLeast(0.0)))
        val limits=listOf(0,15,30,45,60,90,120)
        limits.forEachIndexed { i,lo ->
            val hi=limits.getOrNull(i+1) ?: Int.MAX_VALUE
            val ratio=fps.count { it>=lo && it<hi }.toFloat()/fps.size
            Text((if (hi==Int.MAX_VALUE) "$lo+" else "$lo–${hi-1}")+" FPS   %.1f%%".format(ratio*100))
            LinearProgressIndicator(progress={ratio},modifier=Modifier.fillMaxWidth(),color=mint)
        }
        for(v in listOf(30,45,60)) Text("≥ $v FPS   %.1f%%".format(fps.count { it>=v }*100.0/fps.size))
    }
    if(tab==2 || tab==8) {
        Text("5% low ${row.num("low5")}   ·   0.1% low ${row.num("low01")}")
        if(!row.has("low01")) Text(btext("Для 0,1% low нужно 1000 интервалов.","0.1% low needs 1000 intervals."),color=amber)
        Text("P50 / P95 / P99 / P99.9 (ms)\n"+listOf("p50","p95","p99","p999").joinToString("  /  ") { row.num(it) })
        Text("MAX ${row.num("worst")} ms    ·    AVG ${row.num("ms")} ms")
        Text(btext("Задержки","Stutters")+" ≥ ${row.num("threshold")} ms: ${row.optString("stutters","—")}    ·    ≥ 500 ms: ${row.optString("freezes","—")}")
        if(tab==8) Events(row,fps)
    }
    if(tab==7) {
        Text("${row.num("power")} W · ${row.num("wh")} Wh · ${row.num("efficiency")} FPS/W")
        Text(btext("Оценка всего устройства при разряде. Нужны показания мощности за ≥90% теста.","Device estimate while discharging. Requires ≥90% power coverage."),color=glassDescColor())
        val charge=remember { row.metric("charge") }
        if(charge.size>1) Text("Δ %.1f %%/h".format((charge.last()-charge.first())*3600/fps.size))
    }
    if(tab in 3..7 || tab==9) BenchmarkDetail(row,tab)
}

@Composable private fun Events(row:JSONObject,fps:List<Double>) {
    val events=row.optJSONArray("events") ?: return
    val samples=remember { row.samples() }
    var limit by remember { mutableIntStateOf(15) }
    var index by remember { mutableIntStateOf(-1) }
    Text(btext("Порог: максимум из 50 мс и двух медианных интервалов. Первые 500 событий.","Threshold: larger of 50 ms or twice the median. First 500 events."),fontSize=12.sp)
    for(i in 0 until min(limit,events.length())) {
        val e=events.optJSONArray(i) ?: continue
        val ms=e.optDouble(0); val gap=e.optDouble(1)
        val second=(ms/1000).toInt()
        Text("%02d:%06.3f   ·   %.1f ms".format(second/60,ms/1000%60,gap)+(if(e.optInt(2)==1) "  ·  ∅ FPS" else ""),
            Modifier.fillMaxWidth().clickable { index=if(index==i) -1 else i }.padding(8.dp),color=if(gap>=500) Color(0xFFFF8980) else amber)
        if(index==i) {
            Text("FPS ${fps.getOrNull(second-1) ?: "—"} → ${fps.getOrNull(((ms+gap)/1000).toInt()+1) ?: "—"}")
            samples.minByOrNull { abs(it.optInt("t")-second) }?.let { s -> Text("t=${s.optInt("t")} s   "+listOf("load","gpuMHz","cpu","battery","ram","read_bytes","write_bytes").filter(s::has).joinToString(" · ") { "$it ${s.num(it)}" }) }
        }
    }
    if(limit<events.length()) TextButton(onClick={limit+=20}) { Text("+20",color=mint) }
}

@Composable private fun InteractiveTrace(row:JSONObject,tab:Int) {
    val keys=when(tab) {
        2,8 -> listOf("peaks","series","input","generated")
        3 -> listOf("load","appCpuPctOneCore","series")
        4 -> listOf("gpuMHz","gpuPct","sceneMs","fgMs","series")
        5 -> listOf("ram","appRssKiB","guestTreeRssKiB","series")
        6 -> listOf("cpu","gpu","battery","thermalStatus","series")
        7 -> listOf("watts","charge","battery","series")
        else -> listOf("series","input","generated","peaks")
    }
    val samples=remember(row) { row.samples().associateBy { it.optInt("t") } }
    val n=row.getJSONArray("series").length()
    fun series(k:String) = List(n) { i -> row.optJSONArray(k)?.optDouble(i) ?: samples[i]?.optDouble(k) ?: Double.NaN }
    var selected by remember(tab) { mutableIntStateOf(0) }
    var overlay by remember(tab) { mutableIntStateOf(0) }
    val data=remember(tab,selected) { series(keys[selected]) }
    val other=remember(tab,overlay) { if(overlay>0) series(keys[overlay-1]) else emptyList() }
    var full by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }; var left by remember { mutableFloatStateOf(0f) }
    var at by remember { mutableIntStateOf(0) }
    val span=(n-1).coerceAtLeast(1)/zoom
    val names=keys.map { when(it) { "series"->"FPS"; "peaks"->btext("Пик времени кадра","Peak frame time"); "input"->"Input FPS"; "generated"->"FG FPS"; else->metricTitle(it) } }
    fun unit(k:String)=when(k) {
        "series","input","generated" -> "FPS"
        "load","appCpuPctOneCore","gpuPct","charge" -> "%"
        "cpu","gpu","battery" -> "°C"
        "ram" -> "MiB"
        "appRssKiB","guestTreeRssKiB" -> "KiB"
        "gpuMHz" -> "MHz"
        "watts" -> "W"
        "thermalStatus" -> ""
        else -> "ms"
    }
    val axis=remember(tab,selected) { BenchAxis(data,unit(keys[selected]),Color(0xFF76E2D4)) }
    val second=remember(tab,overlay) { if(overlay>0) BenchAxis(other,unit(keys[overlay-1]),Color(0xFFFFBE74)) else null }
    BenchTabs(names,selected) { selected=it }
    BenchTabs(listOf(btext("Наложить","Overlay"))+names,overlay) { overlay=it }
    val view: @Composable ()->Unit = {
        Text("%d:%02d  ·  ".format(at/60,at%60)+names[selected]+": "+data[at].fmt()+" "+axis.unit,color=mint)
        if(second!=null) Text("↗ ${names[overlay-1]}: ${other[at].fmt()} ${second.unit}",color=amber)
        BenchAxes(Modifier.fillMaxWidth().height(if(full) 290.dp else 204.dp).background(Color(0xFF071322),RoundedCornerShape(14.dp)),
            axis,min(n-1f,left+span),left,second) {
        Canvas(Modifier.fillMaxSize()
            .pointerInput(n) { detectTransformGestures { center,pan,z,_ ->
                val before=(n-1)/zoom; zoom=(zoom*z).coerceIn(1f,max(1f,n/4f)); val after=(n-1)/zoom
                left=(left+((before-after)*center.x-pan.x*after)/size.width).coerceIn(0f,max(0f,n-1-after))
            } }.pointerInput(left,span) { detectTapGestures { at=(left+it.x*span/size.width).roundToInt().coerceIn(0,n-1) } }) {
            fun x(i:Int)=(i-left)*size.width/span
            for(i in ceil(left).toInt()..min(n-1,(left+span).toInt())) {
                val warning=when { (row.optJSONArray("peaks")?.optDouble(i) ?: 0.0)>=500 -> Color.Red
                    (samples[i]?.optInt("thermalStatus") ?: 0)>=3 -> Color.Yellow; else -> null }
                if(warning!=null) drawLine(warning,Offset(x(i),0f),Offset(x(i),10.dp.toPx()),2.dp.toPx())
            }
            fun plot(values:List<Double>,scale:BenchAxis) {
                val color=scale.color
                var prev:Offset?=null
                for(i in ceil(left).toInt()..min(n-1,(left+span).toInt())) {
                    if(!values[i].isFinite()) { prev=null; continue }
                    val p=Offset(x(i),size.height*scale.y(values[i]))
                    prev?.let { drawLine(color,it,p,1.6.dp.toPx()) } ?: drawCircle(color,2.dp.toPx(),p); prev=p
                }
            }
            plot(data,axis); if(second!=null) plot(other,second)
            if(x(at) in 0f..size.width) drawLine(Color.White,Offset(x(at),0f),Offset(x(at),size.height),1.dp.toPx())
        }
        }
        Text(btext("Касание: точка · Щипок: масштаб","Tap a point · Pinch to zoom"),fontSize=12.sp,color=glassDescColor())
        Row { TextButton(onClick={ full=!full }) { Text(if(full) "↙" else "⛶",color=mint) }; TextButton(onClick={ zoom=1f; left=0f }) { Text("1×",color=mint) } }
    }
    if(full) Dialog({full=false},properties=DialogProperties(usePlatformDefaultWidth=false)) { Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).padding(12.dp)) { view() } } else view()
}

private fun Double.fmt()=if(isFinite()) "%.2f".format(this) else "—"

@Composable internal fun CompareRuns(rows:List<JSONObject>,store:BenchmarkHistory) {
    if(rows.size<2) { Text(btext("Нужны два результата","Two results required")); return }
    var a by remember(rows) { mutableIntStateOf(1) }; var b by remember(rows) { mutableIntStateOf(0) }
    val titles=rows.mapIndexed { i,r -> "#${i+1} ${r.optString("name")} ${r.num("fps")} FPS" }
    Text("A"); BenchTabs(titles,a) { a=it }; Text("B"); BenchTabs(titles,b) { b=it }
    if(a==b) return
    val pair by produceState<Pair<JSONObject,JSONObject>?>(null,a,b,rows) { value=null; value=withContext(Dispatchers.IO) { store.expand(rows[a]) to store.expand(rows[b]) } }
    val (x,y)=pair ?: return
    for(r in listOf(x,y)) Text(r.optString("config"),color=glassDescColor())
    val diffs = listOf(x,y).flatMap { it.optJSONObject("components")?.keys()?.asSequence()?.toList().orEmpty() }.distinct().mapNotNull { k ->
        val v=x.optJSONObject("components")?.optString(k); val w=y.optJSONObject("components")?.optString(k)
        if(v==w) null else "$k: ${v ?: "—"} → ${w ?: "—"}"
    }
    if(diffs.size>1 || x.optBoolean("partial") || y.optBoolean("partial") || x.optString("config")!=y.optString("config") || x.optJSONArray("series")?.length()!=y.optJSONArray("series")?.length()) Text(btext("Условия различаются. Нельзя приписать разницу одному компоненту.","Conditions differ. Changes cannot be attributed to one component."),color=amber)
    for(k in listOf("fps","originalFPS","low","low01","ms","p99","freezes","power","efficiency","cpu","gpu","battery","ram")) {
        fun value(r:JSONObject)=if(r.has(k)) r.optDouble(k) else r.metric(k).average()
        val v=value(x); val w=value(y); if(!v.isFinite() || !w.isFinite()) continue
        val delta=if(v==0.0 || k in listOf("cpu","gpu","battery")) "%+.1f".format(w-v) else "%+.1f%%".format((w/v-1)*100)
        Text("$k   ${v.fmt()} → ${w.fmt()}    $delta",color=when { v==w -> glassTitleColor(); (w>v)==(k in listOf("fps","originalFPS","low","low01","efficiency")) -> mint; else -> amber })
    }
    diffs.forEach { Text(it,fontSize=13.sp) }
}
