package com.winlator.cmod.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.winlator.cmod.core.LaunchReportLogRouter.Source;
import com.winlator.cmod.core.LaunchReportLogRouter.Folder;
import java.io.ByteArrayOutputStream;
import java.util.EnumMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.BufferedReader;
import java.io.StringReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** File operations run on the report worker. No Android dependencies, guest files or raw env dumps. */
public final class LaunchReportStore {
    public static final int LOG_BYTES = 1024 * 1024;
    public static final int TAIL_BYTES = LOG_BYTES / 2;
    public static final int VIEW_BYTES = 256 * 1024;
    public static final int TRACE_BYTES = 128 * 1024;
    public static final int MAX_REPORTS = 12;
    public static final int REPORTS_PER_GAME = 3;
    public static final int MAX_LINE_CHARS = 8192;
    private static final int MAX_METADATA_BYTES = 1024 * 1024;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Pattern REPORT_ID = Pattern.compile("[0-9a-f-]{36}");
    private final File directory;
    private final Redactor redactor;
    private final JsonObject data;
    private final LaunchReportLogRouter logs = new LaunchReportLogRouter();
    private final EnumMap<Source, ByteArrayOutputStream> buffers = new EnumMap<>(Source.class);
    private boolean batching;
    private final LaunchDiagnosis diagnosis = new LaunchDiagnosis();
    private static final Pattern APP_TAG = Pattern.compile("^\\s*(\\d+\\.\\d+)\\s+\\d+\\s+\\d+\\s+([VDIWEFA])\\s+([^:]{1,96}):");

    private void diagnose(Source source, long ms, String line, String priority) throws IOException {
        String issue = diagnosis.record(data, source, ms, line, priority);
        if (issue != null) append(Source.ERRORS, issue);
    }

    void beginBatch() { batching = true; }
    void endBatch() throws IOException {
        batching = false;
        try {
            for (Map.Entry<Source, ByteArrayOutputStream> entry : buffers.entrySet())
                writeBlock(entry.getKey(), entry.getValue().toByteArray());
        } finally { buffers.clear(); }
    }

    public static final class Redactor {
        private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[a-z0-9._~+/=-]+");
        private static final Pattern ASSIGNMENT = Pattern.compile(
                "(?i)(?<![\\w.-])([\\w.-]{0,96}(?:token|password|passwd|secret|credential|cookie|ticket|api[_-]?key|authorization|session[_-]?id|steam[_-]?guard|auth[_-]?code|two[_-]?factor[_-]?code|account[_-]?name|user[_-]?name|login)[\\w.-]{0,64}[\\\"']?\\s*[:=]\\s*)(\\[REDACTED\\]|\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;\\]}]+)");
        private static final Pattern URL_PASSWORD = Pattern.compile("(https?://)[^\\s/@]+:[^\\s/@]+@");
        private static final Pattern EMAIL = Pattern.compile("(?i)(?<![\\w.+-])[a-z0-9._%+-]{1,128}@[a-z0-9.-]{1,190}\\.[a-z]{2,24}\\b");
        private static final Pattern JWT = Pattern.compile("(?<![\\w-])eyJ[a-zA-Z0-9_-]{1,2048}\\.[a-zA-Z0-9_-]{1,4096}\\.[a-zA-Z0-9_-]{1,2048}(?![\\w-])");
        private static final Pattern STEAM_ID = Pattern.compile("\\b7656119[0-9]{10}\\b|\\[U:1:[0-9]{1,12}\\]|\\bSTEAM_[0-5]:[01]:[0-9]{1,12}\\b");
        private final CopyOnWriteArrayList<String> secrets = new CopyOnWriteArrayList<>();

        public static boolean isSecretKey(String key) {
            return key != null && key.toLowerCase(java.util.Locale.ROOT)
                    .matches(".*(token|password|passwd|secret|credential|cookie|ticket|api.?key|authorization|session.?id|steam.?guard|auth.?code|two.?factor.?code|account.?name|user.?name|login).*");
        }

        public void register(String key, String value) {
            if (isSecretKey(key) && value != null && value.length() >= 4
                    && value.length() <= MAX_LINE_CHARS && secrets.size() < 64) secrets.addIfAbsent(value);
        }

        public String clean(String value) {
            if (value == null) return "";
            // Do not expose a fragment of an oversized credential cut in the middle.
            if (value.length() > MAX_LINE_CHARS) return "[oversized diagnostic line omitted]";
            try {
                String result = value;
                for (String secret : secrets) result = result.replace(secret, "[REDACTED]");
                if (result.indexOf('B') >= 0 || result.indexOf('b') >= 0) result = BEARER.matcher(result).replaceAll("Bearer [REDACTED]");
                if (result.indexOf('=') >= 0 || result.indexOf(':') >= 0) result = ASSIGNMENT.matcher(result).replaceAll("$1[REDACTED]");
                if (result.indexOf('@') >= 0) {
                    result = URL_PASSWORD.matcher(result).replaceAll("$1[REDACTED]@");
                    result = EMAIL.matcher(result).replaceAll("[EMAIL]");
                }
                if (result.contains("eyJ")) result = JWT.matcher(result).replaceAll("[REDACTED]");
                return result.contains("7656119") || result.contains("[U:") || result.contains("STEAM_") ? STEAM_ID.matcher(result).replaceAll("[STEAM_ID]") : result;
            } catch (RuntimeException e) { return "[diagnostic line withheld]"; }
        }

