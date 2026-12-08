package com.winlator.cmod.core;

import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class SaveFileTransactionTest {
    private File directory() throws IOException { return Files.createTempDirectory("save-transaction-").toFile().getCanonicalFile(); }
    private File write(File root, String name, String text) throws IOException {
        File file = new File(root, name);
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return file;
    }
    private String text(File file) throws IOException { return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8); }

    @Test public void replacesWholeSetAndKeepsUnrelatedFiles() throws Exception {
        File root = directory();
        File a = write(root, "save/a", "old-a"), b = write(root, "save/b", "old-b"), other = write(root, "save/other", "other");
        File sourceA = write(root, "sources/a", "new-a"), sourceB = write(root, "sources/b", "new-b");
        SaveFileTransaction.replaceAll(Arrays.asList(new SaveFileTransaction.Replacement(sourceA, a), new SaveFileTransaction.Replacement(sourceB, b)));
        assertEquals("new-a", text(a)); assertEquals("new-b", text(b)); assertEquals("other", text(other));
        assertEquals(3, a.getParentFile().listFiles().length);
    }

    @Test public void secondPublicationFailureRollsBackFirst() throws Exception {
        File root = directory();
        File a = write(root, "save/a", "old-a"), b = write(root, "save/b", "old-b");
        File sourceA = write(root, "sources/a", "new-a"), sourceB = write(root, "sources/b", "new-b");
        int[] calls = {0};
        try {
            SaveFileTransaction.replaceAll(Arrays.asList(new SaveFileTransaction.Replacement(sourceA, a), new SaveFileTransaction.Replacement(sourceB, b)), (stage, target) -> {
                if (++calls[0] == 2) throw new IOException("Injected full-disk/publish failure");
                SaveFileTransaction.publish(stage, target);
            });
            fail("Expected publication failure");
        } catch (IOException expected) { }
        assertEquals("old-a", text(a)); assertEquals("old-b", text(b));
        assertEquals(2, a.getParentFile().listFiles().length);
    }

    @Test public void rollbackRemovesOnlyNewFileCreatedByTransaction() throws Exception {
        File root = directory();
        File a = new File(root, "save/a"), b = write(root, "save/b", "old-b");
        File sourceA = write(root, "sources/a", "new-a"), sourceB = write(root, "sources/b", "new-b");
        int[] calls = {0};
        try {
            SaveFileTransaction.replaceAll(Arrays.asList(new SaveFileTransaction.Replacement(sourceA, a), new SaveFileTransaction.Replacement(sourceB, b)), (stage, target) -> {
                if (++calls[0] == 2) throw new IOException("Injected failure");
                SaveFileTransaction.publish(stage, target);
            });
            fail();
        } catch (IOException expected) { }
        assertFalse(a.exists()); assertEquals("old-b", text(b));
    }

    @Test public void sourceFailureBeforeCommitPreservesAllOriginals() throws Exception {
        File root = directory();
        File a = write(root, "save/a", "old-a"), b = write(root, "save/b", "old-b");
        File sourceA = write(root, "sources/a", "new-a");
        try {
            SaveFileTransaction.replaceAll(Arrays.asList(new SaveFileTransaction.Replacement(sourceA, a), new SaveFileTransaction.Replacement(new File(root, "missing"), b)));
            fail();
        } catch (IOException expected) { }
        assertEquals("old-a", text(a)); assertEquals("old-b", text(b));
    }

    @Test public void concurrentSaveChangeIsPreservedAndEarlierFileRolledBack() throws Exception {
        File root = directory();
        File a = write(root, "save/a", "old-a"), b = write(root, "save/b", "old-b");
        File sourceA = write(root, "sources/a", "new-a"), sourceB = write(root, "sources/b", "new-b");
        try {
            SaveFileTransaction.replaceAll(Arrays.asList(new SaveFileTransaction.Replacement(sourceA, a), new SaveFileTransaction.Replacement(sourceB, b)), (stage, target) -> {
                SaveFileTransaction.publish(stage, target);
                if (target.equals(a)) Files.write(b.toPath(), "concurrent-save".getBytes(StandardCharsets.UTF_8));
            });
            fail();
        } catch (IOException expected) { }
        assertEquals("old-a", text(a)); assertEquals("concurrent-save", text(b));
    }

    @Test public void invalidAndDuplicateTargetsPreserveOriginal() throws Exception {
        File root = directory();
        for (String path : Arrays.asList("../escape", "/absolute", "C:/absolute", "nested/../escape", "a//b", "./save")) {
            try { SaveFileTransaction.resolve(root, path); fail(path); } catch (IOException expected) { }
        }
        File target = write(root, "save/a", "old"), source = write(root, "source", "new");
        try {
            SaveFileTransaction.replaceAll(Arrays.asList(new SaveFileTransaction.Replacement(source, target), new SaveFileTransaction.Replacement(source, target)));
            fail();
        } catch (IOException expected) { }
        assertEquals("old", text(target));
    }

    @Test public void unsafeStageCannotTruncatePreviouslyPublishedBackup() throws Exception {
        File root = directory();
        File target = write(root, "auto-latest.zip", "previous-archive");
        try { SaveFileTransaction.publish(new File(root, "missing-stage"), target); fail(); } catch (IOException expected) { }
        assertEquals("previous-archive", text(target));
    }

    @Test public void sourceChecksumChangingBeforeStagingRejectsEntireSet() throws Exception {
        File root = directory();
        File target = write(root, "save/a", "current-save"), source = write(root, "source", "original-backup");
        String expected = SaveFileTransaction.sha256(source);
        write(root, "source", "changed-backup");
        try {
            SaveFileTransaction.replaceAll(Collections.singletonList(new SaveFileTransaction.Replacement(source, target, expected)));
            fail();
        } catch (IOException expectedFailure) { }
        assertEquals("current-save", text(target));
    }

    @Test public void containerLeaseCannotOverlapGameOrBackup() {
        int id = 180008;
        assertTrue(ContainerSessionGate.start(id));
        assertFalse(ContainerSessionGate.edit(id));
        assertTrue(ContainerSessionGate.editStoppedSession(id));
        assertFalse(ContainerSessionGate.start(id));
        assertFalse(ContainerSessionGate.edit(id));
        ContainerSessionGate.edited(id);
        assertFalse(ContainerSessionGate.start(id));
        assertFalse(ContainerSessionGate.edit(id));
        ContainerSessionGate.stop(id);
        assertTrue(ContainerSessionGate.edit(id)); ContainerSessionGate.edited(id);
        assertTrue(ContainerSessionGate.start(id));
        ContainerSessionGate.stop(id);
    }
}
