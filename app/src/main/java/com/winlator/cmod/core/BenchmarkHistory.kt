package com.winlator.cmod.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import android.util.AtomicFile
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class BenchmarkHistory(context: Context, private val key: String, private val legacy: String) {
    val prefs = context.getSharedPreferences("benchmark_center", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "benchmarks/${key.replace(':','_')}")
    private fun payload(date: Long) = File(dir, "$date.gz")
    private fun read(file: File) = runCatching {
        GZIPInputStream(AtomicFile(file).openRead()).bufferedReader().use { JSONObject(it.readText()) }
    }.getOrNull()
    fun expand(summary: JSONObject): JSONObject {
        if (!summary.has("stored")) return summary
        val full = read(payload(summary.getLong("date"))) ?: return summary
        for (k in listOf("favorite","name","note")) full.put(k,summary.opt(k))
        return full
    }

    fun load(): List<JSONObject> {
        val raw = prefs.getString(key, null) ?: prefs.getString(legacy, "[]")
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    fun save(row: JSONObject) = synchronized(lock) {
        dir.mkdirs()
        val date = row.getLong("date")
        val atomic = AtomicFile(payload(date))
        val stream = atomic.startWrite()
        try {
            val compressed = GZIPOutputStream(stream)
            compressed.write(row.toString().toByteArray())
            compressed.finish()
            atomic.finishWrite(stream)
            compressed.close()
        } catch (e: Exception) { atomic.failWrite(stream); throw e }
        val brief = JSONObject().put("stored",true)
        for (k in listOf("date","fps","low","ms","components","config","partial","name","note","favorite","imported")) brief.put(k,row.opt(k))
        brief.put("seconds",row.getJSONArray("series").length())
        val previous = load().filterNot { it.optLong("date") == date }
        val keep = previous.filterIndexed { index, item -> index < 9 || item.optBoolean("favorite") }
        update(listOf(brief) + keep)
        (previous - keep.toSet()).forEach { payload(it.optLong("date")).delete() }
    }

    private fun update(rows: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray(rows).toString()).remove(legacy).apply()
    }
    fun edit(row: JSONObject, delete: Boolean = false) = synchronized(lock) {
        val id = row.getLong("date")
        val rows = load().filterNot { delete && it.optLong("date") == id }
        rows.firstOrNull { it.optLong("date") == id }?.let { item ->
            for (k in listOf("favorite","name","note")) item.put(k,row.opt(k))
        }
        update(rows)
        if (delete) payload(id).delete()
    }
    fun clear() = synchronized(lock) {
        prefs.edit().remove(key).remove(legacy).apply()
        dir.deleteRecursively()
    }
    companion object {
        private val lock = Any()
        val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    }
}
