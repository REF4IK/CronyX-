package com.winlator.cmod.core;

import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.UUID;
import java.util.zip.ZipFile;

import static com.winlator.cmod.core.LaunchReportLogRouter.Source.*;
import static org.junit.Assert.*;

public class LaunchReportLogsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private LaunchReportStore create(File root, LaunchReportStore.Redactor redactor) throws Exception {
        return LaunchReportStore.create(root, UUID.randomUUID().toString(), Collections.emptyMap(), redactor);
    }

    private String text(ZipFile zip, String name) throws Exception {
        name = LaunchReportLogRouter.Folder.archivePath(name);
        assertNotNull("Missing " + name, zip.getEntry(name));
        try (java.io.InputStream input = zip.getInputStream(zip.getEntry(name))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void componentLoggerFormatsSelectTheirOwnFiles() {
        LaunchReportLogRouter router = new LaunchReportLogRouter();
        Object[][] cases = {
                {WINE, "0123:trace:loaddll:build_module Loaded dxvk.dll"},
                {WINE, "123.456:0044:0088:warn:seh:dispatch_exception Exception"},
                {WINE, "0044:0088:err:module:import_dll Library fex.dll not found"},
                {WINE, "0088:trace:dxgi:CreateDXGIFactory Wine builtin"},
                {WINE, "wine: Unhandled page fault"},
                {WINE, "wineserver: using server-side synchronization"},
                {DXVK, "info:  DXVK: v2.4.1"},
                {DXVK, "info:    Device : Adreno (TM) 750"},
                {DXVK, "debug: Compiling shader"},
                {DXVK, "warn:  Failed to create pipeline"},
                {DXVK, "err:   Failed to create device"},
                {DXVK, "trace: dxvk logger output"},
                {DXVK, "info:  "},
                {BOX64, "[BOX64] Dynarec for ARM64"},
                {BOX64, "Box64 with Dynarec v0.4.5"},
                {BOX64, "WowBox64: loading module"},
                {BOX86, "[BOX86] Using native library"},
                {FEX, "FEXCore: starting translator"},
                {FEX, "[FEX] Using JIT"},
                {FEX, "D 1AC Unimplemented Function in: test"},
                {FEX, "E FF Access violation"},
                {FEX, "I 1234 Initializing"},
                {VKD3D, "123.456:0044:0088:info:vkd3d-proton:vkd3d_get_vk_version: v3"},
                {VKD3D, "0088:info:vkd3d_get_vk_version: applicationVersion: 3.0.1"},
                {VKD3D, "0088:err:d3d12_device_create: Failed"},
                {VKD3D, "vkd3d-proton: startup"},
                {MESA, "MESA: error: failed to create context"},
                {MESA, "Mesa-Vulkan: turnip init"},
                {MESA, "libGL error: failed to load driver"},
                {AUDIO, "ALSA lib pcm.c: unknown PCM"},
                {AUDIO, "PulseAudio: connection failed"},
                {GAME, "0088:warn:debugstr:OutputDebugStringA \"Game checkpoint\""},
                {BOX64, "0088:warn:debugstr:OutputDebugStringA \"[BOX64] Dynarec init\\n\""},
                {MESA, "\u001b[31mMESA: error: driver failed\u001b[0m"},
                {PROCESS, "The game uses DXVK and Box64 with FEX"},
                {PROCESS, "Game error: could not load wine.dll"},
                {PROCESS, "info: ordinary application stdout"},
                {PROCESS, "box64.dll was requested by the game"},
        };
        for (int i = 0; i < cases.length; i++)
            assertEquals((String) cases[i][1], cases[i][0], router.source(i, (String) cases[i][1]));
    }

    @Test public void multilineContinuationsStayWithTheirPipeAndUnknownOutputIsKept() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), new LaunchReportStore.Redactor());
        store.log(1, 10, "0044:trace:seh:dispatch_exception Wine header");
        store.log(2, 11, "info:  DXVK: v2.4.1");
        store.log(1, 12, "  Wine stack frame");
        store.log(2, 13, "  Vulkan capability");
        store.log(2, 13, "");
        store.log(3, 14, "  an unrelated process has no source yet");
        store.log(2, 15, "Unknown game stdout\n  its continuation\nMESA: error: driver fault\n  driver detail");
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            String wine = text(zip, "wine.log"), dxvk = text(zip, "dxvk.log"), other = text(zip, "process.log");
            assertTrue(wine.contains("12 ms    Wine stack frame"));
            assertFalse(wine.contains("Vulkan capability"));
            assertTrue(dxvk.contains("13 ms    Vulkan capability"));
            assertTrue(dxvk.contains("13 ms  \n"));
            assertFalse(dxvk.contains("Wine stack frame"));
            assertFalse(dxvk.contains("Unknown game stdout"));
            assertTrue(other.contains("an unrelated process"));
            assertTrue(other.contains("Unknown game stdout"));
            assertTrue(other.contains("its continuation"));
            assertTrue(text(zip, "mesa.log").contains("driver detail"));
        }
    }

    @Test public void splitFilesSurviveReopenAndEveryFileIsRedacted() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        LaunchReportStore store = create(root, redactor);
        String[] prefixes = {"wine: ", "info:  ", "[BOX64] ", "[BOX86] ", "D 1AC ",
                "0088:info:vkd3d_init: ", "MESA: ", "ALSA lib ", "0088:warn:debugstr:OutputDebugStringA ", "unknown "};
        LaunchReportLogRouter.Source[] sources = {WINE, DXVK, BOX64, BOX86, FEX, VKD3D, MESA, AUDIO, GAME, PROCESS};
        for (int i = 0; i < prefixes.length; i++)
            store.log(i, 20 + i, prefixes[i] + "UNIQUE_" + i + " password=hidden-secret unlabelled-late-secret");
        // The value was unknown when captured. Export must scrub it again in ALL split files.
        redactor.register("STEAM_TOKEN", "unlabelled-late-secret");
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            assertEquals(3 + sources.length, zip.size());
            assertNotNull(zip.getEntry("DIAGNOSIS.txt"));
            for (int i = 0; i < sources.length; i++) {
                String log = text(zip, sources[i].fileName());
                assertTrue(log.contains("UNIQUE_" + i));
                for (int j = 0; j < sources.length; j++) if (j != i) assertFalse(log.contains("UNIQUE_" + j));
                assertFalse(log.contains("hidden-secret"));
                assertFalse(log.contains("unlabelled-late-secret"));
            }
        }
        store.finish("closed");
        LaunchReportStore reopened = LaunchReportStore.latest(root, redactor);
        assertEquals(3, reopened.snapshot().get("schemaVersion").getAsInt());
        assertEquals(sources.length, reopened.snapshot().getAsJsonArray("logFiles").size());
        try (ZipFile zip = new ZipFile(reopened.export(temp.newFolder()))) {
            assertTrue(text(zip, "report.txt").contains("Runtime/wine.log\nGraphics/dxvk.log\nRuntime/box64.log"));
            assertTrue(text(zip, "box64.log").contains("[REDACTED]"));
            assertFalse(text(zip, "box64.log").contains("hidden-secret"));
        }
    }

    @Test public void rotationIsIndependentAndKeepsTheOtherComponentsStartup() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), new LaunchReportStore.Redactor());
        store.log("info:  DXVK startup sentinel");
        String filler = "x".repeat(8100);
        for (int i = 0; i < 400; i++) store.log("0044:trace:seh:dispatch_exception " + i + filler);
        store.log("0044:err:seh:dispatch_exception LAST WINE FAILURE");
        for (int i = 0; i < 250; i++) store.log("[BOX64] " + i + filler);
        store.log("[BOX64] LAST BOX FAILURE");
        store.finish("closed");
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            assertTrue(text(zip, "dxvk.log").contains("DXVK startup sentinel"));
            assertNull(zip.getEntry("Graphics/dxvk-previous.log"));
            assertNull(zip.getEntry("Runtime/wine-previous.log"));
            assertTrue(zip.getEntry("Runtime/wine.log").getSize() > 3L * LaunchReportStore.LOG_BYTES);
            assertTrue(text(zip, "wine.log").contains("dispatch_exception 0x"));
            for (String name : new String[]{"Runtime/box64.log", "Runtime/box64-previous.log"}) {
                assertNotNull(zip.getEntry(name));
                assertTrue(name, zip.getEntry(name).getSize() <= LaunchReportStore.LOG_BYTES);
            }
            assertTrue(text(zip, "wine.log").contains("LAST WINE FAILURE"));
            assertTrue(text(zip, "box64.log").contains("LAST BOX FAILURE"));
            assertTrue(text(zip, "report.json").contains("\"logRotated\": true"));
            assertNull(zip.getEntry("Logs/process.log"));
        }
    }

    @Test public void retentionRemovesOwnedComponentFilesAndLeavesUnrelatedFilesAlone() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore old = create(root, new LaunchReportStore.Redactor());
        File directory = new File(root, old.snapshot().get("id").getAsString());
        for (LaunchReportLogRouter.Source source : LaunchReportLogRouter.Source.values()) {
            Files.write(new File(directory, source.fileName()).toPath(), "owned".getBytes(StandardCharsets.UTF_8));
            Files.write(new File(directory, source.previousFileName()).toPath(), "owned".getBytes(StandardCharsets.UTF_8));
        }
        File unrelated = new File(directory, "user-notes.txt");
        Files.write(unrelated.toPath(), "do not delete or export".getBytes(StandardCharsets.UTF_8));
        // Retention orders sessions by their start, not a late exit writer's filesystem mtime.
        JsonObject oldest = old.snapshot();
        oldest.addProperty("startedAt", 1);
        Files.write(new File(directory, "report.json").toPath(), oldest.toString().getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 3; i++) create(root, new LaunchReportStore.Redactor()).finish("closed");
        assertTrue(unrelated.isFile());
        assertArrayEquals(new String[]{"user-notes.txt"}, directory.list());
        try (ZipFile zip = new ZipFile(LaunchReportStore.latest(root, new LaunchReportStore.Redactor()).export(temp.newFolder()))) {
            assertNull(zip.getEntry("user-notes.txt"));
        }
    }

    @Test public void oldCombinedReportsRemainReadableWithoutInventedComponentFiles() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, new LaunchReportStore.Redactor());
        JsonObject data = store.snapshot();
        data.addProperty("schemaVersion", 1);
        data.remove("logLayout");
        File directory = new File(root, data.get("id").getAsString());
        Files.write(new File(directory, "report.json").toPath(), data.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(new File(directory, "process.log").toPath(), "info:  Legacy combined output\n".getBytes(StandardCharsets.UTF_8));
        LaunchReportStore legacy = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        legacy.recover();
        assertEquals("combined", legacy.snapshot().get("logLayout").getAsString());
        try (ZipFile zip = new ZipFile(legacy.export(temp.newFolder()))) {
            assertTrue(text(zip, "process.log").contains("Legacy combined output"));
            assertNull(zip.getEntry("Graphics/dxvk.log"));
            assertTrue(text(zip, "report.txt").contains("older report contains combined process output"));
        }
    }

    @Test public void flatSessionExportsIntoFoldersWithCompleteManifestAndNoDuplicateEntries() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, new LaunchReportStore.Redactor());
        File dir = new File(root, store.snapshot().get("id").getAsString());
        String[] expected = {"System/device.txt", "Runtime/wine.log", "Runtime/configuration.txt", "Runtime/fex.log",
                "Graphics/graphics.txt", "Graphics/dxvk.log", "Graphics/display.log", "Graphics/mesa-previous.log",
                "Performance/performance.log", "Performance/performance-start.csv", "Performance/frametime.csv",
                "Logs/process.log", "Logs/app.log", "Events/processes.log", "Events/windows.log", "Events/timeline.log",
                "Events/modules.log", "Events/shutdown.log", "Diagnostics/errors.log", "Diagnostics/capture.log",
                "Diagnostics/crash.txt", "Diagnostics/exit-trace.txt"};
        for (String path : expected) {
            String name = path.substring(path.indexOf('/') + 1);
            Files.writeString(new File(dir, name).toPath(), name + " token=hidden-value\n");
        }
        LaunchReportStore old = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        try (ZipFile zip = new ZipFile(old.export(temp.newFolder()))) {
            assertEquals(expected.length + 3, zip.size());
            JsonObject manifest = com.google.gson.JsonParser.parseString(text(zip, "report.json")).getAsJsonObject();
            java.util.Set<String> paths = new java.util.HashSet<>();
            for (String key : new String[]{"logFiles", "attachments"})
                manifest.getAsJsonArray(key).forEach(item -> assertTrue(paths.add(item.getAsString())));
            assertEquals(java.util.Set.of(expected), paths);
            for (String path : expected) {
                String name = path.substring(path.indexOf('/') + 1);
                assertNull(zip.getEntry(name));
                assertNotNull(path, zip.getEntry(path));
                assertTrue(old.files().contains(name));
                assertFalse(text(zip, name).contains("hidden-value"));
            }
            assertTrue(old.fragment("dxvk.log", true).text.contains("dxvk.log"));
            assertTrue(text(zip, "report.txt").contains("Diagnostics/exit-trace.txt"));
        }
    }
}
