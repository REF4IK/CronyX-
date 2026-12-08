package com.winlator.cmod.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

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
    private static final int MAX_METADATA_BYTES = 256 * 1024;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Pattern REPORT_ID = Pattern.compile("[0-9a-f-]{36}");
    private final File directory;
    private final Redactor redactor;
    private final JsonObject data;
    private final LaunchReportLogRouter logs = new LaunchReportLogRouter();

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
                result = BEARER.matcher(result).replaceAll("Bearer [REDACTED]");
                result = ASSIGNMENT.matcher(result).replaceAll("$1[REDACTED]");
                result = URL_PASSWORD.matcher(result).replaceAll("$1[REDACTED]@");
                result = EMAIL.matcher(result).replaceAll("[EMAIL]");
                result = JWT.matcher(result).replaceAll("[REDACTED]");
                return STEAM_ID.matcher(result).replaceAll("[STEAM_ID]");
            } catch (RuntimeException e) { return "[diagnostic line withheld]"; }
        }

        private String cleanFile(File file, int limit) throws IOException {
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new StringReader(read(file, limit)))) {
                String line;
                while ((line = reader.readLine()) != null) out.append(clean(line)).append('\n');
            }
            return out.toString();
        }
    }

    private LaunchReportStore(File directory, Redactor redactor, JsonObject data) {
        this.directory = directory;
        this.redactor = redactor;
        this.data = data;
    }

    public static LaunchReportStore create(File root, String id, Map<String, String> fields,
                                          Redactor redactor) throws IOException {
        File directory = reportDirectory(root, id);
        if (!directory.mkdirs()) throw new IOException("Cannot create launch report");
        JsonObject data = new JsonObject();
        data.addProperty("schemaVersion", 3);
        data.addProperty("logLayout", "components");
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
            if (target.size() >= 128 && !target.has(entry.getKey())) continue;
            if (!Redactor.isSecretKey(entry.getKey()))
                target.addProperty(entry.getKey(), shorten(redactor.clean(entry.getValue()), 256));
        }
        persist();
    }

    public void stage(String code, long elapsedMs, String detail) throws IOException {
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
        if (text.isEmpty()) {
            append(logs.source(streamId, text), prefix);
            return;
        }
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) {
                LaunchReportLogRouter.Source source = logs.source(streamId, line);
                String cleaned = redactor.clean(line);
                append(source, prefix + cleaned);
                LaunchReportObservations.record(data, source, streamId, elapsedMs, cleaned);
            }
        }
    }

    private void append(LaunchReportLogRouter.Source source, String line) throws IOException {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        File current = new File(directory, source.fileName());
        File head = new File(directory, source.startFileName());
        int limit = head.isFile() ? TAIL_BYTES : LOG_BYTES;
        if (current.length() + bytes.length > limit) {
            File destination = head.isFile() ? new File(directory, source.previousFileName()) : head;
            JsonObject stats = logStats(source);
            long omitted = number(stats, "omittedBytes");
            if (destination.isFile()) omitted += destination.length();
            stats.addProperty("omittedBytes", omitted);
            Files.move(current.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            data.addProperty("logRotated", true);
        }
        try (FileOutputStream out = new FileOutputStream(current, true)) { out.write(bytes); }
    }

    private JsonObject logStats(LaunchReportLogRouter.Source source) {
        if (!data.has("logStats")) data.add("logStats", new JsonObject());
        JsonObject stats = data.getAsJsonObject("logStats");
        if (!stats.has(source.fileName())) stats.add(source.fileName(), new JsonObject());
        return stats.getAsJsonObject(source.fileName());
    }

    private static long number(JsonObject object, String key) { return object.has(key) ? object.get(key).getAsLong() : 0; }

    public void checkpoint() throws IOException { persist(); }

    public void appLog(String text) throws IOException {
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) append(LaunchReportLogRouter.Source.APP, redactor.clean(line));
        }
    }

    public void processStarted(long processId, int pid, long elapsedMs) throws IOException {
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
        if (data.has("processes")) for (JsonElement item : data.getAsJsonArray("processes")) {
            JsonObject process = item.getAsJsonObject();
            if (process.get("id").getAsLong() != processId) continue;
            process.addProperty("exitCode", exitCode);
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

    public void finish(String status) throws IOException {
        data.addProperty("status", status);
        data.addProperty("endedAt", System.currentTimeMillis());
        persist();
    }

    public JsonObject snapshot() {
        JsonObject snapshot = data.deepCopy();
        snapshot.getAsJsonObject("fields").entrySet().forEach(e -> e.setValue(new JsonPrimitive(redactor.clean(e.getValue().getAsString()))));
        snapshot.getAsJsonArray("stages").forEach(e -> {
            JsonObject event = e.getAsJsonObject();
            event.addProperty("detail", redactor.clean(event.get("detail").getAsString()));
        });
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
        File file = File.createTempFile("CronyX-launch-" + data.get("id").getAsString().substring(0, 8) + "-", ".zip", exports);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            entry(zip, "report.json", JSON.toJson(snapshot));
            entry(zip, "report.txt", summary(snapshot));
            for (JsonElement log : snapshot.getAsJsonArray("logFiles")) {
                String name = log.getAsString();
                File source = new File(directory, name);
                entry(zip, name, redactor.cleanFile(source, LOG_BYTES));
            }
            File crash = new File(directory, "crash.txt");
            if (crash.isFile()) entry(zip, "crash.txt", redactor.cleanFile(crash, 64 * 1024));
            File trace = new File(directory, "exit-trace.txt");
            if (trace.isFile()) entry(zip, "exit-trace.txt", redactor.cleanFile(trace, TRACE_BYTES));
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
            byte[] bytes = new byte[limit + 1];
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
        for (String key : new String[]{"id", "startedAt", "endedAt", "status", "lastStage", "windowObserved", "firstWindowAfterMs", "droppedLines", "logRotated"})
            if (snapshot.has(key)) out.append(key).append(": ").append(snapshot.get(key).getAsString()).append('\n');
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
        if ("combined".equals(snapshot.get("logLayout").getAsString()))
            out.append("This older report contains combined process output. New debug launches use separate component logs.\n");
        return out.append("\nNotes:\nProcess output is captured only while the launch session is attached.\n")
                .append("Debug launches enable verbose Wine, Box/FEX and graphics logging for this session.\n")
                .append("Component logger prefixes select the file; unrecognized output is kept in process.log.\n")
                .append("Each component keeps its first 1 MiB and two rotating 512 KiB tail segments (up to 2 MiB total).\n")
                .append("Omitted middle bytes per component: ").append(snapshot.has("logStats") ? snapshot.get("logStats") : "unknown (legacy report)").append('\n')
                .append("Queue overflow is counted in droppedLines. app.log contains a bounded snapshot of this app process only.\n")
                .append("An observed window does not prove successful gameplay. Interrupted does not establish a crash cause.\n")
                .append("No full system logcat, memory dump, save files or raw account configuration is included.\n").toString();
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
        List<String> result = new ArrayList<>();
        result.add("report.txt");
        result.add("report.json");
        for (JsonElement item : snapshot().getAsJsonArray("logFiles")) result.add(item.getAsString());
        for (String name : new String[]{"crash.txt", "exit-trace.txt"})
            if (new File(directory, name).isFile()) result.add(name);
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
        if (name.equals("report.json") || name.equals("report.txt")) {
            String text = name.equals("report.json") ? JSON.toJson(snapshot()) : summary(snapshot());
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
        File copy = File.createTempFile("CronyX-" + name + "-", ".txt", exports);
        try {
            String text = name.equals("report.json") ? JSON.toJson(snapshot()) : name.equals("report.txt") ? summary(snapshot())
                    : redactor.cleanFile(new File(directory, name), LOG_BYTES);
            try (FileOutputStream out = new FileOutputStream(copy)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
        } catch (IOException | RuntimeException e) { copy.delete(); throw e; }
        File[] copies = exports.listFiles((dir, file) -> file.startsWith("CronyX-") && file.endsWith(".txt"));
        if (copies != null) {
            java.util.Arrays.sort(copies, Comparator.comparingLong(File::lastModified).reversed());
            for (int i = 12; i < copies.length; i++) if (!copies[i].equals(copy)) copies[i].delete();
        }
        return copy;
    }
}
