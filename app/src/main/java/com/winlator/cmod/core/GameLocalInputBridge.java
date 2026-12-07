package com.winlator.cmod.core;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.steam.SteamGames;
import com.winlator.cmod.steam.SteamShortcut;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reversible interception of existing app-local XInput DLLs. Call on a launch worker after
 * the previous guest has exited, before installing prefix DLLs or starting the next guest.
 * This does not resolve shell links, discover child executables, install missing aliases,
 * intercept WGI, or replace DirectInput/mod-loader DLLs. External writers must be stopped
 * by the caller: the private lock serializes this helper across containers, not Steam itself.
 * Disabling restores all known game directories, even without a shortcut/container. Originals
 * are restored on this post-barrier launch/off call, never from a UI exit before Wine stops.
 */
public final class GameLocalInputBridge {
    private static final String[] ALIASES = {"xinput1_1.dll", "xinput1_2.dll", "xinput1_3.dll",
            "xinput1_4.dll", "xinput9_1_0.dll", "xinputuap.dll"};
    private static final Object PROCESS_LOCK = new Object();
    private static final int MAX_JSON = 256 * 1024;
    private static final int MAX_ASSET = 16 * 1024 * 1024;
    private static final LinkOption[] NOFOLLOW = {LinkOption.NOFOLLOW_LINKS};

    private GameLocalInputBridge() {}

    public static void prepare(Context context, Container container, Shortcut shortcut,
                               boolean enabled) throws IOException {
        if (context == null) return;
        File executable = enabled ? resolveExecutable(context, container, shortcut) : null;
        if (enabled && executable == null) return;
        // JVM synchronization prevents overlapping FileLocks in this process. The OS lock
        // uses the canonical game directory, independent of the selected container/prefix.
        synchronized (PROCESS_LOCK) {
            File privateRoot = context.getFilesDir().getCanonicalFile();
            if (!enabled && !Files.exists(new File(privateRoot, "cmod-input-games").toPath(), NOFOLLOW)) return;
            File base = privateDirectory(privateRoot, "cmod-input-games");
            File registryLock = new File(base, "registry.lock");
            regularIfPresent(registryLock);
            // Also serialize enumeration against a different process registering a new game.
            try (RandomAccessFile file = new RandomAccessFile(registryLock, "rw");
                 FileChannel channel = file.getChannel(); FileLock ignored = channel.lock()) {
                if (enabled) {
                    File folder = executable.getParentFile();
                    File state = privateDirectory(base, hash(folder.getPath().getBytes(StandardCharsets.UTF_8)));
                    prepareFolder(context, folder, state, true);
                } else {
                    List<RegisteredFolder> games = registeredFolders(base);
                    // Global off must detect a corrupt original in B before restoring A.
                    for (RegisteredFolder game : games)
                        for (Entry entry : readJournal(game.folder, game.state).values())
                            checkedOriginal(game.folder, game.state, entry);
                    for (RegisteredFolder game : games) {
                        // Do not follow a replaced directory symlink into an unknown install.
                        // Retain unreachable journals so a later call can restore a remounted game.
                        if (Files.isDirectory(game.folder.toPath(), NOFOLLOW)
                                && game.folder.equals(game.folder.getCanonicalFile()))
                            prepareFolder(context, game.folder, game.state, false);
                    }
                }
            }
        }
    }

    private static void prepareFolder(Context context, File folder, File state, boolean enabled)
            throws IOException {
        File lockFile = new File(state, "game.lock");
        regularIfPresent(lockFile);
        try (RandomAccessFile file = new RandomAccessFile(lockFile, "rw");
             FileChannel channel = file.getChannel(); FileLock ignored = channel.lock()) {
            prepareLocked(context, folder, state, enabled);
        }
    }

