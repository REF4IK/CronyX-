package com.winlator.cmod.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.winlator.cmod.core.LaunchReportLogRouter.Source;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Classify already redacted evidence. A log priority alone cannot establish a crash. */
final class LaunchDiagnosis {
    private static final Pattern CRITICAL = Pattern.compile("(?i)\\b(?:VK_ERROR_(?:DEVICE_LOST|OUT_OF_(?:DEVICE|HOST)_MEMORY)|unhandled (?:exception|page fault)|fatal signal|fatal exception|outofmemoryerror|out of memory|ANR in|segmentation fault|SIG(?:SEGV|ILL|BUS|ABRT))\\b");
    private static final Pattern ERROR = Pattern.compile("(?i)(?:^|[ :])(?:err|error|fatal):|^E [0-9a-f]+ |failed to (?:create|load|initialize)|\\bVK_ERROR_\\w+|wrong ELF class|bad exe format|invalid image format");
    private static final Pattern WARNING = Pattern.compile("(?i)(?:^|[ :])warn(?:ing)?:");
    private static final Pattern WINE_PREFIX = Pattern.compile("^(?:\\d+\\.\\d+:)?(?:[0-9a-fA-F]{1,16}:){1,3}(?=warn:|err:|trace:)");
    private static final Pattern MISSING = Pattern.compile("(?i)\\bimport_dll\\b.*(?:not found|failed|could not load|missing)|\\bLdrInitializeThunk\\b.*(?:c0000135|importing dlls.*failed)");
    private static final Pattern BAD_MATCH = Pattern.compile("x11 error op=53 data=\\d+ code=8\\b");
    private static final Pattern ALLOCATOR = Pattern.compile("qdgralloc\\s*:\\s*BufferManager::ReleaseBuffer ref_count = 1\\s*");
    private static final Pattern ADDR = Pattern.compile("(?i)\\b(?:0x[0-9a-f]+|[0-9a-f]{16})\\b");
    private final Map<String, JsonObject> groups = new HashMap<>();

    void restore(JsonObject data) {
        if (!data.has("findings")) return;
        for (JsonElement item : data.getAsJsonArray("findings")) {
            JsonObject group = item.getAsJsonObject();
            groups.put(groupKey(group.get("level").getAsString(), group.get("file").getAsString(),
                    group.get("message").getAsString()), group);
        }
    }

    private static String groupKey(String level, String file, String text) {
        String message = WINE_PREFIX.matcher(text).replaceFirst("");
        if (BAD_MATCH.matcher(message).find()) message = "CreatePixmap:BadMatch";
        else if (message.startsWith("warn:font:") || message.startsWith("warn:fshack:") || message.startsWith("warn:threadname:")) {
            // Family of probes: file paths and pointer coordinates differ for every call.
            int end = message.indexOf(' ');
            if (end > 0) message = message.substring(0, end);
        } else if (message.startsWith("warn:file:NtCreateFile ") && message.endsWith("not found (c0000034)")) {
            message = "NtCreateFile: name not found";
        } else if (message.startsWith("warn:")) message = ADDR.matcher(message).replaceAll("<address>");
        return level + ":" + file + ":" + message;
    }

    static boolean urgent(String line) { return CRITICAL.matcher(line).find() || ERROR.matcher(line).find() || MISSING.matcher(line).find(); }

    static void increment(JsonObject obj, String key) {
        obj.addProperty(key, obj.has(key) ? obj.get(key).getAsLong() + 1 : 1);
    }

