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
import com.winlator.cmod.core.LaunchReportLogRouter.Source;
import com.winlator.cmod.winhandler.WinHandler;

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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
    // Exports requested as the Activity closes must include the final pipe, GPU and Logcat batches.
    private static final Map<String, CompletableFuture<Void>> finalizing = new java.util.concurrent.ConcurrentHashMap<>();
    private static final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
    private static final ScheduledExecutorService logReader = Executors.newSingleThreadScheduledExecutor();

    private LaunchReportManager() {}

    public static boolean isGameClass(String name) {
        String cls = name.trim().toLowerCase(java.util.Locale.ROOT);
        return !cls.isEmpty() && !cls.contains("explorer.exe") && !cls.equals("explorer") && !cls.contains("wfm.exe")
                && !cls.contains("winhandler") && !cls.contains("wineboot") && !cls.contains("steamwebhelper")
                && !cls.equals("steam") && !cls.contains("steam.exe") && !cls.equals("progman") && !cls.equals("#32770");
    }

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
        private final long startNs = SystemClock.elapsedRealtimeNanos();
        private final long start = startNs / 1000000;
        private final long startedAt = System.currentTimeMillis();
        private final LaunchOutputQueue pending = new LaunchOutputQueue();
        private final AtomicBoolean draining = new AtomicBoolean();
        private volatile WinHandler winHandler;
        private final java.util.concurrent.ArrayBlockingQueue<String> processSamples = new java.util.concurrent.ArrayBlockingQueue<>(1024);
        private final java.util.concurrent.atomic.AtomicLong missedProcesses = new java.util.concurrent.atomic.AtomicLong();
        private PresentReader reader;
        private String presentBackend;
        private final LaunchDiagnostics diagnostics;
        private ScheduledFuture<?> samples, captures;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        private volatile int containerId = -1;
        private volatile String selectedGameKey;
        private LaunchReportStore store;
        private ScheduledFuture<?> flushTask;
        private long lastCheckpoint, appLogSince = startedAt;
        private volatile long endedAt = Long.MAX_VALUE;

        private Session(Context app) { this.app = app; diagnostics = new LaunchDiagnostics(app); }
        public void frame() { if (!closed.get()) diagnostics.frame(); }
        public interface PresentReader { long[] read(long owner, boolean stop); }

        public void renderer(String backend, PresentReader source) {
            sampler.execute(() -> {
                if (closed.get()) return;
                if (reader != null) saveSample(new LinkedHashMap<>(), true);
                presentBackend = backend;
                reader = source;
                if (reader != null) saveSample(new LinkedHashMap<>(), false);
            });
        }

        public void observe(WinHandler handler) {
            if (winHandler != null) winHandler.setReportObserver(null);
            winHandler = handler;
            handler.setReportObserver((index, count, p) -> {
                if (p == null || closed.get()) return;
                String line = "Windows " + index + "/" + count + " pid=" + p.pid + " name=" + p.name
                        + " bytes=" + p.memoryUsage + " affinity=" + p.affinityMask + " wow64=" + p.wow64Process;
                if (!processSamples.offer(line)) missedProcesses.incrementAndGet();
            });
        }

        public void window(String text) { event(Source.WINDOWS, text); }
        public void shutdown(String text) { event(Source.SHUTDOWN, text); }
        public void event(String text) {
            event(Source.TIMELINE, text);
        }
        private void event(Source source, String text) {
            long elapsed = SystemClock.elapsedRealtime() - start;
            if (!closed.get()) worker.execute(() -> {
                try { if (storePresent()) store.event(source, elapsed, text); }
                catch (IOException e) { Log.w(TAG, "Timeline unavailable", e); }
            });
        }

        private void describe(Source source, Map<String, String> fields) {
            long elapsed = SystemClock.elapsedRealtime() - start;
            worker.execute(() -> {
                if (!storePresent()) return;
                store.beginBatch();
                try {
                    try {
                        store.describe(source, Collections.singletonMap("snapshot.elapsedMs", String.valueOf(elapsed)));
                        store.describe(source, fields);
                    } finally { store.endBatch(); }
                } catch (IOException e) { Log.w(TAG, "Cannot save diagnostics", e); }
            });
        }

        private void measure() {
            if (closed.get()) return;
            try {
                WinHandler handler = winHandler;
                if (handler != null) handler.sampleProcesses();
                saveSample(diagnostics.sample(), false);
            } catch (RuntimeException | LinkageError e) { event("sample unavailable: " + e.getClass().getSimpleName()); }
        }

        private void saveSample(Map<String, Number> values, boolean stop) {
            String backend = presentBackend;
            long[] times = null;
            try { if (reader != null) times = reader.read(startNs, stop); }
            catch (RuntimeException | LinkageError e) { reader = null; event("present counters unavailable: " + backend); }
            long[] batch = times;
            long nowNs = SystemClock.elapsedRealtimeNanos(), elapsed = (nowNs - startNs) / 1000000;
            List<String> processes = new ArrayList<>();
            processSamples.drainTo(processes);
            processes.addAll(diagnostics.takeProcesses());
            Map<String, String> sources = diagnostics.sensorChanges();
            long missed = missedProcesses.getAndSet(0);
            worker.execute(() -> {
                if (!storePresent()) return;
                try {
                    store.beginBatch();
                    try {
                        store.presents(backend, startNs, nowNs, batch, values);
                        for (String line : processes) store.event(Source.PROCESSES, elapsed, line);
                        if (missed > 0) store.event(Source.CAPTURE, elapsed, "Windows process entries lost=" + missed);
                        if (!sources.isEmpty()) {
                            store.describe(Source.DEVICE, Collections.singletonMap("sensor.elapsedMs", String.valueOf(elapsed)));
                            store.describe(Source.DEVICE, sources);
                        }
                        if (!values.isEmpty()) store.sample(elapsed, values);
                    } finally { store.endBatch(); }
                } catch (IOException e) { store.writeFailed(); Log.w(TAG, "Cannot save sample", e); }
            });
        }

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
                store.alignStart(startedAt);
                lastCheckpoint = SystemClock.elapsedRealtime();
                store.stage("launch_requested", 0, "");
                flushTask = worker.scheduleWithFixedDelay(this::drainSafely, 150, 150, TimeUnit.MILLISECONDS);
                captures = logReader.scheduleWithFixedDelay(() -> {
                    if (!closed.get()) captureAppLog();
                }, 1, 1, TimeUnit.SECONDS);
                sampler.execute(() -> {
                    try {
                        fields.putAll(diagnostics.device());
                        describe(Source.DEVICE, fields);
                        update(Collections.singletonMap("device.soc", fields.get("device.soc")));
                        if (closed.get()) return;
                        Map<String, String> gpu = diagnostics.graphics();
                        describe(Source.GRAPHICS, gpu);
                        update(Collections.singletonMap("host.gpu", gpu.get("host.gpu")));
                    } catch (RuntimeException | LinkageError e) { event("device probe unavailable: " + e.getClass().getSimpleName()); }
                });
                samples = sampler.scheduleAtFixedRate(this::measure, 0, 1, TimeUnit.SECONDS);
            } catch (Exception e) { Log.w(TAG, "Launch report is unavailable", e); }
        }

        @Override public void call(String line) { onOutput(0, line); }

        @Override public void onOutput(long streamId, String line) {
            if (line == null) return;
            // No disk operations, redaction, waiting or unbounded allocation under ProcessHelper's callback lock.
            String text = line.length() > LaunchReportStore.MAX_LINE_CHARS ? "[oversized process line omitted]" : line;
            if (pending.offer(streamId, SystemClock.elapsedRealtime() - start, text)) requestDrain();
        }

        private void requestDrain() {
            if (draining.compareAndSet(false, true)) worker.execute(() -> {
                try { drainSafely(); } finally {
                    draining.set(false);
                    if (pending.size() >= 128) requestDrain();
                }
            });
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
            describe(Source.CONFIGURATION, fields);
            Map<String, String> graphics = new LinkedHashMap<>();
            fields.forEach((key, value) -> {
                if (key.startsWith("graphics.") || key.startsWith("display.") || key.startsWith("requested.")) graphics.put(key, value);
            });
            describe(Source.GRAPHICS, graphics);
            update(fields);
        }

        private void update(Map<String, String> fields) {
            worker.execute(() -> {
                try {
                    if (storePresent()) {
                        store.update(fields);
                        if (fields.containsKey("game.key")) store.pruneHistory(root(app));
                    }
                }
                catch (Exception e) { Log.w(TAG, "Cannot record launch configuration", e); }
            });
        }

        private void drainSafely() {
            try {
                drainBatch(1024);
            }
            catch (Exception e) { if (store != null) store.writeFailed(); Log.w(TAG, "Cannot append process output", e); }
        }

        private void drain() throws IOException {
            drainBatch(pending.size());
        }

        private void drainBatch(int limit) throws IOException {
            List<LaunchOutputQueue.Line> lines = pending.take(limit);
            if (!storePresent()) return;
            store.beginBatch();
            try {
                for (LaunchOutputQueue.Line line : lines) store.log(line.streamId, line.elapsedMs, line.text);
            } finally { store.endBatch(); }
            pending.stats(store);
            long now = SystemClock.elapsedRealtime();
            if (store != null && now - lastCheckpoint >= 1000) { store.checkpoint(); lastCheckpoint = now; }
        }

        private void captureAppLog() {
            long until = Math.min(endedAt, System.currentTimeMillis() - 1);
            for (int attempt = 0; attempt < 4 && appLogSince <= until; attempt++) {
                long since = appLogSince;
                LaunchReportLogcat.Result result = LaunchReportLogcat.capture(Process.myPid(), since, until);
                boolean retry = attempt > 0;
                // The reader owns the cursor. Advance only after the worker commits complete lines.
                boolean saved = CompletableFuture.supplyAsync(() -> {
                    if (!storePresent()) return false;
                    try {
                        store.commitLogcat(result, until, retry);
                        return true;
                    } catch (IOException e) { store.writeFailed(); return false; }
                }, worker).join();
                if (!saved) return;
                appLogSince = result.through + 1;
                if (appLogSince == since && retry) return;
            }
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
            onProcessExited(processId, exitCode, outputDrained, 0);
        }

        @Override public void onProcessExited(long processId, int exitCode, boolean outputDrained, long drainMs) {
            long elapsed = Math.max(0, SystemClock.elapsedRealtime() - start - drainMs);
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
            CompletableFuture<Void> ready = new CompletableFuture<>();
            finalizing.put(id, ready);
            endedAt = System.currentTimeMillis();
            ProcessHelper.removeDebugCallback(this);
            if (winHandler != null) winHandler.setReportObserver(null);
            winHandler = null;
            if (active == this) active = null;
            worker.execute(() -> {
                if (flushTask != null) flushTask.cancel(false);
                if (samples != null) samples.cancel(false);
                if (captures != null) captures.cancel(false);
                CompletableFuture<Void> measured = CompletableFuture.runAsync(() -> {
                    try { saveSample(new LinkedHashMap<>(), true); }
                    finally { diagnostics.close(); }
                }, sampler);
                drainSafely();
                // Persist the lifecycle outcome even if Android kills us during the drain grace period.
                try { if (storePresent()) store.finish(outcome, endedAt); }
                catch (IOException e) { store.writeFailed(); }
                CompletableFuture<Void> captured = new CompletableFuture<>();
                logReader.schedule(() -> {
                    try { captureAppLog(); captured.complete(null); }
                    catch (RuntimeException e) { captured.completeExceptionally(e); }
                }, 100, TimeUnit.MILLISECONDS);
                CompletableFuture<Void> pipes = new CompletableFuture<>();
                worker.schedule(() -> {
                    pending.seal();
                    pipes.complete(null);
                }, 4500, TimeUnit.MILLISECONDS);
                CompletableFuture.allOf(measured, captured, pipes).whenCompleteAsync((unused, failure) -> {
                    try {
                        if (failure != null && storePresent()) store.writeFailed();
                        drain();
                        if (storePresent()) store.checkpoint();
                        ready.complete(null);
                    } catch (Exception e) { ready.completeExceptionally(e); }
                    finally { finalizing.remove(id); }
                }, worker);
            });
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
        session.describe(Source.CONFIGURATION, fields);
        session.update(fields);
        session.stage("guest_execution_requested", runtime);
    }

    public static void guestPid(Container container, int pid) {
        BenchmarkSensors.noteLauncher(pid);
        Session session = active;
        if (session != null && !session.closed.get() && (container == null || session.containerId == container.id)) {
            session.stage(pid > 0 ? "guest_pid_observed" : "guest_pid_unavailable", String.valueOf(pid));
            worker.execute(() -> {
                String ticks = pid > 0 ? processStartTicks(String.valueOf(pid)) : "";
                sampler.execute(() -> session.diagnostics.guest(pid, ticks));
                try { if (pid > 0 && session.storePresent()) session.store.guestPid(pid); }
                catch (Exception e) { Log.w(TAG, "Cannot identify guest launcher", e); }
            });
        }
    }

    public static final class Summary {
        public final String id, title, status, lastStage, gameKey, androidReason, observed;
        public final List<String> files;
        public final Integer launcherExitCode, androidStatus;
        public final long startedAt, droppedLines, durationMs;
        public final boolean windowObserved;
        public final String brief, lastError;
        public final long errors, warnings;
        public final Map<String, String> comparison = new java.util.TreeMap<>();
        public final List<Long> errorTimes = new ArrayList<>();
        public final long noise, groups;

        private Summary(JsonObject data) {
            brief = LaunchReportStore.brief(data);
            lastError = data.has("lastError") ? data.get("lastError").getAsString() : "";
            errors = data.has("errorCount") ? data.get("errorCount").getAsLong() : 0;
            warnings = data.has("warningCount") ? data.get("warningCount").getAsLong() : 0;
            id = data.get("id").getAsString();
            JsonObject fields = data.getAsJsonObject("fields");
            noise = data.has("noiseCount") ? data.get("noiseCount").getAsLong() : 0;
            groups = data.has("findings") ? data.getAsJsonArray("findings").size() : 0;
            if (data.has("findings")) data.getAsJsonArray("findings").forEach(item -> {
                JsonObject group = item.getAsJsonObject();
                String level = group.get("level").getAsString();
                if (level.equals("ERROR") || level.equals("CRITICAL")) errorTimes.add(group.get("firstMs").getAsLong());
            });
            fields.entrySet().forEach(e -> {
                if (!e.getKey().startsWith("app.process") && !e.getKey().equals("app.pid") && !e.getKey().equals("game.key"))
                    comparison.put(e.getKey(), e.getValue().getAsString());
            });
            if (data.has("metrics")) data.getAsJsonObject("metrics").entrySet().forEach(e -> {
                double avg = e.getValue().getAsJsonObject().get("avg").getAsDouble();
                comparison.put("avg." + e.getKey(), String.format(java.util.Locale.ROOT, "%.2f", avg));
            });
            for (String key : new String[]{"status", "firstGameWindowMs", "errorCount", "warningCount", "droppedLines", "presentSource", "lastSignal"})
                if (data.has(key)) comparison.put(key, data.get(key).getAsString());
            title = fields.has("game.title") ? fields.get("game.title").getAsString() : "";
            status = data.get("status").getAsString();
            lastStage = data.get("lastStage").getAsString();
            startedAt = data.get("startedAt").getAsLong();
            durationMs = data.has("endedAt") ? Math.max(0, data.get("endedAt").getAsLong() - startedAt) : -1;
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
            files = Collections.unmodifiableList(LaunchReportStore.files(data));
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
        CompletableFuture<Void> closing = finalizing.get(id);
        if (closing != null) return closing.thenCompose(unused -> exportReady(app, id));
        return exportReady(app, id);
    }

    private static CompletableFuture<File> exportReady(Context app, String id) {
        CompletableFuture<File> result = new CompletableFuture<>();
        logReader.execute(() -> {
            Session session = active;
            try { if (session != null && session.id.equals(id)) session.captureAppLog(); }
            catch (RuntimeException e) { result.completeExceptionally(e); return; }
            worker.execute(() -> {
                try { result.complete(storeFor(app, id).export(new File(app.getCacheDir(), "launch-report-exports"))); }
                catch (Exception e) { result.completeExceptionally(e); }
            });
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
        Context app = context.getApplicationContext();
        return finalizing.getOrDefault(id, CompletableFuture.completedFuture(null)).thenApplyAsync(unused -> {
            try { return storeFor(app, id).exportFile(new File(app.getCacheDir(), "launch-report-files"), file); }
            catch (IOException e) { throw new java.util.concurrent.CompletionException(e); }
        }, worker);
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

    static String processStartTicks(String pid) {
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