    private static List<RegisteredFolder> registeredFolders(File base) throws IOException {
        List<RegisteredFolder> result = new ArrayList<>();
        File[] children = base.listFiles();
        if (children == null) throw new IOException("Cannot read local XInput registry");
        for (File state : children) {
            if (!state.getName().matches("[0-9a-f]{64}") || !Files.isDirectory(state.toPath(), NOFOLLOW)) continue;
            File journal = new File(state, "state.json");
            if (!Files.exists(journal.toPath(), NOFOLLOW)) continue;
            regularIfPresent(journal);
            try {
                JSONObject json = new JSONObject(new String(readLimited(Files.newInputStream(journal.toPath(),
                        NOFOLLOW), MAX_JSON), StandardCharsets.UTF_8));
                String path = json.getString("directory");
                File folder = new File(path);
                if (json.getInt("version") != 1 || !folder.isAbsolute()
                        || !folder.getPath().equals(path)
                        || !state.getName().equals(hash(path.getBytes(StandardCharsets.UTF_8))))
                    throw new IOException("Invalid local XInput registry identity");
                result.add(new RegisteredFolder(folder, state));
            } catch (JSONException e) {
                throw new IOException("Invalid local XInput registry journal", e);
            }
        }
        return result;
    }

    private static void prepareLocked(Context context, File folder, File state, boolean enabled)
            throws IOException {
        expectFolder(folder);
        LinkedHashMap<String, Entry> entries = readJournal(folder, state);
        // Check every retained original before recovery, updates, or restoration can touch
        // any game file. A missing/corrupt backup is an error, never permission to overwrite.
        for (Entry entry : entries.values()) checkedOriginal(folder, state, entry);
        recover(folder, state, entries);

        List<Plan> plans = new ArrayList<>();
        boolean forgotten = false;
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();) {
            Entry entry = it.next();
            File target = new File(folder, entry.name);
            String current = targetHash(target);
            if (!entry.installed.equals(current)) {
                // A Steam/user update, deletion or symlink is no longer ours. In enabled
                // mode a supported replacement below will be backed up as a NEW original.
                it.remove();
                forgotten = true;
            } else if (!enabled) {
                plans.add(new Plan(entry.name, current, entry.original, true,
                        checkedOriginal(folder, state, entry), null));
            }
        }

        if (enabled) {
            Map<String, String> manifest = null;
            Map<String, Artifact> artifacts = new HashMap<>();
            for (File target : existingAliases(folder)) {
                String before = targetHash(target);
                if (before == null) continue;
                Entry owned = entries.get(target.getName());
                boolean ours = owned != null && owned.installed.equals(before);
                File original = ours ? checkedOriginal(folder, state, owned) : target;
                String architecture = architecture(original);
                if (architecture == null) continue;
                if (manifest == null) manifest = readManifest(context);
                String asset = architecture + "/" + target.getName().toLowerCase(Locale.ROOT);
                Artifact payload = artifacts.get(asset);
                if (payload == null) {
                    payload = readArtifact(context, manifest, asset, architecture);
                    artifacts.put(asset, payload);
                }
                if (before.equals(payload.sha256)) continue;
                String originalHash = ours ? owned.original : before;
                if (!ours) saveOriginal(folder, state, target, originalHash);
                plans.add(new Plan(target.getName(), before, originalHash, ours, null, payload));
            }
        }