        private void copy(File file, java.io.OutputStream output) throws IOException {
            if (file.length() > 32L * LOG_BYTES) throw new IOException("Oversized report segment");
            java.io.BufferedWriter out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(output, StandardCharsets.UTF_8), 32768);
            try (BufferedReader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) out.append(clean(line)).append('\n');
            }
            out.flush();
        }
    }

    private LaunchReportStore(File directory, Redactor redactor, JsonObject data) {
        this.directory = directory;
        this.redactor = redactor;
        this.data = data;
        diagnosis.restore(data);
    }

    public static LaunchReportStore create(File root, String id, Map<String, String> fields,
                                          Redactor redactor) throws IOException {
        File directory = reportDirectory(root, id);
        if (!directory.mkdirs()) throw new IOException("Cannot create launch report");
        JsonObject data = new JsonObject();
        data.addProperty("schemaVersion", 3);
        data.addProperty("logLayout", "components");
        data.addProperty("diagnosisVersion", 1);
        data.addProperty("id", id);
        data.addProperty("startedAt", System.currentTimeMillis());
        data.addProperty("status", "recording");
        data.addProperty("lastStage", "launch_requested");
        data.addProperty("windowObserved", false);
        data.addProperty("droppedLines", 0);
        data.add("fields", new JsonObject());
        data.add("stages", new JsonArray());
        data.add("logStats", new JsonObject());
        data.add("observed", new JsonArray());
        data.add("processes", new JsonArray());
        LaunchReportStore store = new LaunchReportStore(directory, redactor, data);
        store.update(fields);
        writeAtomic(new File(root, "latest"), id);
        prune(root, id);
        return store;
    }

    public static LaunchReportStore latest(File root, Redactor redactor) throws IOException {
        File index = new File(root, "latest");
        if (!index.isFile()) return null;
        return open(root, read(index, 128).trim(), redactor);
    }

    public static LaunchReportStore open(File root, String id, Redactor redactor) throws IOException {
        File directory = reportDirectory(root, id);
        try {
            JsonObject data = JsonParser.parseString(read(new File(directory, "report.json"), MAX_METADATA_BYTES)).getAsJsonObject();
            int schema = data.get("schemaVersion").getAsInt();
            if (!id.equals(data.get("id").getAsString()) || schema < 1 || schema > 3)
                throw new IOException("Invalid launch report");
            return new LaunchReportStore(directory, redactor, data);
        } catch (RuntimeException e) {
            throw new IOException("Cannot read launch report", e);
        }
    }

    public void recover() throws IOException {
        if ("recording".equals(data.get("status").getAsString())) {
            data.addProperty("status", new File(directory, "crash.txt").isFile() ? "crashed" : "interrupted");
            // There is no reliable process death timestamp for an interrupted session.
            persist();
        }
    }

    public void update(Map<String, String> fields) throws IOException {
        JsonObject target = data.getAsJsonObject("fields");
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (target.size() >= 256 && !target.has(entry.getKey())) { LaunchDiagnosis.increment(data, "omittedFields"); continue; }
            if (!Redactor.isSecretKey(entry.getKey()))
                target.addProperty(entry.getKey(), shorten(redactor.clean(entry.getValue()), 512));
        }
        persist();
    }

    public void stage(String code, long elapsedMs, String detail) throws IOException {
        timeline(elapsedMs, code + " " + detail);
        data.addProperty("lastEvent", code);
        if (!"exit_requested".equals(code) && !"activity_destroyed".equals(code)) data.addProperty("lastStage", code);
        JsonArray stages = data.getAsJsonArray("stages");
        if (stages.size() < 128) {
            JsonObject event = new JsonObject();
            event.addProperty("stage", code);
            event.addProperty("elapsedMs", elapsedMs);
            event.addProperty("detail", shorten(redactor.clean(detail), 128));
            stages.add(event);
        }
        if ("exit_requested".equals(code) && !data.has("exitRequestedMs")) data.addProperty("exitRequestedMs", elapsedMs);
        if ("exit_requested".equals(code) || "activity_destroyed".equals(code)) event(Source.SHUTDOWN, elapsedMs, code);
        if ("game_window_observed".equals(code)) {
            data.addProperty("gameWindowObserved", true);
            if (!data.has("firstGameWindowMs")) data.addProperty("firstGameWindowMs", elapsedMs);
        }
        if ("first_frame_observed".equals(code) && !data.has("firstCompositorFrameMs")) data.addProperty("firstCompositorFrameMs", elapsedMs);
        if ("game_window_observed".equals(code) || "first_application_frame".equals(code)) {
            if (!data.get("windowObserved").getAsBoolean()) data.addProperty("firstWindowAfterMs", elapsedMs);
            data.addProperty("windowObserved", true);
        }
        persist();
    }

    public void log(String line) throws IOException {
        log(0, -1, line);
    }

    public void log(long streamId, long elapsedMs, String text) throws IOException {
        // Split before routing/redaction so multiline callbacks cannot smuggle another source or secret.
        String prefix = elapsedMs >= 0 ? elapsedMs + " ms  " : "";
        // The pipe reader normally supplies one line. Avoid an 8K char[] per callback.
        if (text.indexOf('\n') < 0 && text.indexOf('\r') < 0) {
            logLine(streamId, elapsedMs, prefix, text);
            return;
        }
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) logLine(streamId, elapsedMs, prefix, line);
        }
    }

    private void logLine(long streamId, long elapsedMs, String prefix, String line) throws IOException {
        Source source = logs.source(streamId, line);
        String cleaned = redactor.clean(line);
        String row = prefix + cleaned;
        append(source, row);
        if (cleaned.isEmpty()) return;
        if (cleaned.contains(":loaddll:") || cleaned.contains("import_dll") || cleaned.contains(":module:load_dll")) append(Source.MODULES, row);
        if (cleaned.equals("[oversized process line omitted]") || line.length() > MAX_LINE_CHARS) LaunchDiagnosis.increment(data, "oversizedLines");
        diagnose(source, elapsedMs, cleaned, "");
        LaunchReportObservations.record(data, source, streamId, elapsedMs, cleaned);
    }

    void timeline(long elapsed, String event) throws IOException {
        event(Source.TIMELINE, elapsed, event);
    }

    void event(Source source, long elapsed, String text) throws IOException {
        append(source, elapsed + " ms  " + redactor.clean(text).replace('\n', ' ').replace('\r', ' '));
    }

    void describe(Source source, Map<String, String> values) throws IOException {
        for (Map.Entry<String, String> field : values.entrySet()) {
            if (Redactor.isSecretKey(field.getKey()) || !field.getKey().matches("[a-zA-Z0-9_.-]{1,128}")) continue;
            String value = redactor.clean(field.getValue()).replace('\n', ' ').replace('\r', ' ');
            append(source, field.getKey() + ": " + (value.isEmpty() ? "N/A" : value));
        }
    }

    void sample(long elapsed, Map<String, Number> values) throws IOException {
        Number low = values.get("lowMemory");
        if (low != null && low.intValue() == 1 && !data.has("lowMemoryAfterMs")) {
            data.addProperty("lowMemoryAfterMs", elapsed);
            timeline(elapsed, "Android low memory");
            diagnose(Source.PERFORMANCE, elapsed, "Android low memory", "W");
        }
        if (!data.has("metrics")) data.add("metrics", new JsonObject());
        JsonObject metrics = data.getAsJsonObject("metrics");
        StringBuilder line = new StringBuilder(elapsed + " ms");
        StringBuilder csv = new StringBuilder();
        for (Map.Entry<String, Number> entry : values.entrySet()) {
            String key = entry.getKey();
            Number n = entry.getValue();
            if (csv.length() > 0) csv.append('\n');
            csv.append(elapsed).append(',').append(key).append(',');
            line.append("  ").append(key).append('=');
            if (n == null || !Double.isFinite(n.doubleValue())) { line.append("N/A"); continue; }
            line.append(n);
            csv.append(n);
            if (!metrics.has(key)) metrics.add(key, new JsonObject());
            JsonObject stat = metrics.getAsJsonObject(key);
            long count = number(stat, "count");
            if (count == 0 || n.doubleValue() < stat.get("min").getAsDouble()) stat.addProperty("min", n);
            if (count == 0 || n.doubleValue() > stat.get("max").getAsDouble()) stat.addProperty("max", n);
            double avg = count == 0 ? 0 : stat.get("avg").getAsDouble();
            stat.addProperty("avg", avg + (n.doubleValue() - avg) / (count + 1));
            stat.addProperty("count", count + 1);
            stat.addProperty("last", n);
            stat.addProperty("atMs", elapsed);
        }
        append(Source.PERFORMANCE, line.toString());
        if (csv.length() > 0) append(Source.METRICS, csv.toString());
    }

    private long lastPresentNs, lastPollNs;
    private boolean stalled;

    void presents(String backend, long startNs, long nowNs, long[] batch, Map<String, Number> values) throws IOException {
        if (batch == null || batch.length == 0) return;
        long elapsed = (nowNs - startNs) / 1000000;
        if (!data.has("presentSource") || !backend.equals(data.get("presentSource").getAsString())) {
            data.addProperty("presentSource", backend);
            timeline(elapsed, "Vulkan present source=" + backend);
            lastPollNs = lastPresentNs = 0;
            stalled = false;
        }
        if (batch[0] > 0) {
            data.addProperty("missedFrameTimes", number(data, "missedFrameTimes") + batch[0]);
            lastPresentNs = 0;
        }
        long count = batch.length - 1 + batch[0];
        if (lastPollNs > 0 && nowNs - lastPollNs >= 100000000L) values.put("presentFps", count * 1e9 / (nowNs - lastPollNs));
        lastPollNs = nowNs;
        data.addProperty("presentCount", number(data, "presentCount") + count);
        double[] intervals = new double[batch.length - 1];
        int n = 0, slow = 0;
        for (int i = 1; i < batch.length; i++) {
            long ns = batch[i];
            long ms = (ns - startNs) / 1000000;
            if (!data.has("firstPresentMs")) {
                data.addProperty("firstPresentMs", ms);
                timeline(ms, "first Vulkan present");
            }
            String interval = "";
            if (lastPresentNs > 0 && ns >= lastPresentNs) {
                double delta = (ns - lastPresentNs) / 1e6;
                intervals[n++] = delta;
                interval = Double.toString(delta);
                if (delta >= 100) slow++;
                if (delta >= 1000) timeline(ms, "present gap ms=" + delta);
            }
            append(Source.FRAMETIME, (ns - startNs) / 1e6 + "," + interval);
            data.addProperty("lastPresentMs", ms);
            lastPresentNs = ns;
            stalled = false;
        }
        if (n > 0) {
            java.util.Arrays.sort(intervals, 0, n);
            values.put("p50FrameMs", intervals[(n - 1) / 2]);
            values.put("p95FrameMs", intervals[(int)Math.ceil(n * .95) - 1]);
            values.put("p99FrameMs", intervals[(int)Math.ceil(n * .99) - 1]);
            values.put("maxFrameMs", intervals[n - 1]);
            values.put("framesOver100ms", slow);
        }
        if (lastPresentNs != 0) {
            long age = Math.max(0, (nowNs - lastPresentNs) / 1000000);
            values.put("lastPresentAgeMs", age);
            if (!stalled && age >= 3000 && !data.has("exitRequestedMs")) {
                stalled = true;
                timeline(elapsed, "no Vulkan presents for " + age + " ms; check pause, static scene or stall");
                LaunchDiagnosis.increment(data, "presentPauses");
            }
        }
    }

    private void append(Source source, String line) throws IOException {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        if (!batching) { writeBlock(source, bytes); return; }
        ByteArrayOutputStream buffer = buffers.computeIfAbsent(source, ignored -> new ByteArrayOutputStream());
        if (buffer.size() + bytes.length > 32768 && buffer.size() > 0) {
            writeBlock(source, buffer.toByteArray());
            buffer.reset();
        }
        buffer.write(bytes);
    }

    private void writeBlock(Source source, byte[] bytes) throws IOException {
        File current = new File(directory, source.fileName());
        File head = new File(directory, source.startFileName());
        boolean rotated = head.isFile();
        int factor = source == Source.WINE ? 32 : source == Source.APP || source.header != null ? 8 : 1;
        int limit = factor * (rotated ? TAIL_BYTES : LOG_BYTES);
        if (current.length() + bytes.length > limit) {
            File destination = rotated ? new File(directory, source.previousFileName()) : head;
            JsonObject stats = logStats(source);
            long omitted = number(stats, "omittedBytes");
            if (destination.isFile()) omitted += destination.length();
            stats.addProperty("omittedBytes", omitted);
            Files.move(current.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            data.addProperty("logRotated", true);
        }
        try (FileOutputStream out = new FileOutputStream(current, true)) {
            if (source.header != null && current.length() == 0) out.write((source.header + "\n").getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
        }
        JsonObject stats = logStats(source);
        stats.addProperty("writtenBytes", number(stats, "writtenBytes") + bytes.length);
    }

    private JsonObject logStats(LaunchReportLogRouter.Source source) {
        if (!data.has("logStats")) data.add("logStats", new JsonObject());
        JsonObject stats = data.getAsJsonObject("logStats");
        if (!stats.has(source.fileName())) stats.add(source.fileName(), new JsonObject());
        return stats.getAsJsonObject(source.fileName());
    }

    private static long number(JsonObject object, String key) { return object.has(key) ? object.get(key).getAsLong() : 0; }

    public void checkpoint() throws IOException { persist(); }
    void alignStart(long startedAt) { data.addProperty("startedAt", startedAt); }

    public void appLog(String text) throws IOException {
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            beginBatch();
            while ((line = reader.readLine()) != null) {
                if (line.length() > MAX_LINE_CHARS) LaunchDiagnosis.increment(data, "oversizedLines");
                String safe = redactor.clean(line);
                append(Source.APP, safe);
                java.util.regex.Matcher tag = APP_TAG.matcher(safe);
                if (!tag.find()) continue;
                Source source = LaunchReportLogRouter.taggedSource(tag.group(3).trim());
                if (source != null) append(source, safe);
                long ms = LaunchReportLogcat.epochMillis(tag.group(1)) - number(data, "startedAt");
                diagnose(Source.APP, Math.max(0, ms), safe.substring(tag.start(3)), tag.group(2));
            }
        } finally { endBatch(); }
    }

    public void processStarted(long processId, int pid, long elapsedMs) throws IOException {
        timeline(elapsedMs, "process_started id=" + processId + " pid=" + pid);
        event(Source.PROCESSES, elapsedMs, "started id=" + processId + " pid=" + pid);
        if (!data.has("processes")) data.add("processes", new JsonArray());
        JsonArray processes = data.getAsJsonArray("processes");
        if (processes.size() >= 64) return;
        JsonObject process = new JsonObject();
        process.addProperty("id", processId);
        process.addProperty("pid", pid);
        process.addProperty("startedAfterMs", elapsedMs);
        process.addProperty("role", "app_child");
        processes.add(process);
        persist();
    }

    public void guestPid(int pid) throws IOException {
        if (data.has("processes")) for (JsonElement item : data.getAsJsonArray("processes")) {
            JsonObject process = item.getAsJsonObject();
            if (process.get("pid").getAsInt() == pid) process.addProperty("role", "guest_launcher");
        }
        persist();
    }

    public void processExited(long processId, int exitCode, long elapsedMs, boolean drained) throws IOException {
        boolean requested = data.has("exitRequestedMs") && elapsedMs >= number(data, "exitRequestedMs");
        String context = (exitCode == 137 ? "possible SIGKILL" : exitCode == 143 ? "possible SIGTERM" : "child exit")
                + (requested ? " after exit request" : " without prior exit request");
        String exit = "process_exited id=" + processId + " code=" + exitCode + " drained=" + drained + " " + context;
        timeline(elapsedMs, exit);
        event(Source.SHUTDOWN, elapsedMs, exit);
        event(Source.PROCESSES, elapsedMs, exit);
        if (!drained) LaunchDiagnosis.increment(data, "incompleteDrains");
        if (data.has("processes")) for (JsonElement item : data.getAsJsonArray("processes")) {
            JsonObject process = item.getAsJsonObject();
            if (process.get("id").getAsLong() != processId) continue;
            process.addProperty("exitCode", exitCode);
            process.addProperty("context", context);
            process.addProperty("exitedAfterMs", elapsedMs);
            process.addProperty("outputDrained", drained);
            persist();
            return;
        }
    }

    public void systemExit(JsonObject info, String trace) throws IOException {
        JsonObject cleaned = info.deepCopy();
        for (Map.Entry<String, JsonElement> field : cleaned.entrySet())
            if (field.getValue().isJsonPrimitive() && field.getValue().getAsJsonPrimitive().isString())
                field.setValue(new JsonPrimitive(redactor.clean(field.getValue().getAsString())));
        data.add("androidExit", cleaned);
        if (trace != null && !trace.isEmpty()) writeText("exit-trace.txt", trace);
        persist();
    }

    private void writeText(String name, String text) throws IOException {
        StringBuilder cleaned = new StringBuilder();
        int limit = name.equals("crash.txt") ? 64 * 1024 : TRACE_BYTES;
        int written = 0;
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String safe = redactor.clean(line) + "\n";
                int bytes = safe.getBytes(StandardCharsets.UTF_8).length;
                if (written + bytes > limit - 64) { cleaned.append("[trace truncated]\n"); break; }
                cleaned.append(safe);
                written += bytes;
            }
        }
        writeAtomic(new File(directory, name), cleaned.toString());
    }

    public void droppedLines(long count) { data.addProperty("droppedLines", count); }

    void captureStats(int peak, Map<Source, Long> losses) {
        data.addProperty("queuePeak", peak);
        long total = 0;
        for (Map.Entry<Source, Long> loss : losses.entrySet()) {
            logStats(loss.getKey()).addProperty("droppedLines", loss.getValue());
            total += loss.getValue();
        }
        droppedLines(total);
    }

    void writeFailed() { LaunchDiagnosis.increment(data, "writeFailures"); }

    void commitLogcat(LaunchReportLogcat.Result result, long until, boolean retry) throws IOException {
        if (!result.text.isEmpty()) appLog(result.text);
        data.addProperty("logcatThrough", result.through);
        if (retry) LaunchDiagnosis.increment(data, "logcatRetries");
        if (result.failure == null) {
            data.remove("logcatPendingFrom");
        } else {
            long since = result.through + 1;
            LaunchDiagnosis.increment(data, "logcatFailures");
            data.addProperty("logcatPendingFrom", since);
            event(Source.CAPTURE, since - number(data, "startedAt"), "Logcat " + result.failure + "; pending interval " + since + ".." + until);
        }
    }

    public void finish(String status) throws IOException {
        finish(status, System.currentTimeMillis());
    }

    void finish(String status, long endedAt) throws IOException {
        data.addProperty("status", status);
        data.addProperty("endedAt", endedAt);
        persist();
    }

    public JsonObject snapshot() {
        JsonObject snapshot = data.deepCopy();
        JsonArray files = new JsonArray();
        for (LaunchReportLogRouter.Source source : LaunchReportLogRouter.Source.values()) {
            if (new File(directory, source.startFileName()).isFile()) files.add(source.startFileName());
            if (new File(directory, source.previousFileName()).isFile()) {
                files.add(source.previousFileName());
                snapshot.addProperty("logRotated", true);
            }
            if (new File(directory, source.fileName()).isFile()) files.add(source.fileName());
        }
        snapshot.add("logFiles", files);
        JsonArray attachments = new JsonArray();
        for (String name : new String[]{"crash.txt", "exit-trace.txt"})
            if (new File(directory, name).isFile()) attachments.add(name);
        snapshot.add("attachments", attachments);
        if (snapshot.get("schemaVersion").getAsInt() == 1) snapshot.addProperty("logLayout", "combined");
        if (new File(directory, "crash.txt").isFile()) snapshot.addProperty("status", "crashed");
        if (snapshot.has("androidExit")) {
            String reason = snapshot.getAsJsonObject("androidExit").get("reason").getAsString();
            if (reason.equals("JAVA_CRASH") || reason.equals("NATIVE_CRASH")) snapshot.addProperty("status", "crashed");
        }
        // Re-filter nested evidence too, including secrets registered after capture.
        cleanTree(snapshot);
        return snapshot;
    }

    private void cleanTree(JsonElement value) {
        if (value.isJsonObject()) for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
            JsonElement item = entry.getValue();
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString())
                entry.setValue(new JsonPrimitive(redactor.clean(item.getAsString())));
            else cleanTree(item);
        }
        else if (value.isJsonArray()) for (JsonElement item : value.getAsJsonArray()) cleanTree(item);
    }

    public File export(File exports) throws IOException {
        if (!exports.isDirectory() && !exports.mkdirs()) throw new IOException("Cannot create report export directory");
        JsonObject snapshot = snapshot();
        // Only the ZIP manifest has relative paths. Local readers and evidence use flat IDs.
        Map<String, File> entries = new java.util.LinkedHashMap<>();
        for (String key : new String[]{"logFiles", "attachments"}) {
            JsonArray paths = new JsonArray();
            for (JsonElement item : snapshot.getAsJsonArray(key)) {
                String name = item.getAsString();
                String path = Folder.archivePath(name);
                entries.put(path, new File(directory, name));
                paths.add(path);
            }
            snapshot.add(key, paths);
        }
        File file = File.createTempFile("CronyX-launch-" + data.get("id").getAsString().substring(0, 8) + "-", ".zip", exports);
        try (ZipOutputStream zip = new ZipOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(file)))) {
            entry(zip, "report.json", JSON.toJson(snapshot));
            entry(zip, "report.txt", summary(snapshot));
            if (snapshot.has("diagnosisVersion")) entry(zip, "DIAGNOSIS.txt", LaunchDiagnosis.describe(snapshot));
            for (Map.Entry<String, File> item : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(item.getKey()));
                redactor.copy(item.getValue(), zip);
                zip.closeEntry();
            }
        } catch (IOException | RuntimeException e) {
            file.delete();
            throw e;
        }
        // Export files can be held by a receiving app. Keep several distinct snapshots.
        File[] files = exports.listFiles((dir, name) -> name.startsWith("CronyX-launch-") && name.endsWith(".zip"));
        if (files != null) {
            java.util.Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            for (int i = 6; i < files.length; i++) if (!files[i].equals(file)) files[i].delete();
        }
        return file;
    }

    public static void crash(File root, String id, String text, Redactor redactor) throws IOException {
        File directory = reportDirectory(root, id);
        if (directory.isDirectory()) new LaunchReportStore(directory, redactor, new JsonObject()).writeText("crash.txt", text);
    }

    private void persist() throws IOException {
        String json = JSON.toJson(data);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_METADATA_BYTES) throw new IOException("Report metadata limit exceeded");
        writeAtomic(new File(directory, "report.json"), json);
    }

    private static String shorten(String text, int limit) {
        return text.length() > limit ? text.substring(0, limit) + " [truncated]" : text;
    }

    private static File reportDirectory(File root, String id) throws IOException {
        if (id == null || !REPORT_ID.matcher(id).matches()) throw new IOException("Invalid report ID");
        return new File(root, id);
    }

    private static void writeAtomic(File file, String text) throws IOException {
        File temp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { temp.delete(); }
    }

    private static String read(File file, int limit) throws IOException {
        if (file.length() > limit) throw new IOException("Report file exceeds limit");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[(int)Math.min(limit, file.length()) + 1];
            int size = 0, count;
            while (size < bytes.length && (count = in.read(bytes, size, bytes.length - size)) != -1) size += count;
            if (size > limit) throw new IOException("Report file exceeds limit");
            return new String(bytes, 0, size, StandardCharsets.UTF_8);
        }
    }

    private static void entry(ZipOutputStream zip, String name, String value) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    public static String summary(JsonObject snapshot) {
        StringBuilder out = new StringBuilder("CronyX launch report\n\n");
        out.append(brief(snapshot));
        for (String key : new String[]{"id", "startedAt", "endedAt", "windowObserved", "firstWindowAfterMs", "firstCompositorFrameMs", "droppedLines", "logRotated"})
            if (snapshot.has(key)) out.append(key).append(": ").append(snapshot.get(key).getAsString()).append('\n');
        if (snapshot.has("metrics")) {
            out.append("\nSampled metrics (available samples only):\n");
            out.append("windowUpdatesPerSec counts X11 window updates or Wayland game frames, not physical screen presents.\n")
                    .append("presentFps counts accepted Vulkan compositor presents, including generated frames, not display scanout or game-engine FPS.\n")
                    .append("Frame intervals include idle/background time. Guest tree RSS sums readable processes and may count shared pages more than once.\n")
                    .append("appCpuPctOneCore: 100% = one CPU core. guestLauncherRssKiB excludes descendants.\n")
                    .append("Sensor readings depend on device support. batteryNetW is net battery power, not app power.\n");
            snapshot.getAsJsonObject("metrics").entrySet().forEach(e -> out.append(e.getKey()).append(": ").append(e.getValue()).append('\n'));
        }
        out.append("\nConfiguration at launch (selected fields, no account credentials):\n");
        snapshot.getAsJsonObject("fields").entrySet().forEach(e -> out.append(e.getKey()).append(": ").append(e.getValue().getAsString()).append('\n'));
        if (snapshot.has("observed")) {
            out.append("\nObserved in component output (each entry includes its evidence; may include helper processes):\n");
            snapshot.getAsJsonArray("observed").forEach(e -> out.append(e).append('\n'));
        }
        if (snapshot.has("processes")) {
            out.append("\nChild process exits (guest_launcher exit is not necessarily the game exit):\n");
            snapshot.getAsJsonArray("processes").forEach(e -> out.append(e).append('\n'));
        }
        if (snapshot.has("androidExit")) out.append("\nAndroid process exit:\n").append(snapshot.get("androidExit")).append('\n');
        out.append("\nObserved stages:\n");
        snapshot.getAsJsonArray("stages").forEach(e -> {
            JsonObject stage = e.getAsJsonObject();
            out.append(stage.get("elapsedMs").getAsLong()).append(" ms  ").append(stage.get("stage").getAsString())
                    .append("  ").append(stage.get("detail").getAsString()).append('\n');
        });
        out.append("\nLog files:\n");
        snapshot.getAsJsonArray("logFiles").forEach(e -> out.append(e.getAsString()).append('\n'));
        if (snapshot.has("attachments")) snapshot.getAsJsonArray("attachments").forEach(e -> out.append(e.getAsString()).append('\n'));
        if ("combined".equals(snapshot.get("logLayout").getAsString()))
            out.append("This older report contains combined process output. New debug launches use separate component logs.\n");
        return out.append("\nNotes:\nProcess output is captured only while the launch session is attached.\n")
                .append("Errors and warnings are matched log messages, not confirmed crash causes.\n")
                .append("Debug launches enable verbose Wine, Box/FEX and graphics logging for this session.\n")
                .append("Component logger prefixes select the file; unrecognized output is kept in process.log.\n")
                .append(snapshot.has("diagnosisVersion") ? "Head + two rotating tails: Wine up to 64 MiB, app/CSV 16 MiB each, other logs 2 MiB each.\n" : "Legacy log retention.\n")
                .append("Per-file capture statistics: ").append(snapshot.has("logStats") ? snapshot.get("logStats") : "unknown (legacy report)").append('\n')
                .append("Queue overflow is counted in droppedLines. app.log contains a bounded snapshot of this app process only.\n")
                .append("An observed window does not prove successful gameplay. Interrupted does not establish a crash cause.\n")
                .append("No full system logcat, memory dump, save files or raw account configuration is included.\n").toString();
    }

    static String brief(JsonObject snapshot) {
        StringBuilder text = new StringBuilder();
        JsonObject fields = snapshot.getAsJsonObject("fields");
        for (String key : new String[]{"game.title", "device.model", "device.soc", "device.android", "host.gpu", "graphics.driver", "wine.resolved", "display.backend"})
            if (fields.has(key)) text.append(key).append(": ").append(fields.get(key).getAsString()).append('\n');
        if (snapshot.has("endedAt")) text.append("Duration ms: ").append(Math.max(0, number(snapshot,"endedAt") - number(snapshot,"startedAt"))).append('\n');
        if (snapshot.has("androidExit")) text.append("Android: ").append(snapshot.getAsJsonObject("androidExit").get("reason")).append('\n');
        for (String key : new String[]{"status", "lastStage", "gameWindowObserved", "firstGameWindowMs", "presentSource", "lowMemoryAfterMs", "errorCount", "warningCount", "noiseCount", "lastSignal", "lastError"})
            if (snapshot.has(key)) text.append(key).append(": ").append(snapshot.get(key).getAsString()).append('\n');
        if (snapshot.has("metrics")) {
            JsonObject metrics = snapshot.getAsJsonObject("metrics");
            for (String key : new String[]{"freeRamMiB", "appRssKiB", "guestLauncherRssKiB", "guestTreeRssKiB", "presentFps", "p95FrameMs", "windowUpdatesPerSec", "gpuPct", "thermalStatus"}) {
                if (!metrics.has(key)) continue;
                JsonObject m = metrics.getAsJsonObject(key);
                text.append(key).append(" (min / avg / max): ").append(m.get("min")).append(" / ")
                        .append(String.format(java.util.Locale.ROOT, "%.1f", m.get("avg").getAsDouble())).append(" / ").append(m.get("max")).append('\n');
            }
        }
        return text.toString();
    }

    public static List<LaunchReportStore> history(File root, Redactor redactor) {
        List<LaunchReportStore> result = new ArrayList<>();
        File[] dirs = root.listFiles(file -> file.isDirectory() && REPORT_ID.matcher(file.getName()).matches());
        if (dirs != null) for (File dir : dirs) {
            try { result.add(open(root, dir.getName(), redactor)); }
            catch (IOException ignored) { /* An incomplete or unrelated directory is not a report. */ }
        }
        result.sort(Comparator.comparingLong((LaunchReportStore store) -> number(store.data, "startedAt")).reversed());
        return result;
    }

    public String gameKey() {
        JsonObject fields = data.getAsJsonObject("fields");
        return fields.has("game.key") ? fields.get("game.key").getAsString() : "legacy";
    }

    public void pruneHistory(File root) { prune(root, data.get("id").getAsString()); }

    private static void prune(File root, String activeId) {
        List<LaunchReportStore> reports = history(root, new Redactor());
        Map<String, Integer> perGame = new HashMap<>();
        int retained = 0;
        // The active report counts against both limits, even with equal filesystem timestamps.
        try { perGame.put(open(root, activeId, new Redactor()).gameKey(), 1); retained = 1; }
        catch (IOException ignored) { }
        for (LaunchReportStore report : reports) {
            File dir = report.directory;
            if (dir.getName().equals(activeId)) continue;
            String key = report.gameKey();
            int count = perGame.getOrDefault(key, 0);
            if (retained < MAX_REPORTS && count < REPORTS_PER_GAME) {
                perGame.put(key, count + 1);
                retained++;
                continue;
            }
            // Only known files owned by this feature; never recurse into arbitrary directories.
            for (String name : new String[]{"report.json", "report.json.tmp", "crash.txt", "crash.txt.tmp", "exit-trace.txt", "exit-trace.txt.tmp"})
                new File(dir, name).delete();
            for (LaunchReportLogRouter.Source source : LaunchReportLogRouter.Source.values()) {
                new File(dir, source.fileName()).delete();
                new File(dir, source.previousFileName()).delete();
                new File(dir, source.startFileName()).delete();
            }
            dir.delete();
        }
    }

    public List<String> files() {
        return files(snapshot());
    }

    static List<String> files(JsonObject snapshot) {
        List<String> result = new ArrayList<>();
        result.add("report.txt");
        result.add("report.json");
        if (snapshot.has("diagnosisVersion")) result.add("DIAGNOSIS.txt");
        for (String key : new String[]{"logFiles", "attachments"})
            for (JsonElement item : snapshot.getAsJsonArray(key)) result.add(item.getAsString());
        return result;
    }

    public static final class Fragment {
        public final String text;
        public final long totalBytes;
        public final boolean clipped, fromStart;
        Fragment(String text, long totalBytes, boolean clipped, boolean fromStart) {
            this.text = text; this.totalBytes = totalBytes; this.clipped = clipped; this.fromStart = fromStart;
        }
    }

    public Fragment fragment(String name, boolean fromStart) throws IOException {
        if (!files().contains(name)) throw new IOException("Unknown report file");
        if (name.equals("report.json") || name.equals("report.txt") || name.equals("DIAGNOSIS.txt")) {
            String text = name.equals("report.json") ? JSON.toJson(snapshot()) : name.equals("report.txt") ? summary(snapshot()) : LaunchDiagnosis.describe(snapshot());
            return new Fragment(text, text.getBytes(StandardCharsets.UTF_8).length, false, fromStart);
        }
        File file = new File(directory, name);
        long total = file.length();
        byte[] bytes = new byte[(int) Math.min(total, VIEW_BYTES)];
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            if (!fromStart) input.seek(Math.max(0, total - bytes.length));
            input.readFully(bytes);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        boolean clipped = total > bytes.length;
        if (clipped) {
            // Drop an incomplete boundary line, which may contain part of an unrecognizable token.
            int boundary = fromStart ? text.lastIndexOf('\n') : text.indexOf('\n');
            text = boundary < 0 ? "" : fromStart ? text.substring(0, boundary + 1) : text.substring(boundary + 1);
        }
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) lines.add(redactor.clean(line));
        }
        if (lines.size() > 4000) {
            lines = fromStart ? lines.subList(0, 4000) : lines.subList(lines.size() - 4000, lines.size());
            clipped = true;
        }
        return new Fragment(String.join("\n", lines), total, clipped, fromStart);
    }

    public File exportFile(File exports, String name) throws IOException {
        if (!files().contains(name)) throw new IOException("Unknown report file");
        if (!exports.isDirectory() && !exports.mkdirs()) throw new IOException("Cannot create log export directory");
        // Distinct names keep a receiver's previous shared copy intact.
        File copy = File.createTempFile("CronyX-" + name + "-", name.endsWith(".csv") ? ".csv" : ".txt", exports);
        try (FileOutputStream out = new FileOutputStream(copy)) {
            if (name.equals("report.json") || name.equals("report.txt") || name.equals("DIAGNOSIS.txt"))
                out.write(fragment(name, true).text.getBytes(StandardCharsets.UTF_8));
            else redactor.copy(new File(directory, name), out);
        } catch (IOException | RuntimeException e) { copy.delete(); throw e; }
        File[] copies = exports.listFiles((dir, file) -> file.startsWith("CronyX-") && (file.endsWith(".txt") || file.endsWith(".csv")));
        if (copies != null) {
            java.util.Arrays.sort(copies, Comparator.comparingLong(File::lastModified).reversed());
            for (int i = 12; i < copies.length; i++) if (!copies[i].equals(copy)) copies[i].delete();
        }
        return copy;
    }
}
