package com.winlator.cmod.core;

import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipFile;

import static org.junit.Assert.*;

public class LaunchReportStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private LaunchReportStore create(File root, LaunchReportStore.Redactor redactor) throws IOException {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("game.title", "Test game");
        fields.put("wine.resolved", "proton-9.0-x86_64");
        return LaunchReportStore.create(root, UUID.randomUUID().toString(), fields, redactor);
    }

    private String zipText(ZipFile zip, String name) throws IOException {
        try (java.io.InputStream in = zip.getInputStream(zip.getEntry(LaunchReportLogRouter.Folder.archivePath(name)))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void reportSurvivesReopenAndExportsOneConsistentSnapshot() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, new LaunchReportStore.Redactor());
        store.stage("preparing_wine", 20, "");
        store.stage("game_window_observed", 110, "");
        store.log("a real process line");
        store.droppedLines(17);
        store.stage("activity_destroyed", 300, "");
        store.finish("closed");
        LaunchReportStore reopened = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        assertNotNull(reopened);
        assertEquals("closed", reopened.snapshot().get("status").getAsString());
        assertEquals("game_window_observed", reopened.snapshot().get("lastStage").getAsString());
        assertEquals(110, reopened.snapshot().get("firstWindowAfterMs").getAsLong());
        try (ZipFile zip = new ZipFile(reopened.export(temp.newFolder()))) {
            assertEquals(6, zip.size());
            assertTrue(zipText(zip, "DIAGNOSIS.txt").contains("droppedLines: 17"));
            assertTrue(zipText(zip, "shutdown.log").contains("activity_destroyed"));
            assertTrue(zipText(zip, "timeline.log").contains("110 ms  game_window_observed"));
            assertTrue(zipText(zip, "process.log").contains("a real process line"));
            assertTrue(zipText(zip, "report.txt").contains("droppedLines: 17"));
            assertTrue(zipText(zip, "report.json").contains("proton-9.0-x86_64"));
        }
    }

    @Test public void interruptedSessionHasNoInventedExitTimeOrCrashCause() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore initial = create(root, new LaunchReportStore.Redactor());
        initial.stage("first_frame_observed", 10, "Wayland compositor; no game surface yet");
        LaunchReportStore reopened = LaunchReportStore.latest(root, new LaunchReportStore.Redactor());
        reopened.recover();
        JsonObject data = reopened.snapshot();
        assertEquals("interrupted", data.get("status").getAsString());
        assertFalse(data.has("endedAt"));
        assertFalse(data.get("windowObserved").getAsBoolean());
        assertEquals(10, data.get("firstCompositorFrameMs").getAsLong());
        reopened.finish("closed");
        reopened.recover();
        assertEquals("closed", reopened.snapshot().get("status").getAsString());
    }

    @Test public void atomicCrashMarkerOverridesOtherStatus() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        LaunchReportStore store = create(root, redactor);
        String id = store.snapshot().get("id").getAsString();
        LaunchReportStore.crash(root, id, "IllegalStateException: reproduced", redactor);
        store.finish("closed");
        assertEquals("crashed", LaunchReportStore.latest(root, redactor).snapshot().get("status").getAsString());
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            assertTrue(zipText(zip, "crash.txt").contains("IllegalStateException"));
            assertTrue(zipText(zip, "report.json").contains("crashed"));
        }
        assertFalse(new File(new File(root, id), "crash.txt.tmp").exists());
    }

    @Test public void credentialsAreExcludedOrRedactedIncludingLateRegisteredValues() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        LaunchReportStore store = create(root, redactor);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("env.STEAM_LAUNCH_TOKEN", "hidden-field-value");
        fields.put("graphics.configuration", "password=quoted-password; quality=2");
        fields.put("a.reference", "late-sensitive-value");
        store.update(fields);
        store.log("token=\"quoted-token\" password='quoted-pass' api_key=api-value");
        store.log("Authorization: Bearer bearer-value");
        store.log("https://username:url-password@example.com/resource");
        store.log("unlabelled late-sensitive-value");
        redactor.register("STEAM_TOKEN", "late-sensitive-value");
        store.stage("guest_execution_requested", 10, "late-sensitive-value");
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            for (String name : new String[]{"report.json", "report.txt", "process.log"}) {
                String text = zipText(zip, name);
                for (String value : new String[]{"hidden-field-value", "quoted-password", "quoted-token", "quoted-pass",
                        "api-value", "bearer-value", "url-password", "late-sensitive-value"}) assertFalse(name + ": " + value, text.contains(value));
            }
        }
        String clean = redactor.clean("token=some-value password=other-value");
        assertEquals(clean, redactor.clean(clean));
    }

    @Test public void rotatedLogIsBoundedAndKeepsRecentFailure() throws Exception {
        LaunchReportStore store = create(temp.newFolder(), new LaunchReportStore.Redactor());
        String line = "x".repeat(8100);
        for (int i = 0; i < 400; i++) store.log(i + line);
        store.log("LAST ERROR: example failure");
        store.finish("closed");
        try (ZipFile zip = new ZipFile(store.export(temp.newFolder()))) {
            assertTrue(zip.getEntry("Logs/process.log").getSize() <= LaunchReportStore.LOG_BYTES);
            assertTrue(zip.getEntry("Logs/process-previous.log").getSize() <= LaunchReportStore.LOG_BYTES);
            assertTrue(zipText(zip, "process.log").contains("LAST ERROR: example failure"));
            assertTrue(zipText(zip, "report.json").contains("logRotated"));
        }
    }

    @Test public void metadataAndHistoryStayBounded() throws Exception {
        File root = temp.newFolder();
        LaunchReportStore store = create(root, new LaunchReportStore.Redactor());
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 0; i < 500; i++) fields.put("custom." + i, "界".repeat(10000));
        store.update(fields);
        for (int i = 0; i < 200; i++) store.stage("stage", i, "界".repeat(10000));
        JsonObject data = LaunchReportStore.latest(root, new LaunchReportStore.Redactor()).snapshot();
        assertEquals(256, data.getAsJsonObject("fields").size());
        assertEquals(246, data.get("omittedFields").getAsInt());
        assertEquals(128, data.getAsJsonArray("stages").size());
        for (int i = 0; i < 5; i++) create(root, new LaunchReportStore.Redactor()).finish("closed");
        assertEquals(3, root.listFiles(File::isDirectory).length);
        assertNotNull(LaunchReportStore.latest(root, new LaunchReportStore.Redactor()));
    }

    @Test public void invalidReportIdCannotAddressOtherFiles() throws Exception {
        File root = temp.newFolder();
        try {
            LaunchReportStore.open(root, "../outside", new LaunchReportStore.Redactor());
            fail("Invalid ID accepted");
        } catch (IOException expected) { assertEquals("Invalid report ID", expected.getMessage()); }
        assertEquals(0, root.list().length);
    }

    @Test(timeout = 5000) public void longWordsAndRepeatedCredentialNamesDoNotStallRedaction() {
        LaunchReportStore.Redactor redactor = new LaunchReportStore.Redactor();
        String word = "x".repeat(8192);
        String names = "token".repeat(1600);
        for (int i = 0; i < 100; i++) {
            assertEquals(word, redactor.clean(word));
            assertEquals(names, redactor.clean(names));
        }
    }
}
