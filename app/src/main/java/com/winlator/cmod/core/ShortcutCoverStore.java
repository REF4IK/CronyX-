package com.winlator.cmod.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Persists a downloaded cover without rewriting the shortcut's other settings. */
public final class ShortcutCoverStore {
    private ShortcutCoverStore() {}

    public static void apply(File shortcut, File cover) throws IOException {
        if (!shortcut.isFile() || !shortcut.getName().endsWith(".desktop") || !cover.isFile()) {
            throw new IOException("Shortcut or cover is missing");
        }
        String original = new String(Files.readAllBytes(shortcut.toPath()), StandardCharsets.UTF_8);
        String updated = withCoverPath(original, cover.getAbsolutePath());
        File pending = File.createTempFile(".cover-selection-", ".tmp", shortcut.getParentFile());
        try {
            try (FileOutputStream output = new FileOutputStream(pending)) {
                output.write(updated.getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            Files.move(pending.toPath(), shortcut.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            pending.delete();
        }
    }

    static String withCoverPath(String content, String path) throws IOException {
        if (path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
            throw new IOException("Invalid cover path");
        }
        String newline = content.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = content.split("\\r?\\n", -1);
        StringBuilder updated = new StringBuilder();
        boolean inExtras = false;
        boolean written = false;
        boolean foundDesktop = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == lines.length - 1 && line.isEmpty()) break;
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                if (inExtras && !written) {
                    updated.append("customCoverArtPath=").append(path).append(newline);
                    written = true;
                }
                inExtras = trimmed.equals("[Extra Data]");
                foundDesktop |= trimmed.equals("[Desktop Entry]");
            }
            int equals = trimmed.indexOf('=');
            if (inExtras && equals >= 0 && trimmed.substring(0, equals).trim().equals("customCoverArtPath")) {
                if (!written) updated.append("customCoverArtPath=").append(path).append(newline);
                written = true;
            } else {
                updated.append(line).append(newline);
            }
        }
        if (!foundDesktop) throw new IOException("Invalid desktop shortcut");
        if (!written) {
            if (!inExtras) updated.append(newline).append("[Extra Data]").append(newline);
            updated.append("customCoverArtPath=").append(path).append(newline);
        }
        return updated.toString();
    }
}
