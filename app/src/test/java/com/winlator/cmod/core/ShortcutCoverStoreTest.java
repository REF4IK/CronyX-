package com.winlator.cmod.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class ShortcutCoverStoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void selectionPreservesLaunchAndSteamSettings() throws Exception {
        String original = "[Desktop Entry]\nName=MudRunner\nExec=wine C:\\Games\\MudRunner.exe\n"
                + "\n[Extra Data]\nsteamAppId=675010\nsteamLaunchMode=real\ncustomCoverArtPath=/old/cover.png\nDXVK=2.7\n";
        String updated = ShortcutCoverStore.withCoverPath(original, "/new/cover.jpg");
        assertEquals(original.replace("/old/cover.png", "/new/cover.jpg"), updated);
    }

    @Test public void addsExtrasToAnUnconfiguredShortcut() throws Exception {
        String updated = ShortcutCoverStore.withCoverPath("[Desktop Entry]\nExec=wine game.exe", "/cover.png");
        assertEquals("[Desktop Entry]\nExec=wine game.exe\n\n[Extra Data]\ncustomCoverArtPath=/cover.png\n", updated);
        assertFalse(updated.contains("steamAppId"));
    }

    @Test public void insertsIntoExtrasBeforeTheFollowingSection() throws Exception {
        String original = "[Desktop Entry]\nExec=wine game.exe\n[Extra Data]\nuuid=existing\n[Other]\nkeep=value\n";
        String updated = ShortcutCoverStore.withCoverPath(original, "/cover.png");
        assertEquals(original.replace("[Other]", "customCoverArtPath=/cover.png\n[Other]"), updated);
    }

    @Test public void replacesDuplicateCoverKeysOnlyInExtras() throws Exception {
        String original = "[Desktop Entry]\ncustomCoverArtPath=leave-this-entry\n[Extra Data]\n"
                + " customCoverArtPath = /old/a.png\nuuid=keep\ncustomCoverArtPath=/old/b.png\n";
        assertEquals("[Desktop Entry]\ncustomCoverArtPath=leave-this-entry\n[Extra Data]\n"
                + "customCoverArtPath=/new.png\nuuid=keep\n", ShortcutCoverStore.withCoverPath(original, "/new.png"));
    }

    @Test public void preservesUnicodeAndCrLf() throws Exception {
        String original = "[Desktop Entry]\r\nName=Игра\r\n[Extra Data]\r\nuuid=keep\r\n";
        String updated = ShortcutCoverStore.withCoverPath(original, "/обложки/выбранная.png");
        assertEquals(original + "customCoverArtPath=/обложки/выбранная.png\r\n", updated);
    }

    @Test public void commitsTheNewPathWithoutChangingEitherImage() throws Exception {
        File shortcut = temporary.newFile("Игра.desktop");
        File oldCover = temporary.newFile("old.png");
        File selectedCover = temporary.newFile("selected.jpg");
        Files.write(oldCover.toPath(), new byte[] {1, 2, 3});
        Files.write(selectedCover.toPath(), new byte[] {4, 5, 6});
        String original = "[Desktop Entry]\nExec=wine game.exe\n[Extra Data]\ncustomCoverArtPath=" + oldCover.getAbsolutePath() + "\n";
        Files.write(shortcut.toPath(), original.getBytes(StandardCharsets.UTF_8));

        ShortcutCoverStore.apply(shortcut, selectedCover);

        assertEquals(original.replace(oldCover.getAbsolutePath(), selectedCover.getAbsolutePath()), read(shortcut));
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(oldCover.toPath()));
        assertArrayEquals(new byte[] {4, 5, 6}, Files.readAllBytes(selectedCover.toPath()));
        assertEquals(0, temporary.getRoot().listFiles((dir, name) -> name.startsWith(".cover-selection-")).length);
    }

    @Test public void aMissingDownloadLeavesTheShortcutUntouched() throws Exception {
        File shortcut = temporary.newFile("game.desktop");
        String original = "[Desktop Entry]\nExec=wine game.exe\n[Extra Data]\ncustomCoverArtPath=/old.png\n";
        Files.write(shortcut.toPath(), original.getBytes(StandardCharsets.UTF_8));
        try {
            ShortcutCoverStore.apply(shortcut, new File(temporary.getRoot(), "missing.png"));
            fail("Missing image was accepted");
        } catch (IOException expected) {
            assertEquals(original, read(shortcut));
        }
    }

    @Test public void anInvalidShortcutIsNotOverwritten() throws Exception {
        File shortcut = temporary.newFile("game.desktop");
        File cover = temporary.newFile("selected.jpg");
        Files.write(shortcut.toPath(), "unrecognized content".getBytes(StandardCharsets.UTF_8));
        try {
            ShortcutCoverStore.apply(shortcut, cover);
            fail("Invalid shortcut was accepted");
        } catch (IOException expected) {
            assertEquals("unrecognized content", read(shortcut));
            assertTrue(cover.isFile());
        }
    }

    @Test(expected = IOException.class) public void rejectsMultilinePaths() throws Exception {
        ShortcutCoverStore.withCoverPath("[Desktop Entry]\n", "/cover.png\nExec=changed");
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