        // Complete preflight for the entire small set before the first target is replaced.
        for (Plan plan : plans) {
            checkedOriginal(folder, state, new Entry(plan.name, plan.original, plan.before));
            expectTarget(new File(folder, plan.name), plan.before);
        }
        if (forgotten) writeJournal(folder, state, entries);
        for (Plan plan : plans) apply(folder, state, entries, plan);
    }

    private static List<File> existingAliases(File folder) throws IOException {
        File[] children = folder.listFiles();
        if (children == null) throw new IOException("Cannot list game directory: " + folder);
        Map<String, File> unique = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (File child : children) {
            String lower = child.getName().toLowerCase(Locale.ROOT);
            if (!alias(child.getName())) continue;
            if (unique.put(lower, child) != null) ambiguous.add(lower);
        }
        List<File> result = new ArrayList<>();
        for (Map.Entry<String, File> candidate : unique.entrySet()) {
            if (!ambiguous.contains(candidate.getKey()) && regular(candidate.getValue()))
                result.add(candidate.getValue());
        }
        return result;
    }

    private static void apply(File folder, File state, LinkedHashMap<String, Entry> entries,
                              Plan plan) throws IOException {
        expectFolder(folder);
        File target = new File(folder, plan.name);
        String after = plan.payload == null ? plan.original : plan.payload.sha256;
        Entry pending = new Entry(plan.name, plan.original,
                plan.payload == null ? plan.before : after);
        pending.phase = plan.payload == null ? "restore" : "install";
        pending.previous = plan.before;
        pending.previousOwned = plan.ours;
        pending.temp = ".cmod-input-" + UUID.randomUUID().toString().replace("-", "") + ".tmp";
        entries.put(pending.name, pending);
        writeJournal(folder, state, entries); // durable write-ahead, including the staging name

        File stage = new File(folder, pending.temp);
        boolean created = false;
        try {
            try (FileChannel out = FileChannel.open(stage.toPath(), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                created = true;
                if (plan.payload != null) {
                    ByteBuffer bytes = ByteBuffer.wrap(plan.payload.bytes);
                    while (bytes.hasRemaining()) out.write(bytes);
                } else {
                    try (InputStream input = Files.newInputStream(plan.source.toPath(), NOFOLLOW)) {
                        byte[] buffer = new byte[65536];
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, count);
                            while (bytes.hasRemaining()) out.write(bytes);
                        }
                    }
                }
                copyAttributes(plan.payload == null ? plan.source : target, stage);
                out.force(true);
            }
            if (!after.equals(digest(stage))) throw new IOException("Staged XInput DLL hash mismatch");
            expectFolder(folder);
            expectTarget(target, plan.before); // never overwrite an observed concurrent update
            Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            syncDirectory(folder);
            if (plan.payload == null) entries.remove(plan.name);
            else entries.put(plan.name, new Entry(plan.name, plan.original, after));
            writeJournal(folder, state, entries);
        } finally {
            if (created && regular(stage)) Files.deleteIfExists(stage.toPath());
        }
    }

    private static void recover(File folder, File state, LinkedHashMap<String, Entry> entries)
            throws IOException {
        boolean changed = false;
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();) {
            Entry entry = it.next();
            if ("owned".equals(entry.phase)) continue;
            String current = targetHash(new File(folder, entry.name));
            if ("install".equals(entry.phase) && entry.installed.equals(current)) {
                entry.phase = "owned"; // rename completed, commit was interrupted
            } else if ("install".equals(entry.phase) && entry.previousOwned
                    && entry.previous.equals(current)) {
                entry.installed = entry.previous; // old owned version is still present
                entry.phase = "owned";
            } else if ("restore".equals(entry.phase) && entry.installed.equals(current)) {
                entry.phase = "owned"; // restoration never reached the rename
            } else {
                it.remove(); // original still present, restore completed, or external update
            }
            File stage = new File(folder, entry.temp);
            if (regular(stage)) Files.delete(stage.toPath());
            entry.temp = null;
            entry.previous = null;
            entry.previousOwned = false;
            changed = true;
        }
        if (changed) writeJournal(folder, state, entries);
    }

    private static File checkedOriginal(File folder, File state, Entry entry) throws IOException {
        File backup = originalPath(folder, state, entry.name, entry.original);
        if (!regular(backup) || !entry.original.equals(digest(backup)))
            throw new IOException("Missing or corrupt original XInput DLL: " + entry.name);
        return backup;
    }

    private static File originalPath(File folder, File state, String name, String sha256)
            throws IOException {
        File originals = privateDirectory(state, "originals");
        File target = new File(folder, name);
        File identity = privateDirectory(originals,
                hash(target.getPath().getBytes(StandardCharsets.UTF_8)));
        return new File(identity, sha256 + ".dll");
    }

    private static void saveOriginal(File folder, File state, File target, String expected)
            throws IOException {
        File backup = originalPath(folder, state, target.getName(), expected);
        if (Files.exists(backup.toPath(), NOFOLLOW)) {
            if (!regular(backup) || !expected.equals(digest(backup)))
                throw new IOException("Corrupt original XInput backup: " + target.getName());
            return;
        }
        File stage = new File(backup.getParentFile(), UUID.randomUUID() + ".tmp");
        try {
            try (FileChannel out = FileChannel.open(stage.toPath(), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
                 InputStream input = Files.newInputStream(target.toPath(), NOFOLLOW)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, count);
                    while (bytes.hasRemaining()) out.write(bytes);
                }
                copyAttributes(target, stage);
                out.force(true);
            }
            if (!expected.equals(digest(stage)))
                throw new IOException("XInput DLL changed while backing up: " + target);
            expectTarget(target, expected);
            Files.move(stage.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE);
            syncDirectory(backup.getParentFile());
        } finally {
            Files.deleteIfExists(stage.toPath());
        }
    }

    private static LinkedHashMap<String, Entry> readJournal(File folder, File state) throws IOException {
        LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
        File journal = new File(state, "state.json");
        if (!Files.exists(journal.toPath(), NOFOLLOW)) return entries;
        regularIfPresent(journal);
        try {
            JSONObject root = new JSONObject(new String(readLimited(Files.newInputStream(journal.toPath(),
                    NOFOLLOW), MAX_JSON), StandardCharsets.UTF_8));
            if (root.getInt("version") != 1 || !folder.getPath().equals(root.getString("directory")))
                throw new IOException("Invalid local XInput journal identity");
            JSONArray files = root.getJSONArray("files");
            if (files.length() > ALIASES.length) throw new IOException("Too many local XInput records");
            Set<String> names = new HashSet<>();
            for (int i = 0; i < files.length(); i++) {
                JSONObject item = files.getJSONObject(i);
                String name = item.getString("name");
                if (!alias(name) || !names.add(name.toLowerCase(Locale.ROOT)))
                    throw new IOException("Invalid local XInput journal target");
                Entry entry = new Entry(name, sha(item.getString("originalSha256")),
                        sha(item.getString("installedSha256")));
                entry.phase = item.getString("phase");
                if (!"owned".equals(entry.phase)) {
                    if (!"install".equals(entry.phase) && !"restore".equals(entry.phase))
                        throw new IOException("Invalid local XInput journal phase");
                    entry.previous = sha(item.getString("previousSha256"));
                    entry.previousOwned = item.getBoolean("previousOwned");
                    entry.temp = item.getString("temp");
                    if (!entry.temp.matches("\\.cmod-input-[0-9a-f]{32}\\.tmp"))
                        throw new IOException("Invalid local XInput staging path");
                    if ("restore".equals(entry.phase) && !entry.installed.equals(entry.previous))
                        throw new IOException("Invalid local XInput restore record");
                }
                entries.put(name, entry);
            }
        } catch (JSONException e) {
            throw new IOException("Invalid local XInput journal", e);
        }
        return entries;
    }

    private static void writeJournal(File folder, File state, Map<String, Entry> entries)
            throws IOException {
        byte[] bytes;
        try {
            JSONArray files = new JSONArray();
            for (Entry entry : entries.values()) {
                JSONObject item = new JSONObject().put("name", entry.name)
                        .put("originalSha256", entry.original).put("installedSha256", entry.installed)
                        .put("phase", entry.phase);
                if (!"owned".equals(entry.phase)) item.put("previousSha256", entry.previous)
                        .put("previousOwned", entry.previousOwned).put("temp", entry.temp);
                files.put(item);
            }
            bytes = new JSONObject().put("version", 1).put("directory", folder.getPath())
                    .put("files", files).toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException e) {
            throw new IOException("Cannot encode local XInput journal", e);
        }
        File journal = new File(state, "state.json");
        regularIfPresent(journal);
        File stage = new File(state, UUID.randomUUID() + ".tmp");
        try {
            try (FileChannel out = FileChannel.open(stage.toPath(), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) out.write(buffer);
                out.force(true);
            }
            Files.move(stage.toPath(), journal.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            syncDirectory(state);
        } finally {
            Files.deleteIfExists(stage.toPath());
        }
    }

    private static Map<String, String> readManifest(Context context) throws IOException {
        Map<String, String> result = new HashMap<>();
        try {
            JSONObject root = new JSONObject(new String(readLimited(
                    context.getAssets().open("cmod-input/manifest.json"), MAX_JSON), StandardCharsets.UTF_8));
            if (root.getInt("version") != 1) throw new IOException("Unsupported XInput asset manifest");
            JSONArray files = root.getJSONArray("files");
            if (files.length() > 128) throw new IOException("Too many XInput asset records");
            for (int i = 0; i < files.length(); i++) {
                JSONObject entry = files.getJSONObject(i);
                String path = entry.getString("path");
                if (!path.matches("(x86|x64|arm64x)/[a-z0-9_]+\\.dll")
                        || result.put(path, sha(entry.getString("sha256"))) != null)
                    throw new IOException("Invalid XInput asset manifest path");
            }
        } catch (JSONException e) {
            throw new IOException("Invalid XInput asset manifest", e);
        }
        return result;
    }

    private static Artifact readArtifact(Context context, Map<String, String> manifest,
                                         String path, String architecture) throws IOException {
        String expected = manifest.get(path);
        if (expected == null) throw new IOException("Missing XInput asset manifest entry: " + path);
        byte[] bytes = readLimited(context.getAssets().open("cmod-input/" + path), MAX_ASSET);
        if (!expected.equals(hash(bytes)) || !architecture.equals(peArchitecture(bytes, true)))
            throw new IOException("Invalid XInput asset hash or PE architecture: " + path);
        return new Artifact(bytes, expected);
    }

    private static String architecture(File file) throws IOException {
        return peArchitecture(peHeader(file), true);
    }

    private static byte[] peHeader(File file) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            if (input.length() < 64) return new byte[0];
            byte[] dos = new byte[64];
            input.readFully(dos);
            long pe = u32(dos, 60);
            if (dos[0] != 'M' || dos[1] != 'Z' || pe < 64 || pe > 1024 * 1024
                    || pe + 26 > input.length()) return new byte[0];
            byte[] header = new byte[(int) pe + 26];
            System.arraycopy(dos, 0, header, 0, dos.length);
            input.seek(pe);
            input.readFully(header, (int) pe, 26);
            int optionalSize = u16(header, (int) pe + 20);
            int sections = u16(header, (int) pe + 6);
            long end = pe + 24L + optionalSize + 40L * sections;
            if (sections == 0 || sections > 96 || optionalSize < 2
                    || end > input.length() || end > 2 * 1024 * 1024) return new byte[0];
            header = new byte[(int) end];
            input.seek(0);
            input.readFully(header);
            return header;
        }
    }

    private static String peArchitecture(byte[] header, boolean dll) {
        int machine = peMachine(header, dll);
        if (machine == 0x14c && u16(header, (int) u32(header, 60) + 24) == 0x10b) return "x86";
        if (machine == 0 || u16(header, (int) u32(header, 60) + 24) != 0x20b) return null;
        if (machine == 0x8664) return "x64";
        if (machine == 0xaa64) return "arm64x";
        return null;
    }

    private static int peMachine(byte[] header, boolean dll) {
        if (header.length < 64 || header[0] != 'M' || header[1] != 'Z') return 0;
        long position = u32(header, 60);
        if (position < 64 || position + 26 > header.length) return 0;
        int pe = (int) position;
        int sections = u16(header, pe + 6), optional = u16(header, pe + 20);
        if (u32(header, pe) != 0x4550 || sections == 0 || sections > 96
                || position + 24 + optional + 40L * sections > header.length) return 0;
        int flags = u16(header, pe + 22), machine = u16(header, pe + 4);
        if ((flags & 2) == 0 || ((flags & 0x2000) != 0) != dll) return 0;
        int magic = u16(header, pe + 24);
        return (magic == 0x10b && optional >= 96) || (magic == 0x20b && optional >= 112) ? machine : 0;
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }

    private static long u32(byte[] bytes, int offset) {
        return (u16(bytes, offset) | ((long) u16(bytes, offset + 2) << 16)) & 0xffffffffL;
    }

    private static File resolveExecutable(Context context, Container container, Shortcut shortcut) {
        if (context == null || container == null || shortcut == null || shortcut.isTemporary()) return null;
        try {
            Integer appId = SteamShortcut.appId(shortcut);
            if (appId != null) {
                if (!"1".equals(shortcut.getExtra("steamConfigured"))) return null;
                File root = SteamGames.INSTANCE.directory(context, appId).getCanonicalFile();
                String relative = shortcut.getExtra("steamExecutable").replace('\\', '/');
                if (relative.isEmpty() || relative.startsWith("/") || relative.contains(":")
                        || !safePath(relative)) return null;
                File candidate = new File(root, relative).getCanonicalFile();
                if (!candidate.toPath().startsWith(root.toPath())) return null;
                return reliableExecutable(context, container, candidate);
            }

            String exec = null;
            if (shortcut.file != null && shortcut.file.isFile()) {
                String section = "";
                String desktop = new String(readLimited(Files.newInputStream(shortcut.file.toPath()),
                        MAX_JSON), StandardCharsets.UTF_8);
                for (String line : desktop.split("\n")) {
                    line = line.trim();
                    if (line.startsWith("[") && line.endsWith("]")) section = line;
                    else if ("[Desktop Entry]".equals(section) && line.startsWith("Exec=")) {
                        if (exec != null) return null;
                        exec = line.substring(5).trim();
                    }
                }
            }
            if (exec != null) {
                String arguments = wineArguments(exec);
                // An existing command is authoritative; do not reinterpret shell/launcher commands.
                return arguments == null ? null : executableFromArguments(context, container, arguments);
            }
            return executableFromArguments(context, container, shortcut.path);
        } catch (Exception ignored) {
            // An unresolved link, inaccessible installation, or malformed shortcut is not a target.
            return null;
        }
    }

    private static String wineArguments(String command) {
        int offset = 0;
        boolean env = false;
        for (int i = 0; i < 32; i++) {
            Token token = token(command, offset);
            if (token == null) return null;
            String name = token.text;
            if (i == 0 && "env".equals(name)) env = true;
            else if (env && name.matches("[A-Za-z_][A-Za-z0-9_]*=.*")) { /* environment assignment */ }
            else if ("wine".equals(name) || "wine64".equals(name))
                return command.substring(token.end).trim();
            else return null;
            offset = token.end;
        }
        return null;
    }

    private static File executableFromArguments(Context context, Container container, String arguments)
            throws IOException {
        if (arguments == null) return null;
        arguments = arguments.trim();
        if (arguments.isEmpty()) return null;
        if (arguments.charAt(0) == '"' || arguments.charAt(0) == '\'') {
            Token first = token(arguments, 0);
            return first == null ? null : resolveFullPath(context, container, first.text);
        }
        // Some old .desktop writers left spaces unquoted. Accept an exact existing .exe
        // prefix only when it is unambiguous; never guess a basename or a working directory.
        File found = null;
        String lower = arguments.toLowerCase(Locale.ROOT);
        int attempts = 0;
        for (int pos = lower.indexOf(".exe"); pos >= 0; pos = lower.indexOf(".exe", pos + 4)) {
            int end = pos + 4;
            if (end < arguments.length() && !Character.isWhitespace(arguments.charAt(end))) continue;
            if (++attempts > 16) return null;
            File candidate = resolveFullPath(context, container, unescapePath(arguments.substring(0, end)));
            if (candidate != null && found != null && !found.equals(candidate)) return null;
            if (candidate != null) found = candidate;
        }
        return found;
    }

    private static File resolveFullPath(Context context, Container container, String path) throws IOException {
        path = unescapePath(path).replace('\\', '/');
        if (!safePath(path)) return null;
        File candidate;
        if (path.matches("[A-Za-z]:/.*")) {
            File drive = new File(container.getRootDir(), ".wine/dosdevices/"
                    + Character.toLowerCase(path.charAt(0)) + ":");
            if (!drive.isDirectory()) return null;
            candidate = new File(drive.getCanonicalFile(), path.substring(3)).getCanonicalFile();
        } else if (path.startsWith("/") && !path.startsWith("//")) {
            candidate = new File(path).getCanonicalFile();
        } else return null;
        return reliableExecutable(context, container, candidate);
    }

    private static File reliableExecutable(Context context, Container container, File candidate)
            throws IOException {
        if (!candidate.getName().toLowerCase(Locale.ROOT).endsWith(".exe") || !regular(candidate)
                || peMachine(peHeader(candidate), false) == 0) return null;
        String name = candidate.getName().toLowerCase(Locale.ROOT);
        if (Arrays.asList("steam.exe", "steamservice.exe", "winhandler.exe", "wineboot.exe", "wfm.exe",
                "explorer.exe", "services.exe", "cmd.exe", "rundll32.exe", "msiexec.exe").contains(name)) return null;
        File prefix = new File(container.getRootDir(), ".wine").getCanonicalFile();
        File image = new File(container.getRootDir(), "../..").getCanonicalFile();
        for (File excluded : new File[] {new File(prefix, "drive_c/windows"), context.getCacheDir(),
                context.getCodeCacheDir(), new File(context.getFilesDir(), "cmod-input-games"),
                new File(image, "tmp"), new File(image, "usr/tmp"), new File("/tmp"),
                new File("/var/tmp"), new File("/data/local/tmp"), new File("/proc"),
                new File("/sys"), new File("/dev")}) {
            if (excluded != null && candidate.toPath().startsWith(excluded.getCanonicalFile().toPath())) return null;
        }
        return candidate.getParentFile() == null || candidate.getParentFile().getParentFile() == null
                ? null : candidate;
    }

    private static boolean safePath(String path) {
        if (path.indexOf('\0') >= 0 || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0
                || path.indexOf('%') >= 0 || path.indexOf('"') >= 0 || path.indexOf('`') >= 0
                || path.indexOf('$') >= 0) return false;
        for (String part : path.replace('\\', '/').split("/"))
            if ("..".equals(part) || ".".equals(part)) return false;
        return true;
    }

    private static Token token(String command, int start) {
        while (start < command.length() && Character.isWhitespace(command.charAt(start))) start++;
        if (start == command.length()) return null;
        StringBuilder result = new StringBuilder();
        char quote = 0;
        for (int pos = start; pos < command.length(); pos++) {
            char ch = command.charAt(pos);
            if (quote == 0 && Character.isWhitespace(ch)) return new Token(result.toString(), pos);
            if (ch == '"' || ch == '\'') {
                if (quote == 0) quote = ch;
                else if (quote == ch) quote = 0;
                else result.append(ch);
            } else if (ch == '\\' && pos + 1 < command.length()
                    && (command.charAt(pos + 1) == '"' || command.charAt(pos + 1) == ' '
                    || command.charAt(pos + 1) == '\\')) {
                result.append(command.charAt(++pos));
            } else result.append(ch);
        }
        return quote != 0 ? null : new Token(result.toString(), command.length());
    }

    private static String unescapePath(String path) {
        // Desktop Exec has its own escaping in addition to argument quoting. Preserve
        // single Windows separators; Shortcut's icon-oriented unescape removes them.
        return path.replace("\\ ", " ").replaceAll("\\\\{2,}", "\\\\");
    }

    private static boolean alias(String name) {
        return Arrays.asList(ALIASES).contains(name.toLowerCase(Locale.ROOT));
    }

    private static boolean regular(File file) {
        return Files.isRegularFile(file.toPath(), NOFOLLOW);
    }

    private static void regularIfPresent(File file) throws IOException {
        if (Files.exists(file.toPath(), NOFOLLOW) && !regular(file))
            throw new IOException("Expected a regular file: " + file);
    }

    private static String targetHash(File target) throws IOException {
        return regular(target) ? digest(target) : null;
    }

    private static void expectTarget(File target, String expected) throws IOException {
        if (!expected.equals(targetHash(target))) throw new IOException("XInput DLL changed: " + target);
    }

    private static void expectFolder(File folder) throws IOException {
        if (!Files.isDirectory(folder.toPath(), NOFOLLOW) || !folder.equals(folder.getCanonicalFile()))
            throw new IOException("Game directory changed: " + folder);
    }

    private static File privateDirectory(File parent, String name) throws IOException {
        File directory = new File(parent, name);
        if (Files.exists(directory.toPath(), NOFOLLOW)) {
            if (!Files.isDirectory(directory.toPath(), NOFOLLOW))
                throw new IOException("Invalid private XInput directory: " + directory);
        } else {
            Files.createDirectory(directory.toPath());
            syncDirectory(parent);
        }
        return directory;
    }

    private static void copyAttributes(File source, File target) throws IOException {
        try {
            Files.setPosixFilePermissions(target.toPath(), Files.getPosixFilePermissions(source.toPath(), NOFOLLOW));
        } catch (UnsupportedOperationException ignored) { /* non-POSIX game storage */ }
        Files.setLastModifiedTime(target.toPath(), Files.getLastModifiedTime(source.toPath(), NOFOLLOW));
    }

    private static void syncDirectory(File directory) throws IOException {
        FileDescriptor descriptor = null;
        try {
            descriptor = Os.open(directory.getPath(), OsConstants.O_RDONLY, 0);
            Os.fsync(descriptor);
        } catch (ErrnoException e) {
            // Some external/FUSE filesystems support atomic rename but not directory fsync.
            if (e.errno != OsConstants.EINVAL && e.errno != OsConstants.EOPNOTSUPP)
                throw new IOException("Cannot sync XInput directory: " + directory, e);
        } finally {
            if (descriptor != null) {
                try { Os.close(descriptor); }
                catch (ErrnoException e) { throw new IOException("Cannot close XInput directory", e); }
            }
        }
    }

    private static byte[] readLimited(InputStream stream, int maximum) throws IOException {
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > maximum) throw new IOException("XInput metadata/asset is too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static String sha(String value) throws IOException {
        if (!value.matches("[0-9a-fA-F]{64}")) throw new IOException("Invalid XInput SHA-256");
        return value.toLowerCase(Locale.ROOT);
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static String digest(File file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream input = Files.newInputStream(file.toPath(), NOFOLLOW)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return hex(digest.digest());
    }

    private static String hash(byte[] bytes) {
        return hex(sha256().digest(bytes));
    }

    private static String hex(byte[] bytes) {
        char[] text = new char[bytes.length * 2];
        char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            text[i * 2] = alphabet[(bytes[i] & 255) >>> 4];
            text[i * 2 + 1] = alphabet[bytes[i] & 15];
        }
        return new String(text);
    }

    private static final class Entry {
        final String name, original;
        String installed, phase = "owned", previous, temp;
        boolean previousOwned;
        Entry(String name, String original, String installed) {
            this.name = name;
            this.original = original;
            this.installed = installed;
        }
    }

    private static final class Artifact {
        final byte[] bytes;
        final String sha256;
        Artifact(byte[] bytes, String sha256) { this.bytes = bytes; this.sha256 = sha256; }
    }

    private static final class Plan {
        final String name, before, original;
        final boolean ours;
        final File source;
        final Artifact payload;
        Plan(String name, String before, String original, boolean ours, File source, Artifact payload) {
            this.name = name;
            this.before = before;
            this.original = original;
            this.ours = ours;
            this.source = source;
            this.payload = payload;
        }
    }

    private static final class Token {
        final String text;
        final int end;
        Token(String text, int end) { this.text = text; this.end = end; }
    }

    private static final class RegisteredFolder {
        final File folder, state;
        RegisteredFolder(File folder, File state) { this.folder = folder; this.state = state; }
    }
}
