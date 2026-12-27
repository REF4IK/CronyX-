package com.winlator.cmod.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.BenchmarkHistory
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import com.winlator.cmod.R
import com.winlator.cmod.ui.components.*

private val formats=mapOf("PNG" to "image/png","CSV" to "text/csv","JSON" to "application/json","HTML" to "text/html")
private val accent:Color @Composable get()=glassAccent()

@Composable internal fun SaveHtml(row:JSONObject,shortcut:Shortcut) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val success=btext("HTML-отчёт сохранён","HTML report saved")
    val failure=btext("Не удалось сохранить отчёт","Could not save report")
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        if(uri!=null) scope.launch {
            busy=true
            val ok=withContext(Dispatchers.IO) { runCatching {
                val page=htmlReport(ctx,publicReport(row),shortcut.name)
                checkNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(page) }
            }.isSuccess }
            busy=false
            Toast.makeText(ctx,if(ok) success else failure,Toast.LENGTH_LONG).show()
        }
    }
    GlassSolidPill(onClick={save.launch("CronyX-${row.optLong("date")}.html")},modifier=Modifier.fillMaxWidth(),enabled=!busy) {
        Text(if(busy) btext("Сохранение…","Saving…") else btext("Сохранить HTML-отчёт","Save HTML report"))
    }
    Text(btext("Графики и статистика в одном файле. Откройте его в браузере без интернета.","Open the file offline in a browser to explore charts and statistics."),color=glassDescColor(),style=MaterialTheme.typography.bodySmall)
}

@Composable internal fun ImportReport(store:BenchmarkHistory, reload:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val failure=btext("Не удалось прочитать отчёт","Cannot read report")
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) scope.launch {
            val ok=withContext(Dispatchers.IO) { runCatching {
                val text=checkNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { reader ->
                    val block=CharArray(8192)
                    buildString { while(true) { val n=reader.read(block); if(n<0) break; require(length+n<=12_000_000); append(block,0,n) } }
                }
                val row=JSONObject(text)
                require(row.optInt("format")==1 && row.getJSONArray("series").length() in 1..3600)
                require(row.getDouble("fps").isFinite() && row.getDouble("ms").isFinite())
                require((row.optJSONArray("samples")?.length() ?: 0)<=3601 && (row.optJSONArray("events")?.length() ?: 0)<=500)
                row.remove("profile"); row.remove("favorite"); row.remove("stored")
                row.put("originalDate",row.optLong("date")).put("date",System.currentTimeMillis()).put("imported",true)
                store.save(row)
            }.isSuccess }
            if(ok) reload() else Toast.makeText(context,failure,Toast.LENGTH_LONG).show()
        }
    }
    TextButton(onClick={picker.launch(arrayOf("application/json","text/plain"))}) { Text(btext("Импорт JSON","Import JSON"),color=accent) }
}

@Composable internal fun ReportActions(row:JSONObject,shortcut:Shortcut,store:BenchmarkHistory,back:()->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var name by remember { mutableStateOf(row.optString("name")) }
    var note by remember { mutableStateOf(row.optString("note")) }
    var favorite by remember { mutableStateOf(row.optBoolean("favorite")) }
    var confirm by remember { mutableIntStateOf(0) }
    val failure=btext("Не удалось подготовить файл","Could not prepare file")
    SaveHtml(row,shortcut)
    val colors=glassFieldColors()
    OutlinedTextField(name,{name=it.take(80)},label={Text(btext("Название","Name"))},colors=colors,singleLine=true)
    OutlinedTextField(note,{note=it.take(600)},label={Text(btext("Сцена и заметки","Scene and notes"))},colors=colors)
    Row { Checkbox(favorite,{favorite=it}); Text(btext("Избранное · хранить в истории","Favorite · keep in history"),Modifier.padding(top=12.dp)) }
    Button(onClick={store.edit(row.put("name",name).put("note",note).put("favorite",favorite)); back()}) { Text(btext("Сохранить","Save")) }
    Text(btext("Поделиться результатом","Share result"))
    Row(Modifier.fillMaxWidth()) {
        formats.keys.forEach { type -> TextButton(modifier=Modifier.weight(1f),contentPadding=PaddingValues(0.dp),onClick={
            scope.launch {
                try {
                    val intent=withContext(Dispatchers.IO) { share(ctx,row,shortcut,type) }
                    ctx.startActivity(Intent.createChooser(intent,null))
                } catch (_:Exception) { Toast.makeText(ctx,failure,Toast.LENGTH_LONG).show() }
            }
        }) { Text(type,color=accent) } }
    }
    if(!row.optBoolean("imported") && row.has("profile")) TextButton(onClick={confirm=1}) {
        Text(btext("Применить профиль теста к ярлыку","Apply test profile to shortcut"),color=accent)
    }
    TextButton(onClick={confirm=2}) { Text(btext("Удалить этот тест","Delete this run"),color=Color(0xFFFFB8A3)) }
    if(confirm!=0) AlertDialog(onDismissRequest={confirm=0},title={Text(if(confirm==1) btext("Заменить настройки ярлыка?","Replace shortcut settings?") else btext("Удалить тест?","Delete run?"))},
        text={ Text(if(confirm==1) btext("Будут изменены разрешение, эмулятор и профили, графический драйвер, DirectX, привязка ядер и фильтр. Убедитесь, что версии установлены.","Replaces resolution, emulator and presets, GPU driver, DirectX, CPU affinity and filter. Check installed versions first.") else name) },
        confirmButton={TextButton(onClick={
            if(confirm==2) store.edit(row,true) else {
                val profile=row.getJSONObject("profile")
                val current=Shortcut(shortcut.container,shortcut.file)
                for(k in profile.keys()) { current.putExtra(k,profile.optString(k)); shortcut.putExtra(k,profile.optString(k)) }
                current.saveData()
            }
            confirm=0;back()
        }) { Text("OK") }},dismissButton={TextButton(onClick={confirm=0}) { Text(btext("Отмена","Cancel")) }})
}

