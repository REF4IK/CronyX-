package com.winlator.cmod.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Stages complete files before publishing them. Callers hold the container edit lease. */
public final class SaveFileTransaction {
    private SaveFileTransaction() {}

    public static final class Replacement {
        public final File source;
        public final File target;
        public final String expectedSha256;

        public Replacement(File source, File target) {
            this(source, target, null);
        }

        public Replacement(File source, File target, String expectedSha256) {
            this.source = source;
            this.target = target;
            this.expectedSha256 = expectedSha256;
        }
    }

    private static final class Prepared {
        final File target;
        File staged;
        File rollback;
        String before;
        String after;
        boolean committed;
        boolean retainRollback;

        Prepared(File target) { this.target = target; }
    }

    public static File resolve(File root, String relative) throws IOException {
        if (relative == null || relative.isEmpty() || relative.startsWith("/")
                || relative.startsWith("\\") || relative.indexOf(':') >= 0
                || relative.indexOf('\0') >= 0) throw new IOException("Unsafe save path");
        File base = root.getCanonicalFile();
        File target = base;
        for (String part : relative.replace('\\', '/').split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IOException("Unsafe save path");
            }
            target = new File(target, part);
            if (Files.isSymbolicLink(target.toPath())) throw new IOException("Save path contains a symbolic link");
        }
        if (!target.getAbsoluteFile().equals(target.getCanonicalFile())) throw new IOException("Save path changed");
        return target;
    }

    private static void checkTarget(File target) throws IOException {
        if (!target.getAbsoluteFile().equals(target.getCanonicalFile())
                || Files.isSymbolicLink(target.toPath())) throw new IOException("Save path changed or contains a symbolic link");
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS) && !target.isFile()) {
            throw new IOException("Save target is not a regular file");
        }
    }

    public static String sha256(File file) throws IOException {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Save is not a regular file");
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IOException(impossible); }
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        StringBuilder text = new StringBuilder(64);
        for (byte b : digest.digest()) text.append(String.format(Locale.ROOT, "%02x", b & 255));
        return text.toString();
    }

    private static String state(File file) throws IOException {
        checkTarget(file);
        return file.isFile() ? sha256(file) : null;
    }

    private static boolean same(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }

    /** Also checks that the source did not change while it was copied. */
    public static void copyVerified(File source, File destination) throws IOException {
        String expected = sha256(source);
        try (FileInputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            out.getFD().sync();
        }
        if (!expected.equals(sha256(destination)) || !expected.equals(sha256(source))) {
            throw new IOException("Save changed while being copied; originals preserved");
        }
    }

    /** No delete/copy fallback: a failed publication must leave the previous file intact. */
    public static void publish(File staged, File target) throws IOException {
        checkTarget(target);
        if (!Files.isRegularFile(staged.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Staged save is missing or unsafe");
        try (FileOutputStream out = new FileOutputStream(staged, true)) { out.getFD().sync(); }
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @FunctionalInterface
    interface Publisher { void publish(File staged, File target) throws IOException; }

    public static void replaceAll(List<Replacement> replacements) throws IOException {
        replaceAll(replacements, SaveFileTransaction::publish);
    }

    static void replaceAll(List<Replacement> replacements, Publisher publisher) throws IOException {
        List<Prepared> files = new ArrayList<>();
        Set<String> destinations = new HashSet<>();
        try {
            // Validate every target and copy every source before touching the first original.
            for (Replacement replacement : replacements) {
                File target = replacement.target.getAbsoluteFile();
                checkTarget(target);
                if (!destinations.add(target.getPath().toLowerCase(Locale.ROOT))) throw new IOException("Duplicate save target");
                Prepared file = new Prepared(target);
                files.add(file);
                File parent = target.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Could not create save folder");
                checkTarget(target);
                file.before = state(target);
                file.staged = Files.createTempFile(parent.toPath(), ".winlator-save-", ".stage").toFile();
                copyVerified(replacement.source, file.staged);
                file.after = sha256(file.staged);
                if (replacement.expectedSha256 != null && !replacement.expectedSha256.equals(file.after)) {
                    throw new IOException("Backup checksum changed before publication; originals preserved");
                }
                if (file.before != null) {
                    file.rollback = Files.createTempFile(parent.toPath(), ".winlator-save-", ".rollback").toFile();
                    copyVerified(target, file.rollback);
                    if (!file.before.equals(sha256(file.rollback))) throw new IOException("Local save changed before restore");
                }
            }
            for (Prepared file : files) {
                if (!same(file.before, state(file.target))) throw new IOException("Local save changed before restore");
                publisher.publish(file.staged, file.target);
                file.committed = true;
            }
        } catch (IOException | RuntimeException failure) {
            for (int index = files.size() - 1; index >= 0; index--) {
                Prepared file = files.get(index);
                if (!file.committed) continue;
                try {
                    if (!same(file.after, state(file.target))) throw new IOException("Save changed during rollback");
                    if (file.rollback != null) publish(file.rollback, file.target);
                    else Files.delete(file.target.toPath());
                } catch (IOException | RuntimeException rollbackFailure) {
                    file.retainRollback = true;
                    failure.addSuppressed(new IOException("Previous save retained at " + file.rollback, rollbackFailure));
                }
            }
            throw failure;
        } finally {
            for (Prepared file : files) {
                if (file.staged != null) file.staged.delete();
                if (file.rollback != null && !file.retainRollback) file.rollback.delete();
            }
        }
    }
}
