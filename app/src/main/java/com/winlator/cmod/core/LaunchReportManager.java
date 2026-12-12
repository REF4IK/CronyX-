package com.winlator.cmod.core;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import com.google.gson.JsonObject;
import com.winlator.cmod.BuildConfig;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** One bounded process-output listener; all ordinary disk work runs on a single background worker. */
public final class LaunchReportManager {
    private static final String TAG = "LaunchReport";
    private static final AtomicBoolean initialized = new AtomicBoolean();
    private static final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            task.run();
        }, "launch-report");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Session active;

    private LaunchReportManager() {}

    private static File root(Context context) { return new File(context.getFilesDir(), "launch-reports"); }

    public static void initialize(Context context) {
        Context app = context.getApplicationContext();
        if (!initialized.compareAndSet(false, true)) return;
        worker.execute(() -> {
            if (!isMainProcess(app)) return;
            try {
                for (LaunchReportStore previous : LaunchReportStore.history(root(app), new LaunchReportStore.Redactor())) {
                    if (ownerAlive(previous.snapshot())) continue;
                    try {
                        LaunchReportExitReasons.recover(app, previous, System.currentTimeMillis());
                        previous.recover();
                    } catch (Exception e) { Log.w(TAG, "Cannot recover one launch report", e); }
                }
            } catch (Exception e) { Log.w(TAG, "Cannot recover previous launch report", e); }
        });
    }

    public static Session begin(Context context, String restoredId, boolean debugMode) {
        Session previous = active;
        if (!debugMode) {
            if (previous != null) previous.finish("interrupted");
            return null;
        }
        initialize(context);
        if (previous != null && previous.id.equals(restoredId) && !previous.closed.get()) return previous;
        if (previous != null) previous.finish("interrupted");
        Session session = new Session(context.getApplicationContext());
        active = session;
        worker.execute(session::create);
        ProcessHelper.addDebugCallback(session);
        return session;
    }

    public static void attach(Session session) {
        if (session != null && !session.closed.get()) ProcessHelper.addDebugCallback(session);
    }

    public static final class Session implements ProcessHelper.DebugProcessCallback {
        public final String id = UUID.randomUUID().toString();
        private final Context app;
        private final long start = SystemClock.elapsedRealtime();
        private final long startedAt = System.currentTimeMillis();
        private final ArrayBlockingQueue<OutputLine> pending = new ArrayBlockingQueue<>(128);
        private final AtomicLong dropped = new AtomicLong();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile long outputUntil = Long.MAX_VALUE;
        private final LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        private volatile int containerId = -1;
        private volatile String selectedGameKey;
        private LaunchReportStore store;
        private ScheduledFuture<?> flushTask;
        private long lastCheckpoint, lastAppCapture, appLogSince = startedAt;

        private Session(Context app) { this.app = app; }

        private void create() {
            try {
                Map<String, String> fields = new LinkedHashMap<>();
                fields.put("app.package", app.getPackageName());
                fields.put("app.version", BuildConfig.VERSION_NAME);
                fields.put("app.versionCode", String.valueOf(BuildConfig.VERSION_CODE));
                fields.put("app.pid", String.valueOf(Process.myPid()));
                fields.put("app.processName", processName(app));
                fields.put("app.processStartTicks", processStartTicks("self"));
                fields.put("launch.debugMode", "true");
                fields.put("device.manufacturer", Build.MANUFACTURER);
                fields.put("device.model", Build.MODEL);
                fields.put("device.hardware", Build.HARDWARE);
                fields.put("device.android", Build.VERSION.RELEASE);
                fields.put("device.api", String.valueOf(Build.VERSION.SDK_INT));
                fields.put("device.abis", String.join(", ", Build.SUPPORTED_ABIS));
                store = LaunchReportStore.create(root(app), id, fields, redactor);
                lastCheckpoint = SystemClock.elapsedRealtime();
                store.stage("launch_requested", 0, "");
                captureAppLog();
                if (!closed.get()) flushTask = worker.scheduleWithFixedDelay(this::drainSafely, 250, 250, TimeUnit.MILLISECONDS);
            } catch (Exception e) { Log.w(TAG, "Launch report is unavailable", e); }
        }

        @Override public void call(String line) { onOutput(0, line); }

        @Override public void onOutput(long streamId, String line) {
            if (SystemClock.elapsedRealtime() > outputUntil || line == null) return;
            // No disk operations, redaction, waiting or unbounded allocation under ProcessHelper's callback lock.
            String text = line.length() > LaunchReportStore.MAX_LINE_CHARS ? "[oversized process line omitted]" : line;
            if (!pending.offer(new OutputLine(streamId, SystemClock.elapsedRealtime() - start, text))) dropped.incrementAndGet();
        }

        public void stage(String code) { stage(code, ""); }

        public void request(String title, int requestedContainerId) {
            request(title, requestedContainerId, null);
        }

        public void request(String title, int requestedContainerId, String requestedGameKey) {
            selectedGameKey = requestedGameKey != null ? requestedGameKey : gameKey(requestedContainerId, null);
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("requested.containerId", String.valueOf(requestedContainerId));
            fields.put("game.key", selectedGameKey);
            if (title != null && !title.isEmpty()) fields.put("game.title", title);
            update(fields);
        }

        public void stage(String code, String detail) {
            if (closed.get()) return;
            long elapsed = SystemClock.elapsedRealtime() - start;
            worker.execute(() -> {
                try { if (store != null) store.stage(code, elapsed, detail); }
                catch (Exception e) { Log.w(TAG, "Cannot record launch stage", e); }
            });
        }

        public void configuration(Container container, Shortcut shortcut, WineInfo wine, Map<String, String> resolved) {
            if (closed.get()) return;
            Map<String, String> fields = new LinkedHashMap<>(resolved);
            if (container != null) {
                containerId = container.id;
                selectedGameKey = gameKey(container.id, shortcut);
                fields.put("container.id", String.valueOf(container.id));
                fields.put("game.key", selectedGameKey);
                fields.put("container.name", container.getName());
                fields.put("game.title", shortcut != null ? shortcut.name : container.getName());
                fields.put("wine.selected", container.getWineVersion());
                fields.put("box64.version", container.getBox64Version());
                fields.put("fex.version", container.getFEXCoreVersion());
                fields.put("box64.preset", extra(shortcut, "box64Preset", container.getBox64Preset()));
                fields.put("fex.preset", extra(shortcut, "fexcorePreset", container.getFEXCorePreset()));
                fields.put("cross86.preset", extra(shortcut, "cross86Preset", container.getCross86Preset()));
                fields.put("cpu.affinity", extra(shortcut, "cpuList", container.getCPUList(true)));
                fields.put("cpu.affinityWow64", extra(shortcut, "cpuListWoW64", container.getCPUListWoW64(true)));
                fields.put("display.renderer", container.getDisplayRenderer());
                fields.put("display.x11Server", container.getX11Server());
            }
            if (wine != null) {
                fields.put("wine.resolved", wine.identifier());
                fields.put("wine.architecture", wine.getArch());
            }
            update(fields);
        }

        private void update(Map<String, String> fields) {
            worker.execute(() -> {
                try {
                    if (store != null) {
                        store.update(fields);
                        if (fields.containsKey("game.key")) store.pruneHistory(root(app));
                    }
                }
                catch (Exception e) { Log.w(TAG, "Cannot record launch configuration", e); }
            });
        }

        private void drainSafely() {
            try {
                drain();
                if (!closed.get() && SystemClock.elapsedRealtime() - lastAppCapture >= 10000) captureAppLog();
            }
            catch (Exception e) { Log.w(TAG, "Cannot append process output", e); pending.clear(); }
        }

        private void drain() throws IOException {
            if (!storePresent()) { pending.clear(); return; }
            OutputLine line;
            int remaining = 128;
            while (remaining-- > 0 && (line = pending.poll()) != null)
                if (store != null) store.log(line.streamId, line.elapsedMs, line.text);
            if (store != null) store.droppedLines(dropped.get());
            long now = SystemClock.elapsedRealtime();
            if (store != null && now - lastCheckpoint >= 1000) { store.checkpoint(); lastCheckpoint = now; }
        }

        private void captureAppLog() throws IOException {
            if (!storePresent()) return;
            long until = System.currentTimeMillis();
            store.appLog(LaunchReportLogcat.capture(Process.myPid(), appLogSince, until));
            appLogSince = until;
            lastAppCapture = SystemClock.elapsedRealtime();
        }

        private boolean storePresent() { return store != null && new File(root(app), id + "/report.json").isFile(); }

        @Override public void onProcessStarted(long processId, int pid) {
            if (closed.get()) return;
            long elapsed = SystemClock.elapsedRealtime() - start;
            worker.execute(() -> {
                try { if (store != null) store.processStarted(processId, pid, elapsed); }
                catch (Exception e) { Log.w(TAG, "Cannot record child process", e); }
            });
        }

        @Override public void onProcessExited(long processId, int exitCode, boolean outputDrained) {
            long elapsed = SystemClock.elapsedRealtime() - start;
            worker.execute(() -> {
                try {
                    drain();
                    // Keep a late exit bound to the original session, even after another launch starts.
                    if (storePresent())
                        store.processExited(processId, exitCode, elapsed, outputDrained);
                } catch (Exception e) { Log.w(TAG, "Cannot record child exit", e); }
            });
        }

        public void finish(String outcome) {
            if (!closed.compareAndSet(false, true)) return;
            outputUntil = SystemClock.elapsedRealtime() + 1500;
            ProcessHelper.removeDebugCallback(this);
            if (active == this) active = null;
            worker.execute(() -> {
                if (flushTask != null) flushTask.cancel(false);
                drainSafely();
                try { if (storePresent()) store.finish(outcome); }
                catch (Exception e) { Log.w(TAG, "Cannot finish launch report", e); }
            });
            worker.schedule(() -> {
                drainSafely();
                try { if (storePresent()) { captureAppLog(); store.checkpoint(); } }
                catch (Exception e) { Log.w(TAG, "Cannot append final launch diagnostics", e); }
            }, 1500, TimeUnit.MILLISECONDS);
        }
    }

    private static final class OutputLine {
        final long streamId, elapsedMs;
        final String text;

        OutputLine(long streamId, long elapsedMs, String text) {
            this.streamId = streamId;
            this.elapsedMs = elapsedMs;
            this.text = text;
        }
    }

    private static String extra(Shortcut shortcut, String key, String fallback) {
        return shortcut != null ? shortcut.getExtra(key, fallback) : fallback;
    }

    /** Existing shortcut UUID, or a digest of its target when no UUID has been assigned yet. */
    public static String gameKey(int containerId, Shortcut shortcut) {
        String prefix = "container:" + containerId + ":";
        if (shortcut == null) return prefix + "desktop";
        String uuid = shortcut.getExtra("uuid", "");
        String identity = uuid.isEmpty() ? "target:" + shortcut.path : "uuid:" + uuid;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(prefix);
            for (byte value : hash) key.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            return key.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Called at the launcher boundary, after final env merge; secret values are used only for redaction. */
    public static void guestEnvironment(Container container, EnvVars env, String runtime) {
        Session session = active;
        if (session == null || session.closed.get() || session.containerId < 0
                || (container != null && session.containerId != container.id)) return;
        LaunchDebugConfig.apply(env);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("runtime.launcher", runtime);
        for (String key : env) {
            String value = env.get(key);
            session.redactor.register(key, value);
            if (LaunchReportStore.Redactor.isSecretKey(key)) continue;
            if (key.startsWith("BOX64_") || key.startsWith("BOX86_") || key.startsWith("FEX_") || key.startsWith("CROSS86_") || key.startsWith("DXVK_")
                    || key.startsWith("VKD3D_") || key.startsWith("MESA_") || key.startsWith("GALLIUM_")
                    || key.equals("HODLL") || key.equals("HODLL64") || key.equals("WINEDEBUG") || key.equals("WINEDLLOVERRIDES")
                    || key.equals("WINEESYNC") || key.equals("WINEFSYNC") || key.equals("PULSE_LATENCY_MSEC")) {
                fields.put("env." + key, value);
            }
        }
        session.update(fields);
        session.stage("guest_execution_requested", runtime);
    }

    public static void guestPid(Container container, int pid) {
        Session session = active;
        if (session != null && !session.closed.get() && (container == null || session.containerId == container.id)) {
            session.stage(pid > 0 ? "guest_pid_observed" : "guest_pid_unavailable", String.valueOf(pid));
            worker.execute(() -> {
                try { if (session.store != null) session.store.guestPid(pid); }
                catch (Exception e) { Log.w(TAG, "Cannot identify guest launcher", e); }
            });
        }
    }

    public static final class Summary {
        public final String id, title, status, lastStage, gameKey, androidReason, observed;
        public final List<String> files;
        public final Integer launcherExitCode, androidStatus;
        public final long startedAt, droppedLines;
        public final boolean windowObserved;

        private Summary(JsonObject data) {
            id = data.get("id").getAsString();
            JsonObject fields = data.getAsJsonObject("fields");
            title = fields.has("game.title") ? fields.get("game.title").getAsString() : "";
            status = data.get("status").getAsString();
            lastStage = data.get("lastStage").getAsString();
            startedAt = data.get("startedAt").getAsLong();
            droppedLines = data.get("droppedLines").getAsLong();
            windowObserved = data.get("windowObserved").getAsBoolean();
            gameKey = fields.has("game.key") ? fields.get("game.key").getAsString() : "legacy";
            androidReason = data.has("androidExit") ? data.getAsJsonObject("androidExit").get("reason").getAsString() : "";
            androidStatus = data.has("androidExit") ? data.getAsJsonObject("androidExit").get("status").getAsInt() : null;
            Integer exit = null;
            if (data.has("processes")) for (com.google.gson.JsonElement item : data.getAsJsonArray("processes")) {
                JsonObject process = item.getAsJsonObject();
                if ("guest_launcher".equals(process.get("role").getAsString()) && process.has("exitCode")) exit = process.get("exitCode").getAsInt();
            }
            launcherExitCode = exit;
            StringBuilder facts = new StringBuilder();
            if (data.has("observed")) for (com.google.gson.JsonElement item : data.getAsJsonArray("observed")) {
                JsonObject fact = item.getAsJsonObject();
                facts.append(fact.get("file").getAsString()).append(" · ").append(fact.get("key").getAsString())
                        .append(": ").append(fact.get("value").getAsString()).append('\n');
            }
            observed = facts.toString().trim();
            List<String> names = new ArrayList<>();
            names.add("report.txt"); names.add("report.json");
            for (com.google.gson.JsonElement item : data.getAsJsonArray("logFiles")) names.add(item.getAsString());
            files = Collections.unmodifiableList(names);
        }
    }

    public static CompletableFuture<Summary> latest(Context context) {
        initialize(context);
        Context app = context.getApplicationContext();
        CompletableFuture<Summary> result = new CompletableFuture<>();
        worker.execute(() -> {
            try {
                LaunchReportStore store = latestStore(app);
                result.complete(store == null ? null : new Summary(store.snapshot()));
            } catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    public static CompletableFuture<File> export(Context context, String id) {
        Context app = context.getApplicationContext();
        CompletableFuture<File> result = new CompletableFuture<>();
        worker.execute(() -> {
            try {
                LaunchReportStore store = storeFor(app, id);
                Session session = active;
                if (session != null && session.id.equals(id)) session.captureAppLog();
                result.complete(store.export(new File(app.getCacheDir(), "launch-report-exports")));
            } catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    public static CompletableFuture<List<Summary>> history(Context context, int containerId, String gameKey) {
        initialize(context);
        Context app = context.getApplicationContext();
        CompletableFuture<List<Summary>> result = new CompletableFuture<>();
        worker.execute(() -> {
            try {
                Session session = active;
                if (session != null) session.drain();
                List<Summary> reports = new ArrayList<>();
                for (LaunchReportStore item : LaunchReportStore.history(root(app), new LaunchReportStore.Redactor())) {
                    LaunchReportStore store = session != null && session.id.equals(item.snapshot().get("id").getAsString()) && session.store != null ? session.store : item;
                    JsonObject snapshot = store.snapshot();
                    JsonObject fields = snapshot.getAsJsonObject("fields");
                    String key = store.gameKey();
                    boolean sameContainer = containerId < 0 || key.startsWith("container:" + containerId + ":")
                            || (fields.has("container.id") && fields.get("container.id").getAsString().equals(String.valueOf(containerId)));
                    if (sameContainer && (gameKey == null || gameKey.equals(key))) reports.add(new Summary(snapshot));
                }
                result.complete(reports);
            } catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    public static CompletableFuture<List<String>> files(Context context, String id) {
        CompletableFuture<List<String>> result = new CompletableFuture<>();
        Context app = context.getApplicationContext();
        worker.execute(() -> {
            try { result.complete(storeFor(app, id).files()); }
            catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    public static CompletableFuture<LaunchReportStore.Fragment> read(Context context, String id, String file, boolean fromStart) {
        CompletableFuture<LaunchReportStore.Fragment> result = new CompletableFuture<>();
        Context app = context.getApplicationContext();
        worker.execute(() -> {
            try { result.complete(storeFor(app, id).fragment(file, fromStart)); }
            catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    public static CompletableFuture<File> exportFile(Context context, String id, String file) {
        CompletableFuture<File> result = new CompletableFuture<>();
        Context app = context.getApplicationContext();
        worker.execute(() -> {
            try { result.complete(storeFor(app, id).exportFile(new File(app.getCacheDir(), "launch-report-files"), file)); }
            catch (Exception e) { result.completeExceptionally(e); }
        });
        return result;
    }

    private static LaunchReportStore storeFor(Context app, String id) throws IOException {
        Session session = active;
        if (session != null && session.id.equals(id) && session.store != null) { session.drain(); return session.store; }
        return LaunchReportStore.open(root(app), id, new LaunchReportStore.Redactor());
    }

    /** In-game viewers stay bound to the playing game rather than a global latest report. */
    public static String activeGameKey() {
        Session session = active;
        return session != null ? session.selectedGameKey : null;
    }

    private static LaunchReportStore latestStore(Context app) throws IOException {
        Session session = active;
        if (session != null) {
            if (session.store == null) throw new IOException("Current launch report could not be created");
            session.drain();
            return session.store;
        }
        return LaunchReportStore.latest(root(app), new LaunchReportStore.Redactor());
    }

    /** Independent atomic marker: never wait for the worker or acquire its locks on a crashing thread. */
    public static void recordCrash(Thread thread, Throwable error) {
        Session session = active;
        if (session == null) return;
        try {
            StringBuilder out = new StringBuilder("Uncaught Java exception in " + thread.getName() + "\n");
            Throwable cause = error;
            for (int depth = 0; cause != null && depth < 4; depth++, cause = cause.getCause()) {
                String message = session.redactor.clean(String.valueOf(cause.getMessage()));
                out.append(cause.getClass().getName()).append(": ")
                        .append(message, 0, Math.min(2048, message.length())).append('\n');
                StackTraceElement[] stack = cause.getStackTrace();
                for (int i = 0; i < Math.min(48, stack.length); i++) out.append("  at ").append(stack[i]).append('\n');
            }
            LaunchReportStore.crash(root(session.app), session.id, out.toString(), session.redactor);
        } catch (Throwable ignored) { /* Reporting must not replace Android's uncaught exception handler. */ }
    }

    private static boolean isMainProcess(Context context) {
        return context.getPackageName().equals(processName(context));
    }

    private static String processName(Context context) {
        if (Build.VERSION.SDK_INT >= 28) return Application.getProcessName();
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] bytes = new byte[256];
            int count = in.read(bytes);
            if (count <= 0) return "";
            String name = new String(bytes, 0, count, StandardCharsets.UTF_8).split("\u0000", 2)[0];
            return name;
        } catch (IOException e) { return ""; }
    }

    private static String processStartTicks(String pid) {
        try (FileInputStream input = new FileInputStream("/proc/" + pid + "/stat")) {
            byte[] bytes = new byte[4096];
            int count = input.read(bytes);
            if (count <= 0) return "";
            String stat = new String(bytes, 0, count, StandardCharsets.UTF_8);
            String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split("\\s+");
            return fields[19]; // field 22: process start time; fields[0] is state, field 3.
        } catch (Exception e) { return ""; }
    }

    private static boolean ownerAlive(JsonObject snapshot) {
        JsonObject fields = snapshot.getAsJsonObject("fields");
        if (!fields.has("app.pid")) return false; // legacy report, no ownership evidence
        String pid = fields.get("app.pid").getAsString();
        if (!pid.matches("[0-9]{1,10}")) return false;
        String saved = fields.has("app.processStartTicks") ? fields.get("app.processStartTicks").getAsString() : "";
        String current = processStartTicks(pid);
        if (!saved.isEmpty() && !current.isEmpty()) return saved.equals(current);
        // When procfs is restricted, do not interrupt a potentially live VR/other app process.
        return new File("/proc/" + pid).isDirectory();
    }
}
