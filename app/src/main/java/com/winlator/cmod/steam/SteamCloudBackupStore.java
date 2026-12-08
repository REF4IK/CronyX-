package com.winlator.cmod.steam;

import com.winlator.cmod.core.SaveFileTransaction;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Map;

/** Private pre-download copies, including the original array manifests written by SteamNativeCloud. */
public final class SteamCloudBackupStore {
    private static final long MAX_FILE = 64L * 1024 * 1024;
    private SteamCloudBackupStore() {}

    public static final class Backup {
        public final File directory;
        public final long createdAt;
        public final int fileCount;
        public final boolean beforeRestore;
        final Map<String, String> checksums;

        Backup(File directory, long createdAt, int fileCount, boolean beforeRestore, Map<String, String> checksums) {
            this.directory = directory;
            this.createdAt = createdAt;
            this.fileCount = fileCount;
            this.beforeRestore = beforeRestore;
            this.checksums = checksums;
        }
    }

    private static final class Contents {
        final Backup backup;
        final List<SaveFileTransaction.Replacement> files;

        Contents(Backup backup, List<SaveFileTransaction.Replacement> files) {
            this.backup = backup;
            this.files = files;
        }
    }

    private static File checkedDirectory(File root, File directory) throws IOException {
        File base = root.getCanonicalFile();
        File checked = directory.getAbsoluteFile();
        if (!checked.equals(checked.getCanonicalFile()) || !base.equals(checked.getParentFile())
                || Files.isSymbolicLink(checked.toPath()) || !checked.isDirectory()) {
            throw new IOException("Backup is outside this game's history");
        }
        return checked;
    }

    private static File checkedTarget(String raw, Collection<File> roots, Collection<String> currentPaths) throws IOException {
        File target = new File(raw).getAbsoluteFile();
        if (!new File(raw).isAbsolute() || !target.equals(target.getCanonicalFile())) {
            throw new IOException("Backup target changed or contains a symbolic link");
        }
        for (File root : roots) {
            File base = root.getCanonicalFile();
            if (!target.equals(base) && target.toPath().startsWith(base.toPath())) {
                String relative = base.toPath().relativize(target.toPath()).toString();
                File safe = SaveFileTransaction.resolve(base, relative);
                boolean current = false;
                for (String path : currentPaths) if (safe.getPath().equalsIgnoreCase(path)) { current = true; break; }
                if (!current) throw new IOException("Backup path is not an active Steam Cloud save path");
                return safe;
            }
        }
        throw new IOException("Backup belongs to a different container or save folder");
    }

