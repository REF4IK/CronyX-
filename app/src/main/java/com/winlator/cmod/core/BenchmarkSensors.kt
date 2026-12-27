package com.winlator.cmod.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** One worker per run. Missing timestamps remain gaps, never synthetic zeroes. */
internal class BenchmarkSensors(private val context: Context, private val level: Int) {
    companion object {
        @Volatile private var launcher = 0
        @JvmStatic fun noteLauncher(pid: Int) { launcher = pid }
    }
    private val diagnostic = LaunchDiagnostics(context)
    @Volatile var recent = ""
    private var pid = 0
    private fun extra(s: JSONObject, second: Int) {
        if (launcher > 0 && pid != launcher) {
            pid = launcher
            diagnostic.guest(pid, LaunchReportManager.processStartTicks(pid.toString()))
        }
        val metrics = diagnostic.sample()
        track(diagnostic.sensorChanges())
        diagnostic.takeProcesses()
        for ((name,value) in metrics) if (value != null && value.toDouble().isFinite()) s.put(name,value)
        val v = metrics["batteryNetW"]?.toDouble()
        if (v != null && metrics["plugged"]?.toInt() == 0 && v < 0) s.put("watts",-v)
        reader.cpuCoreLoads.forEachIndexed { i, load -> if (second > 0 && load >= 0) s.put("core$i",load) }
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 30 && second % 11 == 0) {
            val h = pm.getThermalHeadroom(0)
            if (h.isFinite()) s.put("headroom",h)
        }
        if (level == 2) runCatching {
            java.io.File("/proc/self/io").forEachLine { line ->
                val name = line.substringBefore(':')
                if (name == "read_bytes" || name == "write_bytes") s.put(name,line.substringAfter(':').trim().toLong()/1024)
            }
        }
    }
    private val samples = mutableListOf<JSONObject>()
    private val reader = SensorReader()
    private val sources = java.util.concurrent.ConcurrentHashMap<String,String>()
    fun sourceSnapshot() = JSONObject(sources.toMap())
    private fun track(changes: Map<String,String>) {
        for ((key,value) in changes) {
            val label = when {
                value.startsWith("N/A") -> continue
                value.contains("KGSL") -> "KGSL · busy estimate"
                value.startsWith("Mali") -> "Mali · hardware counter"
                value == "CPU clock estimate" -> "CPU MHz / max MHz"
                value == "proc stat" -> "/proc/stat"
                value.contains("named zone") -> "thermal · ${value.substringBefore(" (")}"
                value.startsWith("/sys/") -> "sysfs · ${value.substringBefore(' ').substringAfterLast('/')}"
                else -> "Android"
            }
            sources[key]=label
        }
    }

    suspend fun record(start: Long, end: Long) = withContext(Dispatchers.IO) {
        delay((start - SystemClock.elapsedRealtimeNanos()) / 1_000_000L + 1)
        while (isActive) {
            val now = SystemClock.elapsedRealtimeNanos()
            if (now >= end) break
            val second = ((now - start) / 1_000_000_000L).toInt()
            val sample = JSONObject().put("t", second)
            runCatching {
                val mem = ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java).getMemoryInfo(mem)
                sample.put("ram", (mem.totalMem - mem.availMem) / 1048576L)
                sources["sensor.ram"] = "Android · ActivityManager"
                sample.put("total", mem.totalMem / 1048576L)
            }
            runCatching {
                val b = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return@runCatching
                if (b.hasExtra(BatteryManager.EXTRA_TEMPERATURE)) {
                    sources["sensor.battery"] = "Android · BatteryManager"
                    sample.put("battery", b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
                }
                val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
                val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                if (this@BenchmarkSensors.level > 0) {
                    val mv = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE,0)
                    if (mv > 0) sample.put("volts",mv/1000.0)
                    val ua = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                    if (ua != Int.MIN_VALUE && ua != 0) sample.put("mA",ua/1000.0)
                }
                if (scale > 0 && level >= 0) sample.put("charge", 100.0 * level / scale)
            }
            if (level > 0) {
                runCatching { extra(sample,second) }
                sample.put("cpu",sample.opt("cpuSensorC")).put("gpu",sample.opt("gpuSensorC"))
            } else {
                runCatching { sample.put("cpu", reader.reportTemperature(false)) }
                runCatching { sample.put("gpu", reader.reportTemperature(true)) }
                track(reader.reportSources())
            }
            recent = listOf("cpu" to "CPU", "battery" to "BAT").mapNotNull { (k,name) ->
                if (sample.has(k)) "$name ${sample.optInt(k)}°" else null
            }.joinToString("  ")
            runCatching {
                val load = SensorReader.parsePercent(reader.cpuLoad)
                track(reader.reportSources())
                if (second > 0) sample.put("load", load)
            }
            ensureActive()
            synchronized(samples) { samples.add(sample) }
            val next = start + (second + 1) * 1_000_000_000L
            delay(((next - SystemClock.elapsedRealtimeNanos()) / 1_000_000L + 1).coerceAtLeast(1))
        }
    }

    fun close() { diagnostic.close(); reader.closeCounters() }
    fun snapshot() = synchronized(samples) { JSONArray(samples) }
}