private fun publicReport(source:JSONObject):JSONObject {
    val row=JSONObject(source.toString()).put("format",1)
    for(key in listOf("profile","name","note","favorite")) row.remove(key)
    val components=row.optJSONObject("components")
    components?.remove("DX options"); components?.remove("GPU options")
    components?.keys()?.asSequence()?.toList()?.forEach { k ->
        val v=components.optString(k)
        if(v.contains('/') || v.contains('\\') || v.contains('=')) components.remove(k)
    }
    return row
}

private fun htmlReport(ctx:Context,row:JSONObject,title:String):String {
    val lang=if(ctx.resources.configuration.locales[0].language=="ru") "ru" else "en"
    val data=row.put("gameTitle",title).toString().replace("<","\\u003c")
    return ctx.resources.openRawResource(R.raw.benchmark_report).bufferedReader().use { it.readText() }
        .replace("__LANG__",lang).replace("__DATA__",data)
}

private fun share(ctx:Context,source:JSONObject,shortcut:Shortcut,type:String):Intent {
    val row=publicReport(source)
    val components=row.optJSONObject("components")
    val dir=File(ctx.cacheDir,"benchmark").apply { mkdirs() }
    val file=File(dir,"run-${System.currentTimeMillis()}.${type.lowercase()}")
    val series=row.getJSONArray("series")
    val fps=List(series.length()) { series.optInt(it).coerceIn(0,100000) }
    val peak=(fps.maxOrNull() ?: 0).coerceAtLeast(1)
    val title=shortcut.name.take(44)
    val summary="%.1f FPS  ·  1%% Low %.1f  ·  %.2f ms".format(row.optDouble("fps"),row.optDouble("low"),row.optDouble("ms"))
    val samples=row.optJSONArray("samples")
    val sensor=(0 until (samples?.length() ?: 0)).mapNotNull { samples?.optJSONObject(it) }.associateBy { it.optInt("t") }
    when(type) {
        "JSON" -> file.writeText(row.toString())
        "CSV" -> file.bufferedWriter().use { out ->
            val keys=sensor.values.flatMap { it.keys().asSequence().toList() }.distinct().filter { it!="t" && it.matches(Regex("[a-zA-Z][a-zA-Z0-9_]{0,48}")) }.sorted()
            val fields=listOf("series","input","generated","peaks")
            out.appendLine((listOf("second","fps","inputFPS","generatedFPS","maxMs")+keys).joinToString(","))
            fps.indices.forEach { i ->
                val values=fields.map { row.optJSONArray(it)?.optDouble(i) } + keys.map { sensor[i]?.optDouble(it) }
                out.appendLine("$i,"+values.joinToString(",") { it?.takeIf(Double::isFinite)?.toString().orEmpty() })
            }
        }
        "HTML" -> file.writeText(htmlReport(ctx,row,shortcut.name))
        else -> {
            val image=Bitmap.createBitmap(1080,720,Bitmap.Config.ARGB_8888)
            val canvas=Canvas(image); canvas.drawColor(0xff111b28.toInt())
            val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=android.graphics.Color.WHITE; textSize=37f }
            shortcut.coverArt?.let { canvas.drawBitmap(it,null,Rect(880,30,1040,240),p) }
            canvas.drawText("CronyX  /  BENCHMARK",40f,72f,p)
            canvas.drawText(title.take(32),40f,135f,p)
            p.color=0xff76e2d4.toInt(); p.textSize=43f;canvas.drawText(summary,40f,225f,p)
            p.strokeWidth=maxOf(1f,950f/fps.size)
            fps.forEachIndexed { i,v -> val x=40f+1000f*i/fps.size; canvas.drawLine(x,475f,x,475f-205f*v/peak,p) }
            p.textSize=28f;p.color=android.graphics.Color.WHITE
            canvas.drawText(row.optString("config").take(65),40f,535f,p)
            canvas.drawText(listOf("Android","Driver","DirectX","DXVK","CPU").mapNotNull { components?.optString(it)?.takeIf(String::isNotBlank) }.joinToString(" · ").take(66),40f,590f,p)
            canvas.drawText(listOf("cpu","gpu","battery").mapNotNull { k -> sensor.values.mapNotNull { it.optDouble(k).takeIf(Double::isFinite) }.maxOrNull()?.let { "$k max %.1f°C".format(it) } }.joinToString("   "),40f,650f,p)
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) };image.recycle()
        }
    }
    val uri=FileProvider.getUriForFile(ctx,"${ctx.packageName}.tileprovider",file)
    return Intent(Intent.ACTION_SEND).setType(formats.getValue(type)).putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