    private static Contents read(File root, File directory, int appId, int containerId, long user,
                                 Collection<File> roots, Collection<String> currentPaths, boolean verify) throws Exception {
        File folder = checkedDirectory(root, directory);
        File manifest = new File(folder, "manifest.json");
        if (!Files.isRegularFile(manifest.toPath(), LinkOption.NOFOLLOW_LINKS) || manifest.length() > 4 * 1024 * 1024) {
            throw new IOException("Backup manifest is missing or too large");
        }
        String text = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8).trim();
        boolean legacy = text.startsWith("[");
        JSONObject metadata = legacy ? null : new JSONObject(text);
        if (!legacy && (metadata.getInt("version") != 2 || metadata.getInt("appId") != appId
                || metadata.getInt("containerId") != containerId || metadata.getLong("user") != user)) {
            throw new IOException("Backup belongs to a different game, account or container");
        }
        JSONArray entries = legacy ? new JSONArray(text) : metadata.getJSONArray("files");
        if (entries.length() > 5000) throw new IOException("Backup has too many files");
        List<SaveFileTransaction.Replacement> files = new ArrayList<>();
        Set<String> targets = new HashSet<>();
        Map<String, String> checksums = new LinkedHashMap<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            // A cloud-only file had no previous local copy; it is never a restore target.
            if (!legacy && !entry.getBoolean("existed")) continue;
            String name = entry.getString("backup");
            if (!name.matches("[0-9]+\\.original")) throw new IOException("Unsafe backup filename");
            File original = SaveFileTransaction.resolve(folder, name);
            // Old manifests also named originals for files that did not exist before downloading.
            // Restore never deletes a subsequently created save for those entries.
            if (legacy && !Files.exists(original.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            File target = checkedTarget(entry.getString("path"), roots, currentPaths);
            if (!Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Save is no longer present at this Steam path");
            if (!Files.isRegularFile(original.toPath(), LinkOption.NOFOLLOW_LINKS) || original.length() > MAX_FILE) {
                throw new IOException("Original save is missing or exceeds 64 MiB");
            }
            if (!targets.add(target.getPath().toLowerCase(java.util.Locale.ROOT))) throw new IOException("Duplicate backup target");
            if (verify && !legacy && !entry.getString("sha256").equals(SaveFileTransaction.sha256(original))) {
                throw new IOException("Backup checksum mismatch; current saves preserved");
            }
            String checksum = SaveFileTransaction.sha256(original);
            checksums.put(name, checksum);
            files.add(new SaveFileTransaction.Replacement(original, target, checksum));
        }
        long time = legacy ? parseTime(folder) : metadata.getLong("createdAt");
        checksums.put("manifest.json", SaveFileTransaction.sha256(manifest));
        return new Contents(new Backup(folder, time, files.size(), !legacy && "restore".equals(metadata.optString("origin")), checksums), files);
    }

    private static long parseTime(File directory) {
        try { return Long.parseLong(directory.getName().split("-", 2)[0]); }
        catch (NumberFormatException invalid) { return directory.lastModified(); }
    }

    public static List<Backup> list(File root, int appId, int containerId, long user,
                                    Collection<File> roots, Collection<String> currentPaths) {
        List<Backup> result = new ArrayList<>();
        File[] directories = root.listFiles();
        for (File directory : directories != null ? directories : new File[0]) {
            if (directory.getName().startsWith(".")) continue;
            try {
                Backup backup = read(root, directory, appId, containerId, user, roots, currentPaths, false).backup;
                if (backup.fileCount > 0) result.add(backup);
            } catch (Exception invalid) { /* A different container or incomplete capture is not restorable here. */ }
        }
        result.sort(Comparator.comparingLong((Backup backup) -> backup.createdAt).reversed());
        return result;
    }

    public static Backup capture(File root, int appId, int containerId, long user, Collection<File> roots,
                                 Collection<String> currentPaths, List<File> targets, String origin) throws Exception {
        if (targets.size() > 5000) throw new IOException("Too many saves to back up");
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Could not create backup history");
        File base = root.getCanonicalFile();
        File pending = Files.createTempDirectory(base.toPath(), ".pending-").toFile();
        boolean published = false;
        try {
            long time = System.currentTimeMillis();
            JSONArray entries = new JSONArray();
            for (int i = 0; i < targets.size(); i++) {
                File target = checkedTarget(targets.get(i).getPath(), roots, currentPaths);
                boolean exists = Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS);
                if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS) && !exists) throw new IOException("Backup target is not a regular file");
                String name = i + ".original";
                JSONObject entry = new JSONObject().put("path", target.getPath()).put("backup", name).put("existed", exists);
                if (exists) {
                    if (target.length() > MAX_FILE) throw new IOException("Save exceeds 64 MiB");
                    File copy = new File(pending, name);
                    SaveFileTransaction.copyVerified(target, copy);
                    copy.setLastModified(target.lastModified());
                    entry.put("sha256", SaveFileTransaction.sha256(copy));
                }
                entries.put(entry);
            }
            JSONObject metadata = new JSONObject().put("version", 2).put("appId", appId).put("containerId", containerId)
                    .put("user", user).put("createdAt", time).put("origin", origin).put("files", entries);
            File temporary = new File(pending, "manifest.tmp");
            Files.write(temporary.toPath(), metadata.toString().getBytes(StandardCharsets.UTF_8));
            SaveFileTransaction.publish(temporary, new File(pending, "manifest.json"));
            File destination = new File(base, time + "-" + UUID.randomUUID());
            Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE);
            published = true;
            return read(root, destination, appId, containerId, user, roots, currentPaths, true).backup;
        } finally {
            if (!published) {
                File[] ownFiles = pending.listFiles();
                if (ownFiles != null) for (File file : ownFiles) file.delete();
                pending.delete();
            }
        }
    }

    public static int restore(File root, Backup backup, int appId, int containerId, long user,
                              Collection<File> roots, Collection<String> currentPaths) throws Exception {
        Contents contents = read(root, backup.directory, appId, containerId, user, roots, currentPaths, true);
        if (!contents.backup.checksums.equals(backup.checksums)) throw new IOException("Backup changed after selection; select it again");
        if (contents.files.isEmpty()) throw new IOException("No original saves in this backup");
        List<File> targets = new ArrayList<>();
        for (SaveFileTransaction.Replacement file : contents.files) targets.add(file.target);
        capture(root, appId, containerId, user, roots, currentPaths, targets, "restore");
        SaveFileTransaction.replaceAll(contents.files);
        return contents.files.size();
    }
}
