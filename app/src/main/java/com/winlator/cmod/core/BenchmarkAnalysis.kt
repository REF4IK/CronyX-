package com.winlator.cmod.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal fun BenchmarkFrames.report(seconds: Int, sampleData: JSONArray, partial: Boolean): JSONObject {
    val buckets = fps().copyOf(seconds)
    val incoming = input().copyOf(seconds)
    val synthetic = generated().copyOf(seconds)
    val avg = buckets.average()
    val sorted = buckets.sorted()
    val result = JSONObject().put("series", JSONArray(buckets.toList())).put("fps", avg)
        .put("frames", buckets.sum()).put("partial", partial)
        .put("input", JSONArray(incoming.toList())).put("generated", JSONArray(synthetic.toList()))
        .put("inputFPS", incoming.average()).put("generatedCount", synthetic.sum())
        .put("originalFPS", (buckets.sum() - synthetic.sum()).toDouble() / seconds)
        .put("peaks", JSONArray(peaks().copyOf(seconds).toList())).put("samples", sampleData)
        .put("median", (sorted[seconds/2] + sorted[(seconds-1)/2]) / 2.0)
        .put("sigma", sqrt(buckets.sumOf { (it-avg).pow(2) } / seconds))
    val third = (seconds/3).coerceAtLeast(1)
    result.put("early", buckets.take(third).average()).put("late", buckets.takeLast(third).average())
        .put("middle", buckets.drop((seconds-third)/2).take(third).average())
    val events = JSONArray()
    var t = offset()
    val raw = intervals()
    var n = 0
    while (n < raw.size && t + raw[n] < seconds * 1_000_000_000L) t += raw[n++]
    if (n > 0) {
        val times = raw.copyOf(n).apply { sort() }
        fun percentile(p: Double) = times[ceil(n*p).toInt()-1]/1e6
        fun low(div: Int): Double {
            val k = (n+div-1)/div
            var total = 0L
            for (i in n-k until n) total += times[i]
            return k*1e9/total
        }
        result.put("ms", times.average()/1e6).put("low",low(100)).put("low5",low(20))
            .put("p95",percentile(.95)).put("p99",percentile(.99)).put("p999",percentile(.999))
            .put("worst",times.last()/1e6).put("p50",percentile(.5))
        if (n >= 1000) result.put("low01", low(1000))
        val threshold = max(50.0, percentile(.5)*2)
        var slow = 0; var freezes = 0
        fun event(ns: Long, length: Long, boundary: Boolean) {
            if (length/1e6 < if (boundary) 500.0 else threshold) return
            if (length >= 500_000_000) freezes++ else slow++
            if (events.length() < 500) events.put(JSONArray(listOf(ns/1e6,length/1e6,if (boundary) 1 else 0)))
        }
        t = offset()
        event(0,t,true)
        for (i in 0 until n) { event(t,raw[i],false); t += raw[i] }
        event(t,seconds*1_000_000_000L-t,true)
        result.put("stutters",slow).put("freezes",freezes).put("events",events).put("threshold",threshold)
    }
    val samples = (0 until sampleData.length()).mapNotNull { sampleData.optJSONObject(it) }
    val watts = samples.mapNotNull { it.optDouble("watts").takeIf { v -> v.isFinite() && v > 0 } }
    if (watts.isNotEmpty() && watts.size >= seconds*.9 && samples.none { it.optInt("plugged") != 0 }) {
        result.put("power",watts.average()).put("wh",watts.average()*seconds/3600).put("efficiency",avg/watts.average())
    }
    return result
}
