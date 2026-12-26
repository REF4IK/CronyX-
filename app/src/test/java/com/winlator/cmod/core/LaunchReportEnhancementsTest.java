package com.winlator.cmod.core;

import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;
import static org.junit.Assert.*;

public class LaunchReportEnhancementsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void metricsSkipMissingValuesAndSurviveInterruption() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, "game", new LaunchReportStore.Redactor());
        store.sample(0, Collections.singletonMap("gpuPct", 42));
        store.sample(3000, Collections.singletonMap("gpuPct", null));
        store.sample(6000, Collections.singletonMap("gpuPct", Double.NaN));
        store.sample(9000, Collections.singletonMap("gpuPct", 86));
        store.checkpoint();
        LaunchReportStore reopened = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        reopened.recover();
        assertTrue(reopened.fragment("report.txt", true).text.contains("42 / 64.0 / 86"));
        assertTrue(reopened.fragment("performance.log", false).text.contains("3000 ms  gpuPct=N/A"));
    }

    @Test public void errorsAndDetailsRemainFilteredInArchiveAndDoNotImplyCrash() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), "game", new LaunchReportStore.Redactor());
        store.beginBatch();
        store.describe(LaunchReportLogRouter.Source.CONFIGURATION, Collections.singletonMap("graphics.configuration", "x".repeat(600) + ";version=123;token=private123"));
        store.log(1, 100, "err:   VK_ERROR_DEVICE_LOST password=private123");
        store.log(1, 200, "[Cross86] init");
        store.endBatch();
        store.appLog("1760000000.100 71 72 W GameRumble: token=private123\n");
        assertEquals("recording", store.snapshot().get("status").getAsString());
        assertEquals(1, store.snapshot().get("warningCount").getAsInt());
        assertEquals(1, store.snapshot().get("errorCount").getAsInt());
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            assertTrue(text(zip, "configuration.txt").contains("version=123"));
            assertTrue(text(zip, "errors.log").contains("dxvk.log  100 ms"));
            assertTrue(text(zip, "input.log").contains("GameRumble"));
            assertTrue(text(zip, "cross86.log").contains("init"));
            for (String name : new String[]{"configuration.txt", "errors.log", "report.txt", "report.json", "input.log"})
                assertFalse(text(zip, name).contains("private123"));
        }
    }

    private LaunchReportStore create(File root, String game, LaunchReportStore.Redactor redactor) throws Exception {
        return LaunchReportStore.create(root, UUID.randomUUID().toString(), Collections.singletonMap("game.key", game), redactor);
    }

    private String text(ZipFile zip, String file) throws Exception {
        try (java.io.InputStream input = zip.getInputStream(zip.getEntry(LaunchReportLogRouter.Folder.archivePath(file)))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void startupSurvivesRepeatedRotationsAndMissingMiddleIsCounted() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, "game", new LaunchReportStore.Redactor());
        store.log("[BOX64] FIRST STARTUP SENTINEL");
        String filler = "x".repeat(8000);
        for (int i = 0; i < 600; i++) store.log("[BOX64] " + i + " " + filler);
        store.log("[BOX64] LAST FAILURE SENTINEL");
        store.finish("closed");
        LaunchReportStore reopened = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        try (ZipFile zip = new ZipFile(reopened.export(temp.newFolder()))) {
            assertTrue(text(zip, "box64-start.log").contains("FIRST STARTUP SENTINEL"));
            assertTrue(text(zip, "box64.log").contains("LAST FAILURE SENTINEL"));
            assertFalse(text(zip, "box64.log").contains("FIRST STARTUP SENTINEL"));
            long total = zip.getEntry("Runtime/box64-start.log").getSize() + zip.getEntry("Runtime/box64-previous.log").getSize() + zip.getEntry("Runtime/box64.log").getSize();
            assertTrue(total <= 2L * LaunchReportStore.LOG_BYTES);
            assertTrue(reopened.snapshot().getAsJsonObject("logStats").getAsJsonObject("box64.log").get("omittedBytes").getAsLong() > 0);
        }
    }

    @Test public void historyKeepsThreePerGameWithTwelveOverall() throws Exception {
        File root = temp.newFolder();
        for (int game = 0; game < 5; game++) for (int run = 0; run < 4; run++) {
            LaunchReportStore store = create(root, "container:1:game" + game, new LaunchReportStore.Redactor());
            store.finish("closed");
        }
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (LaunchReportStore store : LaunchReportStore.history(root, new LaunchReportStore.Redactor()))
            counts.merge(store.gameKey(), 1, Integer::sum);
        assertEquals(12, counts.values().stream().mapToInt(Integer::intValue).sum());
        assertTrue(counts.values().stream().allMatch(value -> value <= 3));
        assertEquals(Integer.valueOf(3), counts.get("container:1:game4"));
    }

    @Test public void viewerBoundsLinesReadsBothEndsAndOnlyExportsOwnedFiles() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        LaunchReportStore store = create(root, "game", redactor);
        for (int i = 0; i < 8000; i++) store.log("row-" + i + " email=user@example.com");
        LaunchReportStore.Fragment start = store.fragment("process.log", true), end = store.fragment("process.log", false);
        assertTrue(start.clipped); assertTrue(end.clipped);
        assertTrue(start.text.startsWith("row-0"));
        assertFalse(start.text.contains("row-7999"));
        assertTrue(end.text.contains("row-7999"));
        assertFalse(end.text.contains("user@example.com"));
        assertTrue(end.text.lines().count() <= 4000);
        String copy = new String(Files.readAllBytes(store.exportFile(temp.newFolder(), "process.log").toPath()), StandardCharsets.UTF_8);
        assertTrue(copy.contains("row-0")); assertTrue(copy.contains("row-7999"));
        assertFalse(copy.contains("user@example.com"));
        try { store.fragment("../latest", false); fail("Traversal accepted"); }
        catch (java.io.IOException expected) { }
        try { store.exportFile(temp.newFolder(), "user-notes.txt"); fail("Unowned file accepted"); }
        catch (java.io.IOException expected) { }
    }

    @Test public void observedVersionsAreSeparateFromRequestedAndQuoteEvidence() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), "game", new LaunchReportStore.Redactor());
        store.update(Collections.singletonMap("graphics.dxvkVersion", "requested-2.4.1"));
        store.log(1, 10, "info:  DXVK: v3.2");
        store.log(1, 11, "info:    Device : Adreno (TM) 750");
        store.log(1, 12, "info:    Driver : Turnip Mesa 26.3");
        store.log(1, 13, "info:  DXVK: v3.2");
        store.log(2, 14, "wine: loaded dxvk-9.9.dll");
        store.log(3, 15, "0144:info:vkd3d_get_vk_version: vkd3d-proton - applicationVersion: 3.0.1.");
        JsonObject snapshot = store.snapshot();
        assertEquals("requested-2.4.1", snapshot.getAsJsonObject("fields").get("graphics.dxvkVersion").getAsString());
        assertEquals(4, snapshot.getAsJsonArray("observed").size());
        assertEquals("3.0.1", snapshot.getAsJsonArray("observed").get(3).getAsJsonObject().get("value").getAsString());
        assertEquals("v3.2", snapshot.getAsJsonArray("observed").get(0).getAsJsonObject().get("value").getAsString());
        assertTrue(snapshot.getAsJsonArray("observed").get(0).getAsJsonObject().get("evidence").getAsString().contains("DXVK: v3.2"));
    }

    @Test(timeout = 5000) public void redactorCoversUnlabelledJwtEmailAndSteamSecretsWithoutErasingBuildIds() {
        LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.c2lnbmF0dXJl";
        String cleaned = redactor.clean("email=user@example.com " + jwt + " sessionid=private-session steam_guard=AB123 username=account-user 76561198012345678 [U:1:123456] STEAM_0:1:123456");
        for (String secret : new String[]{jwt, "user@example.com", "private-session", "AB123", "account-user", "76561198012345678", "[U:1:123456]", "STEAM_0:1:123456"}) assertFalse(secret, cleaned.contains(secret));
        String build = "build=0123456789abcdef0123456789abcdef device=12345678-1234-1234-1234-123456789abc";
        assertEquals(build, redactor.clean(build));
        assertEquals(cleaned, redactor.clean(cleaned));
        assertEquals("[oversized diagnostic line omitted]", redactor.clean("x".repeat(20000) + jwt));
    }

    @Test public void appLogAndTraceUseTheSameRedactionAtWriteAndExport() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        LaunchReportStore store = create(root, "game", redactor);
        store.appLog("app email=user@example.com\nAuthorization: Bearer private-value\nlate-secret");
        JsonObject exit = new JsonObject(); exit.addProperty("reason", "NATIVE_CRASH");
        store.systemExit(exit, "#0 libtest.so token=secret\nlate-secret");
        redactor.register("ACCESS_TOKEN", "late-secret");
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            for (String name : new String[]{"app.log", "exit-trace.txt"}) {
                String text = text(zip, name);
                assertFalse(text.contains("user@example.com")); assertFalse(text.contains("private-value")); assertFalse(text.contains("late-secret"));
            }
        }
        assertEquals("crashed", store.snapshot().get("status").getAsString());
    }

    @Test public void processExitBelongsToChildAndDoesNotFinishTheGameReport() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), "game", new LaunchReportStore.Redactor());
        store.processStarted(71, 1234, 20);
        store.guestPid(1234);
        store.processExited(71, 23, 500, true);
        JsonObject snapshot = store.snapshot();
        assertEquals("recording", snapshot.get("status").getAsString());
        JsonObject process = snapshot.getAsJsonArray("processes").get(0).getAsJsonObject();
        assertEquals("guest_launcher", process.get("role").getAsString());
        assertEquals(23, process.get("exitCode").getAsInt());
        assertTrue(process.get("outputDrained").getAsBoolean());
    }

    @Test(timeout = 10000) public void actualExecReportsExitWithoutCallingActivityTerminationCallback() throws Exception {
        CountDownLatch exited = new CountDownLatch(1);
        AtomicInteger status = new AtomicInteger(-999), legacy = new AtomicInteger();
        ProcessHelper.DebugProcessCallback observer = new ProcessHelper.DebugProcessCallback() {
            @Override public void call(String line) { }
            @Override public void onOutput(long stream, String line) { }
            @Override public void onProcessStarted(long process, int pid) { assertTrue(pid > 0); }
            @Override public void onProcessExited(long process, int code, boolean drained) { status.set(code); exited.countDown(); }
        };
        ProcessHelper.addDebugCallback(observer);
        try {
            String command = System.getProperty("os.name").startsWith("Windows") ? "cmd.exe /c exit 23" : "/bin/sh -c exit\\ 23";
            assertTrue(ProcessHelper.exec(command, null, null, code -> legacy.incrementAndGet()) > 0);
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertEquals(23, status.get()); assertEquals(0, legacy.get());
        } finally { ProcessHelper.removeDebugCallback(observer); }
    }

    @Test public void androidExitMatchingRejectsStaleOtherProcessAndFutureRecords() {
        assertTrue(LaunchReportExitReasons.matches(42, "app:vr", 100, 200, 42, "app:vr", 150));
        assertFalse(LaunchReportExitReasons.matches(42, "app:vr", 100, 200, 41, "app:vr", 150));
        assertFalse(LaunchReportExitReasons.matches(42, "app:vr", 100, 200, 42, "app", 150));
        assertFalse(LaunchReportExitReasons.matches(42, "app:vr", 100, 200, 42, "app:vr", 99));
        assertFalse(LaunchReportExitReasons.matches(42, "app:vr", 100, 200, 42, "app:vr", 201));
        assertEquals("LOW_MEMORY", LaunchReportExitReasons.reason(3));
        assertEquals("NATIVE_CRASH", LaunchReportExitReasons.reason(5));
    }

    private byte[] field(int number, String text) throws Exception { return field(number, text.getBytes(StandardCharsets.UTF_8)); }
    private byte[] field(int number, byte[] message) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        varint(out, (number << 3) | 2); varint(out, message.length); out.write(message); return out.toByteArray();
    }
    private void varint(ByteArrayOutputStream out, long value) {
        do { int bits = (int) (value & 127); value >>>= 7; out.write(bits | (value == 0 ? 0 : 128)); } while (value != 0);
    }
    private byte[] join(byte[]... messages) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); for (byte[] message : messages) out.write(message); return out.toByteArray();
    }

    @Test public void tombstoneDecodesOnlyCrashingThreadAndSkipsPrivateMemory() throws Exception {
        byte[] frame = join(new byte[]{8, 35}, field(4, "crash_fn"), field(6, "libtest.so"));
        byte[] thread = join(new byte[]{8, 42}, field(2, "render"), field(4, frame), field(5, "private raw memory must not be copied"));
        byte[] entry = join(new byte[]{8, 42}, field(2, thread));
        byte[] tombstone = join(new byte[]{48, 42}, field(9, "private command"), field(10, field(2, "SIGSEGV")), field(16, entry));
        String trace = LaunchReportTombstone.decode(tombstone);
        assertTrue(trace.contains("SIGSEGV")); assertTrue(trace.contains("crash_fn")); assertTrue(trace.contains("libtest.so"));
        assertTrue(trace.contains("pc 0x23")); assertFalse(trace.contains("private"));
        String oversized = LaunchReportTombstone.decode(join(tombstone, field(14, "secret-prefix-" + "x".repeat(3000))));
        assertFalse(oversized.contains("secret-prefix"));
        assertTrue(oversized.contains("oversized trace field omitted"));
    }

    @Test public void corruptTombstoneLengthsAndVarintsFailClosed() throws Exception {
        for (byte[] invalid : new byte[][]{{(byte) 0x80}, {0x72, 0x7f, 0x01}, {0}, {(byte) 0xff, (byte) 0xff, (byte) 0xff}}) {
            try { LaunchReportTombstone.decode(invalid); fail("Corrupt protobuf accepted"); }
            catch (java.io.IOException expected) { }
        }
    }

    @Test public void schemaTwoKeepsItsExistingRotationAndCanBeViewed() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, "game", new LaunchReportStore.Redactor());
        store.log("wine: legacy-start"); store.finish("closed");
        JsonObject snapshot = store.snapshot(); snapshot.addProperty("schemaVersion", 2);
        snapshot.remove("logStats"); snapshot.remove("observed"); snapshot.remove("processes");
        File directory = new File(root, snapshot.get("id").getAsString());
        Files.write(new File(directory, "report.json").toPath(), snapshot.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(new File(directory, "wine-previous.log").toPath(), "legacy-previous\n".getBytes(StandardCharsets.UTF_8));
        LaunchReportStore reopened = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        assertTrue(reopened.fragment("wine-previous.log", false).text.contains("legacy-previous"));
        assertEquals(2, reopened.snapshot().get("schemaVersion").getAsInt());
    }

    @Test(timeout = 5000) public void pipeReaderOmitsAnOversizedSecretLineAndContinuesAfterIt() throws Exception {
        java.lang.reflect.Method reader = ProcessHelper.class.getDeclaredMethod("createDebugThread", java.io.InputStream.class);
        reader.setAccessible(true);
        java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        Callback<String> callback = lines::add;
        ProcessHelper.addDebugCallback(callback);
        try {
            String input = "secret-prefix-" + "x".repeat(100000) + "secret-suffix\nwine: next safe line\n";
            Thread thread = (Thread) reader.invoke(null, new java.io.ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            thread.join(2000);
            assertFalse(thread.isAlive());
            assertEquals(2, lines.size());
            assertEquals("[oversized process line omitted]", lines.get(0));
            assertEquals("wine: next safe line", lines.get(1));
        } finally { ProcessHelper.removeDebugCallback(callback); }
    }

    @Test public void appLogAcceptsPaddedEpochHeadersAndRejectsOtherPidsTimesAndPartialLines() {
        String raw = "--------- beginning of main\n"
                + "  1760000000.100000   71    72 D Renderer: accepted padded header\n"
                + "1760000000.110000 99 72 E Other: different PID\n"
                + "1760000000.090000 71 72 I App: older session\n"
                + "1760000000.160000 71 72 I App: future interval\n"
                + "1760000000.120000 71 72 I App: partial-secret";
        LaunchReportLogcat.Result page = LaunchReportLogcat.parse(raw, 71, 1760000000100L, 1760000000150L, true);
        String text = page.text;
        assertTrue(text.contains("accepted padded header"));
        for (String excluded : new String[]{"different PID", "older session", "future interval", "partial-secret"}) assertFalse(text.contains(excluded));
        assertNull(page.failure); // We passed the requested interval before the output cap.
        assertEquals(1760000000150L, page.through);
        assertEquals(1760000000100L, LaunchReportLogcat.epochMillis("1760000000.100999999"));
    }

    @Test public void vivoAllocatorAndOptionalImportsDoNotMaskRealFailures() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), "desktop", new LaunchReportStore.Redactor());
        store.alignStart(1798279041000L);
        String allocator = " 1798279041.281 7276 7519 E qdgralloc: BufferManager::ReleaseBuffer ref_count = 1\n";
        store.appLog(allocator.repeat(1955) + "1798279042.000 7276 7519 E x11rust : x11 error op=53 data=4 code=8\n".repeat(6)
                + "1798279042.300 7276 7519 E x11rust : x11 error op=53 data=8 code=8\n".repeat(6));
        store.log(1, 7828, "40800.968:00bc:00c0:warn:module:import_dll Skipping unused import ucrtbase.dll");
        store.log(1, 14019, "info:  Game: Graphics-Test-64bit.exe");
        JsonObject data = store.snapshot();
        assertFalse(data.has("lastSignal"));
        assertFalse(data.has("errorCount"));
        assertEquals(1955, data.get("noiseCount").getAsInt());
        assertEquals(12, data.get("warningCount").getAsInt());
        assertTrue(LaunchDiagnosis.describe(data).contains("1000–1300 ms ×12"));
        assertTrue(LaunchDiagnosis.describe(data).contains("BadMatch"));
        assertEquals("Graphics-Test-64bit.exe", data.getAsJsonArray("observed").get(0).getAsJsonObject().get("value").getAsString());
        store.log(1, 15000, "0044:err:module:import_dll Library example.dll not found password=private123");
        assertEquals("missing DLL", store.snapshot().get("lastSignal").getAsString());
        assertFalse(store.fragment("DIAGNOSIS.txt", true).text.contains("private123"));
    }

    @Test public void logcatRetriesWholeBoundaryMillisecond() {
        String raw = "1760000000.100 71 72 W App: first\n1760000000.102 71 72 I App: second\n1760000000.102 71 72 E App: partial";
        LaunchReportLogcat.Result page = LaunchReportLogcat.parse(raw, 71, 1760000000100L, 1760000000200L, true);
        assertEquals(1760000000101L, page.through);
        assertTrue(page.text.contains("first"));
        assertFalse(page.text.contains("second"));
        LaunchReportLogcat.Result rest = LaunchReportLogcat.parse(raw + " completed\n", 71, page.through + 1, 1760000000200L, false);
        assertFalse(rest.text.contains("first"));
        assertTrue(rest.text.contains("second"));
        assertTrue(rest.text.contains("completed"));
        assertNull(rest.failure);
    }

    @Test public void recoveryResumesAfterLastCompleteMillisecondAndExtendsExistingGroup() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, "desktop", new LaunchReportStore.Redactor());
        long start = 1760000000000L;
        store.alignStart(start);
        String raw = "1760000000.100 71 72 E x11rust : x11 error op=53 data=4 code=8\n"
                + "1760000000.102 71 72 E x11rust : x11 error op=53 data=8 code=8\n";
        store.commitLogcat(LaunchReportLogcat.parse(raw, 71, start, start + 110, true), start + 110, false);
        store.checkpoint();
        LaunchReportStore recovered = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        long since = recovered.snapshot().get("logcatThrough").getAsLong() + 1;
        assertEquals(start + 102, since);
        recovered.commitLogcat(new LaunchReportLogcat.Result("", since - 1, "timeout"), start + 110, true);
        assertEquals(since, recovered.snapshot().get("logcatPendingFrom").getAsLong());
        recovered.commitLogcat(LaunchReportLogcat.parse(raw, 71, since, start + 110, false), start + 110, true);
        recovered.recover();
        JsonObject report = LaunchReportStore.latest(root, new LaunchReportStore.Redactor()).snapshot();
        assertEquals(1, report.getAsJsonArray("findings").size());
        assertEquals(2, report.getAsJsonArray("findings").get(0).getAsJsonObject().get("count").getAsInt());
        assertFalse(report.has("logcatPendingFrom"));
        assertEquals(2, recovered.fragment("app.log", true).text.lines().count());
    }

    @Test public void burstPreservesOrderAndCountsLossBySource() throws Exception {
        LaunchOutputQueue queue = new LaunchOutputQueue();
        LaunchReportStore store = create(temp.newFolder(), "game", new LaunchReportStore.Redactor());
        for (int i = 0; i < 32768; i++) queue.offer(1, i, "wine: normal");
        queue.offer(1, 32768, "wine: skipped");
        queue.offer(2, 32769, "err:   VK_ERROR_DEVICE_LOST");
        queue.seal(); queue.stats(store);
        assertEquals(1, store.snapshot().getAsJsonObject("logStats").getAsJsonObject("wine.log").get("droppedLines").getAsInt());
        assertEquals(32769, queue.size());
        assertEquals(32769, queue.take(queue.size()).get(32768).elapsedMs);
    }

    @Test public void desktopShellDoesNotClaimGameWindow() {
        for (String name : new String[]{"explorer.exe", "WFM.exe", "steamwebhelper.exe", "winhandler.exe", "", "Progman"})
            assertFalse(name, LaunchReportManager.isGameClass(name));
        assertTrue(LaunchReportManager.isGameClass("Graphics-Test-64bit.exe"));
    }

    @Test public void shutdownRecordsRequestBeforeSignalsAndIncompletePipeSeparately() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), "game", new LaunchReportStore.Redactor());
        store.processStarted(1, 7592, 458); store.processStarted(2, 7628, 1158);
        store.stage("exit_requested", 22540, "");
        store.processExited(1, 137, 22726, true); store.processExited(2, 143, 24073, false);
        store.finish("closed");
        String text = store.fragment("shutdown.log", true).text;
        assertTrue(text.contains("possible SIGTERM after exit request"));
        assertTrue(text.contains("possible SIGKILL after exit request"));
        assertEquals(1, store.snapshot().get("incompleteDrains").getAsInt());
        assertEquals("closed", store.snapshot().get("status").getAsString());
    }

    @Test public void presentsHaveIndependentTimebaseAndCsvSurvivesReopen() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, "desktop", new LaunchReportStore.Redactor());
        java.util.Map<String, Number> values = new java.util.LinkedHashMap<>();
        values.put("windowUpdatesPerSec", 1245);
        store.presents("X11 Vulkan", 0, 1000000000L, new long[]{0}, values);
        store.presents("X11 Vulkan", 0, 2000000000L, new long[]{0, 1200000000L, 1216000000L, 1336000000L}, values);
        assertEquals(3, values.get("presentFps").intValue());
        assertEquals(120, values.get("p95FrameMs").intValue());
        assertEquals(1, values.get("framesOver100ms").intValue());
        store.sample(2000, values);
        store.presents("X11 Vulkan", 0, 6000000000L, new long[]{0}, values);
        store.checkpoint();
        LaunchReportStore reopened = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        assertEquals(1, reopened.snapshot().get("presentPauses").getAsInt());
        assertTrue(reopened.fragment("performance.csv", true).text.contains("2000,presentFps,3.0"));
        assertTrue(reopened.fragment("frametime.csv", true).text.contains("1216.0,16.0"));
    }
}
