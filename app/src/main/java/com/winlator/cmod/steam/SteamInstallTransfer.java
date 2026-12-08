package com.winlator.cmod.steam;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/** Copy, verify, switch the installation record, then remove the previous content. */
public final class SteamInstallTransfer {
    public interface Progress { void update(long copied, long total); }
    public interface Switch { void publish(File destination) throws Exception; }
    public static final class Result {
        public final File destination;
        public final boolean previousContentRetained;
        Result(File destination, boolean retained) {
            this.destination = destination;
            previousContentRetained = retained;
        }
    }
    private SteamInstallTransfer() {}

    public static Result move(File sourceFile, File destinationFile, Progress progress, Switch publish) throws Exception {
        Path source = sourceFile.getCanonicalFile().toPath();
        Path destination = destinationFile.getCanonicalFile().toPath();
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) || source.equals(destination)
                || source.startsWith(destination) || destination.startsWith(source)) {
            throw new IOException("Choose another Steam library folder");
        }
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Destination already exists");
        Path parent = destination.getParent();
        if (parent == null) throw new IOException("Invalid destination");
        Files.createDirectories(parent);
        List<Path> entries = new ArrayList<>();
        long total = 0;
        try (Stream<Path> paths = Files.walk(source)) {
            java.util.Iterator<Path> iterator = paths.iterator();
            while (iterator.hasNext()) {
                checkInterrupted();
                Path path = iterator.next();
                if (Files.isSymbolicLink(path) || !(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                        || Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))) {
                    throw new IOException("Installation contains a symbolic link or unsupported file");
                }
                if (entries.size() >= 200000) throw new IOException("Installation contains too many files");
                entries.add(path);
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) total = Math.addExact(total, Files.size(path));
            }
        }
        if (parent.toFile().getUsableSpace() < total) throw new IOException("Not enough space in the destination library");
        Path stage = parent.resolve(".steam-move-" + UUID.randomUUID());
        Files.createDirectory(stage);
        boolean published = false;
        try {
            byte[] buffer = new byte[128 * 1024];
            Map<Path, byte[]> hashes = new LinkedHashMap<>();
            long done = 0;
            long reportedAt = System.nanoTime();
            progress.update(0, total);
            for (Path path : entries) {
                checkInterrupted();
                Path target = stage.resolve(source.relativize(path));
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(target);
                    continue;
                }
                long size = Files.size(path);
                long modified = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis();
                MessageDigest expected = digest();
                try (InputStream input = Files.newInputStream(path); FileOutputStream output = new FileOutputStream(target.toFile())) {
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkInterrupted();
                        output.write(buffer, 0, count);
                        expected.update(buffer, 0, count);
                        done += count;
                        long now = System.nanoTime();
                        if (done == total || now - reportedAt >= 100000000L) {
                            progress.update(done, total);
                            reportedAt = now;
                        }
                    }
                    output.getFD().sync();
                }
                MessageDigest actual = digest();
                try (InputStream input = Files.newInputStream(target)) {
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkInterrupted();
                        actual.update(buffer, 0, count);
                    }
                }
                byte[] hash = expected.digest();
                if (!Arrays.equals(hash, actual.digest()) || Files.size(path) != size
                        || Files.size(target) != size || Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis() != modified) {
                    throw new IOException("Installation changed during transfer; previous content preserved");
                }
                hashes.put(path, hash);
                target.toFile().setLastModified(modified);
                if (Files.isExecutable(path)) target.toFile().setExecutable(true, false);
            }
            // Recheck files copied early and detect additions before switching the record.
            try (Stream<Path> paths = Files.walk(source)) {
                if (paths.count() != entries.size()) throw new IOException("Installation changed during transfer");
            }
            for (Map.Entry<Path, byte[]> entry : hashes.entrySet()) {
                checkInterrupted();
                if (Files.isSymbolicLink(entry.getKey()) || !Files.isRegularFile(entry.getKey(), LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Installation changed during transfer");
                }
                MessageDigest current = digest();
                try (InputStream input = Files.newInputStream(entry.getKey())) {
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkInterrupted();
                        current.update(buffer, 0, count);
                    }
                }
                if (!Arrays.equals(current.digest(), entry.getValue())) throw new IOException("Installation changed during transfer");
            }
            // The original remains authoritative until every file has been checked.
            checkInterrupted();
            Files.move(stage, destination);
            published = true;
            try { publish.publish(destination.toFile()); }
            catch (Exception error) {
                throw new IOException("Could not switch the installation. Original and verified copy preserved: " + destination, error);
            }
            boolean retained = false;
            try { removeOwnedTree(source); } catch (IOException error) { retained = true; }
            return new Result(destination.toFile(), retained);
        } finally {
            // Once published, retain a verified destination even if metadata rollback fails.
            if (!published) removeOwnedTree(stage);
        }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Steam transfer interrupted");
    }
    private static void removeOwnedTree(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            java.util.Iterator<Path> iterator = paths.sorted(java.util.Comparator.reverseOrder()).iterator();
            while (iterator.hasNext()) Files.delete(iterator.next());
        }
    }
}
