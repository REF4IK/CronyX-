package com.winlator.cmod.core

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.*
import com.winlator.cmod.R
import com.winlator.cmod.XServerDisplayActivity
import com.winlator.cmod.renderer.VulkanRenderer
import com.winlator.cmod.runtime.display.wayland.WaylandCompositor
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Activity-owned so dismissing the game menu does not interrupt the run. */
class BenchmarkCenter(private val activity: XServerDisplayActivity) {
    private val handler = Handler(Looper.getMainLooper())
    companion object {
        const val SECONDS = "benchmark_seconds"
        const val WARMUP = "benchmark_warmup"
        val durations = listOf(30, 60, 120, 300, 600, 900, 1800, 3600)
        val delays = listOf(0, 10, 30, 60)
    }
    val enabled get() = activity.intent.getIntExtra(SECONDS, 0) in durations &&
        !activity.intent.getStringExtra("shortcut_path").isNullOrBlank()
    private var revealed = false
    private var level = 1
    private var repeats = 0
    private var runId = 0L
    private var elapsed = 0
    private var checkpoint = 0
    private var overlay: android.widget.TextView? = null
    private var gpu = mutableListOf<JSONObject>()
    private var displayed = -1.0
    private var manualStop = false
    private lateinit var profile: JSONObject
    var canSave by mutableStateOf(false)
        private set
    private lateinit var store: BenchmarkHistory
    private lateinit var sensors: BenchmarkSensors
    private var worker: Job? = null
    private var warmup = 0
    private lateinit var components: JSONObject
    private var owner = 0L
    private var wayland = false
    private var end = 0L
    private lateinit var frames: BenchmarkFrames
    private var config = ""
    private val vk get() = activity.xServerView?.renderer as? VulkanRenderer
    val available get() = activity.isBenchmarkWayland || vk?.isNativeMode == false
    val title get() = activity.benchmarkTitle.orEmpty()
    val duration get() = activity.intent.getIntExtra(SECONDS, 60)
    var remaining by mutableIntStateOf(0)
        private set
    var latest by mutableStateOf<JSONObject?>(null)
        private set
    var error by mutableIntStateOf(0)
        private set

    fun firstFrame() {
        if (!enabled || revealed || activity.isFinishing || activity.isDestroyed) return
        revealed = true
        val delay = activity.intent.getIntExtra(WARMUP, 0).takeIf { it in delays } ?: 0
        if (!available) notifyResult(R.string.bench_unsupported)
        else if (delay == 0) notifyResult(R.string.bench_manual_hint)
        else if (start(delay)) Toast.makeText(activity, activity.getString(R.string.bench_countdown, delay), Toast.LENGTH_LONG).show()
        else notifyResult(R.string.bench_failed)
    }

    private fun settings(): String {
        val c = activity.container
        val backend = if (wayland) "Wayland" else "X11 Vulkan"
        val fg = if (activity.lastFgMult >= 2) "${c?.frameGenEngine.orEmpty()} ×${activity.lastFgMult}" else "off"
        val resolution = activity.xServer?.screenInfo?.let { "${it.width}×${it.height}" } ?: c?.screenSize.orEmpty()
        val filter = if (wayland || activity.isSpatialUpscalerBlockedByNeuralScale) "" else
            " · ${SpatialUpscalerConfig.serializeMode(activity.spatialUpscalerMode)}" +
                if (activity.spatialUpscalerMode != 0) " ${activity.spatialSharpness}%" else ""
        return "$backend · $resolution$filter · FG: $fg"
    }

    private fun drain(stop: Boolean): LongArray? = try {
        if (wayland) WaylandCompositor.nativeBenchmarkPresents(owner, stop)
        else VulkanRenderer.nativeBenchmarkPresents(owner, stop)
    } catch (_: LinkageError) { null }

    fun start(delay: Int = 3): Boolean {
        if (!enabled || remaining != 0 || !available) return false
        val seconds = duration
        val key = activity.benchmarkKey ?: run { error = R.string.bench_failed; return false }
        store = BenchmarkHistory(activity, key, "${activity.container.id}:$title")
        level = store.prefs.getInt("level:$key",1).coerceIn(0,2)
        if (delay != 4) repeats = if (seconds == 3600) 0 else store.prefs.getInt("repeats:$key",1).coerceIn(1,5)-1
        runId = System.currentTimeMillis()
        elapsed = 0; checkpoint = 0; canSave=false; manualStop=false
        gpu=mutableListOf(); displayed = -1.0
        revealed = true
        wayland = activity.isBenchmarkWayland
        components = JSONObject(activity.benchmarkComponents.filterValues { !it.isNullOrBlank() })
        profile = activity.benchmarkProfile
        if (!wayland) vk?.let {
            components.put("Vulkan GPU",it.benchmarkDevice()).put("Stretch %", (100*it.stretchAmount).toInt())
            it.spatialStatus()?.let { status -> if (status[0] != 0) components.put("Spatial status",activity.resources.getStringArray(R.array.spatial_status).getOrNull(status[1])) }
            if (it.surfaceWidth > 0 && it.surfaceHeight > 0) components.put("Surface", "${it.surfaceWidth}×${it.surfaceHeight}")
        }
        config = settings()
        owner = SystemClock.elapsedRealtimeNanos()
        if (drain(false) == null) { error = R.string.bench_failed; return false }
        if (!wayland) vk?.benchmarkActive = true
        error = 0
        warmup = delay
        val start = owner + delay * 1_000_000_000L
        end = start + seconds * 1_000_000_000L
        frames = BenchmarkFrames(start, seconds)
        sensors = BenchmarkSensors(activity.applicationContext,level)
        val collector = sensors
        val until = end
        worker = activity.lifecycleScope.launch { try { collector.record(start, until) } finally { collector.close() } }
        if (store.prefs.getBoolean("hud:$key",true)) {
            val root = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            overlay = android.widget.TextView(activity).apply {
                setTextColor(android.graphics.Color.WHITE); textSize = 12f
                setBackgroundColor(android.graphics.Color.argb(store.prefs.getInt("alpha:$key",170),10,23,36))
                setPadding(16,8,16,8); x = 24f; y = 24f
                var dx=0f; var dy=0f
                setOnTouchListener { view, event ->
                    when(event.actionMasked) {
                        0 -> { dx=view.x-event.rawX; dy=view.y-event.rawY }
                        2 -> { view.x=(event.rawX+dx).coerceIn(0f,(root.width-view.width).coerceAtLeast(0).toFloat())
                               view.y=(event.rawY+dy).coerceIn(0f,(root.height-view.height).coerceAtLeast(0).toFloat()) }
                    }; true
                }
                root.addView(this, -2, -2)
            }
        }
        remaining = seconds + delay
        handler.postDelayed(tick, 500)
        return true
    }