    // Returns a line for the compact issue index on first occurrence only.
    String record(JsonObject data, Source source, long ms, String text, String priority) {
        String level, hint = "", signal = null;
        Matcher critical = CRITICAL.matcher(text);
        boolean warning = priority.equals("W") || WARNING.matcher(text).find();
        if (source == Source.APP && ALLOCATOR.matcher(text).matches()) {
            level = "NOISE"; hint = "Allocator reference-count trace";
        } else if (text.contains("import_dll Skipping unused import") || text.contains(":err:environ:init_peb starting ") && text.contains("in experimental ARM64EC mode")
                || text.contains(":warn:threadname:NtSetInformationThread Thread renamed to ")) {
            level = "INFO";
        } else if (MISSING.matcher(text).find()) {
            level = "CRITICAL"; signal = "missing DLL"; hint = "Loader could not resolve a required dependency; check architecture and DLL overrides";
        } else if (critical.find() && !text.contains(":trace:") && !text.contains("Installing signal handler")) {
            level = "CRITICAL"; signal = critical.group();
            hint = signal.equalsIgnoreCase("VK_ERROR_DEVICE_LOST") ? "Vulkan device lost; inspect driver and preceding submissions" : "Check crash trace, memory and exit evidence";
        } else if (BAD_MATCH.matcher(text).find()) {
            level = "WARNING"; hint = "X11 CreatePixmap / BadMatch: unsupported pixmap depth or drawable";
        } else if (text.contains("Failed to get EDID") || text.contains("Failed to parse display metadata")) {
            level = "WARNING"; hint = "Display metadata unavailable; fallback possible";
        } else if (text.contains(":warn:font:")) {
            level = "WARNING"; hint = "Font probes grouped by function; check fallback if text is missing";
        } else if (text.contains(":warn:file:NtCreateFile ") && text.endsWith("not found (c0000034)")) {
            level = "WARNING"; hint = "File lookup misses grouped across paths; check wine.log for subsequent retries";
        } else if (text.contains(":warn:debugstr:")) return null;
        else if (warning && !priority.equals("E") && !text.contains(":err:")) level = "WARNING";
        else if (priority.equals("E") || priority.equals("F") || priority.equals("A") || ERROR.matcher(text).find()) level = "ERROR";
        else return null;

        boolean error = level.equals("ERROR") || signal != null;
        String sample = text.substring(0, Math.min(320, text.length()));
        String key = groupKey(level, source.fileName(), sample);
        String evidence = source.fileName() + "  " + (ms >= 0 ? ms + " ms  " : "") + text;
        if (error && (signal != null || !data.has("lastSignal"))) data.addProperty("lastError", evidence.substring(0, Math.min(320, evidence.length())));
        if (signal != null) data.addProperty("lastSignal", signal);
        increment(data, error ? "errorCount" : level.equals("WARNING") ? "warningCount" : level.equals("INFO") ? "infoCount" : "noiseCount");
        JsonObject group = groups.get(key);
        if (group != null) {
            increment(group, "count");
            group.addProperty("firstMs", Math.min(ms, group.get("firstMs").getAsLong()));
            group.addProperty("lastMs", Math.max(ms, group.get("lastMs").getAsLong()));
            return null;
        }
        // Reserve slots for late failures even when Wine emits thousands of different warnings.
        if (groups.size() >= (signal != null ? 256 : error ? 240 : hint.isEmpty() ? 192 : 224)) {
            increment(data, "ungroupedLines");
            return error ? level + " " + evidence : null;
        }
        group = new JsonObject();
        group.addProperty("level", level); group.addProperty("file", source.fileName());
        group.addProperty("firstMs", ms); group.addProperty("lastMs", ms); group.addProperty("count", 1);
        group.addProperty("message", sample);
        group.addProperty("confidence", hint.isEmpty() ? "log priority only" : "matched pattern");
        if (!hint.isEmpty()) group.addProperty("hint", hint);
        groups.put(key, group);
        if (!data.has("findings")) data.add("findings", new JsonArray());
        data.getAsJsonArray("findings").add(group);
        return error || level.equals("WARNING") ? level + " " + evidence : null;
    }

    static String describe(JsonObject report) {
        StringBuilder out = new StringBuilder("CronyX / DIAGNOSIS\n");
        out.append("Session: ").append(report.get("status")).append('\n');
        if (report.has("androidExit")) out.append("Android: ").append(report.get("androidExit")).append('\n');
        for (String key : new String[]{"exitRequestedMs", "firstWindowAfterMs", "firstGameWindowMs", "presentSource", "firstPresentMs", "lastPresentMs", "presentCount", "presentPauses", "lowMemoryAfterMs", "lastSignal", "lastError"})
            if (report.has(key)) out.append(key).append(": ").append(report.get(key).getAsString()).append('\n');
        if (!report.has("firstGameWindowMs")) out.append("No recognized game window. Desktop and helper windows are insufficient evidence.\n");
        if (report.has("observed")) for (JsonElement item : report.getAsJsonArray("observed")) {
            JsonObject fact = item.getAsJsonObject();
            if ("executable".equals(fact.get("key").getAsString())) out.append("Renderer executable at ").append(fact.get("elapsedMs")).append(" ms: ").append(fact.get("value")).append('\n');
        }
        if (!report.has("presentSource")) out.append("No supported Vulkan present counter available.\n");
        else if (!report.has("firstPresentMs")) out.append("No successful Vulkan presents sampled. Check surface creation and renderer logs.\n");
        else if (report.has("firstGameWindowMs") && report.get("firstGameWindowMs").getAsLong() > report.get("lastPresentMs").getAsLong())
            out.append("Only pre-game presents observed. Check surface transitions and display.log.\n");
        if (report.has("presentPauses")) out.append("Gaps of at least 3 s: compare timeline.log with pauses, static scenes and process state.\n");
        if (report.has("processes")) for (JsonElement p : report.getAsJsonArray("processes")) out.append("Child: ").append(p).append('\n');
        out.append("\nCapture quality (counts, not game errors)\n");
        for (String key : new String[]{"droppedLines", "queuePeak", "oversizedLines", "logcatFailures", "logcatRetries", "logcatThrough", "logcatPendingFrom", "incompleteDrains", "writeFailures", "ungroupedLines", "missedFrameTimes", "omittedFields", "logStats"})
            if (report.has(key)) out.append(key).append(": ").append(report.get(key)).append('\n');
        out.append("\nFindings: first–last ms, occurrences, source and sample. Hints are hypotheses, not crash attribution.\n");
        if (report.has("findings")) for (String level : new String[]{"CRITICAL", "ERROR", "WARNING", "NOISE", "INFO"}) {
            for (JsonElement item : report.getAsJsonArray("findings")) {
                JsonObject g = item.getAsJsonObject();
                if (!level.equals(g.get("level").getAsString())) continue;
                out.append(level).append("  ").append(g.get("firstMs")).append('–').append(g.get("lastMs")).append(" ms ×").append(g.get("count"))
                        .append("  ").append(g.get("file").getAsString()).append("  ").append(g.get("message").getAsString()).append('\n');
                if (g.has("hint")) out.append("  → ").append(g.get("hint").getAsString()).append('\n');
            }
        }
        return out.toString();
    }
}