    fun cancel() {
        if (remaining == 0) return
        repeats=0
        cleanup()
    }

    private fun cleanup() {
        handler.removeCallbacks(tick)
        worker?.cancel()
        if (!wayland) vk?.let { it.benchmarkActive=false; if (level==2) it.benchmarkGpu(false) }
        overlay?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; overlay=null
        drain(true)
        remaining = 0
        canSave=false
    }

    fun interrupt() {
        if (remaining == 0) return
        if (canSave) persist(true,false)
        cancel()
    }

    fun finishNow() {
        if (!canSave || remaining == 0) return
        repeats=0; manualStop=true
        persist(false,true)
        cleanup()
    }

    private fun persist(partial: Boolean, announce: Boolean) {
        val data = frames.snapshot()
        val recorded = elapsed
        val samples = sensors.snapshot()
        val timers = gpu.toList()
        val row = JSONObject().put("date",runId).put("config",config).put("components",components)
            .put("sources",sensors.sourceSnapshot())
            .put("warmup",warmup).put("level",level).put("manualStop",manualStop).put("profile",profile)
        if (displayed > 0) row.put("displayed",displayed)
        val destination = store
        BenchmarkHistory.writer.execute {
            val saved = runCatching {
                val byTime = timers.associateBy { it.optInt("t") }
                val filtered = JSONArray()
                for (i in 0 until samples.length()) {
                    val sample = JSONObject(samples.getJSONObject(i).toString())
                    val t = sample.getInt("t")
                    if (t >= recorded) continue
                    byTime[t]?.let { values -> for (key in values.keys()) sample.put(key,values.get(key)) }
                    filtered.put(sample)
                }
                val stats = data.report(recorded,filtered,partial)
                for (key in stats.keys()) row.put(key,stats.get(key))
                if (row.optInt("frames") < 2) return@runCatching false
                destination.save(row)
                true
            }.getOrDefault(false)
            if (announce) handler.post {
                if (!activity.isDestroyed && !activity.isFinishing) {
                    if (saved) latest=row
                    notifyResult(if (saved) R.string.bench_saved else R.string.bench_failed)
                }
            }
        }
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            val left = end - SystemClock.elapsedRealtimeNanos()
            val batch = drain(left <= 0)
            if (batch == null || batch.firstOrNull() != 0L || !available ||
                wayland != activity.isBenchmarkWayland || settings() != config) {
                cancel()
                notifyResult(R.string.bench_failed)
                return
            }
            for (i in 1 until batch.size) frames.accept(batch[i])
            val previous = elapsed
            elapsed = ((duration * 1_000_000_000L - left)/1_000_000_000L).toInt().coerceIn(0,duration)
            canSave=elapsed>0 && frames.count()>=2
            if (remaining > duration && left <= duration*1_000_000_000L && level==2 && !wayland) vk?.benchmarkGpu(true)
            if (elapsed > previous && level==2 && !wayland) vk?.benchmarkGpu(true)?.let { values ->
                val sample = JSONObject().put("t",elapsed-1)
                listOf("easuMs","sceneMs","effectsMs","fgMs").forEachIndexed { i,key -> if (values[i]>=0) sample.put(key,values[i]) }
                gpu.add(sample); displayed=values[4]
            }
            if (elapsed-checkpoint >= 15 && left>0 && canSave) { checkpoint=elapsed; persist(true,false) }
            overlay?.text = if (left > duration*1_000_000_000L) "● REC −${remaining-duration}s" else
                "● REC  ${elapsed/60}:%02d  ·  %d FPS  AVG %.1f\n%s".format(elapsed%60,frames.fpsAt(elapsed-1),frames.count()/maxOf(.5,duration-left/1e9),sensors.recent)
            if (left > 0) {
                if (remaining > duration && left <= duration * 1_000_000_000L) notifyResult(R.string.bench_recording)
                remaining = ((left + 999_999_999L) / 1_000_000_000L).toInt()
                handler.postDelayed(this, 500)
                return
            }
            cleanup()
            if (frames.count() < 2) {
                notifyResult(R.string.bench_failed)
                return
            }
            persist(false,true)
            if (repeats>0) { repeats--; start(4) }
        }
    }

    private fun notifyResult(message: Int) {
        if (message == R.string.bench_failed) error = message
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }
}
