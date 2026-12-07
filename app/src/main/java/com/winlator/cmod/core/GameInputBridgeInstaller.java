package com.winlator.cmod.core;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/**
 * Installs only prefix-local Windows input bridges. The caller must hold the guest launch lock,
 * prove that the previous Wine guest has stopped, and call this on a worker before the next exec.
 * This class does not stop Wine, change its distribution, or inspect game directories.
 *
 * Assets: cmod-input/manifest.json = {"version":1,"files":[{"path":"x64/xinput1_4.dll",
 * "sha256":"..."}, ...]}. All eight DLLs for x86, x64 and arm64x must be present.
 * Originals and the write-ahead journal live in prefix/cmod-input-backup. Keep that directory
 * when moving/exporting the prefix; backups are retained after a successful disable.
 */
public final class GameInputBridgeInstaller {
    private static final String OWNER = "cmod-input";
    private static final String ENV = "WINEDLLOVERRIDES";
    private static final String ABSENT = "absent";
    private static final String[] ARCHES = {"x86", "x64", "arm64x"};
    private static final String[] MODULES = {"xinput1_1", "xinput1_2", "xinput1_3", "xinput1_4",
            "xinput9_1_0", "xinputuap", "dinput8", "dinput"};
    private static final String[] ORIGINALS = {"dinput", "dinput8"};
    private static final String[] DIRECTORIES = {"system32", "syswow64"};
    private static final int MAX_DLL = 32 * 1024 * 1024;
    private static final int MAX_STATE = 256 * 1024;
    private static final int MAX_JOURNAL = 1024 * 1024;
    private static final byte[] BUILTIN = ascii("Wine builtin DLL\0");
    private static final byte[] PLACEHOLDER = ascii("Wine placeholder DLL");

    private GameInputBridgeInstaller() {}

    public static final class Result {
        public final boolean installed;
        public final String detail;

        private Result(boolean installed, String detail) {
            this.installed = installed;
            this.detail = detail;
        }
    }

    /**
     * No environment change is published unless the complete filesystem transaction succeeds.
     * An IOException must abort this launch. If rollback also fails, its exception is suppressed
     * and the recovery journal/undo images are retained for the next call, including disable.
     */
    public static synchronized Result prepare(Context context, File prefix, boolean arm64ec,
                                               File wineRoot, EnvVars envVars, boolean enabled)
            throws IOException {
        if (prefix == null || envVars == null) throw new IOException("Missing prefix or environment");
        checkInterrupted();
        File root = prefix.getCanonicalFile();
        if (!root.isDirectory()) {
            if (!enabled && Files.notExists(root.toPath(), LinkOption.NOFOLLOW_LINKS)
                    && Files.notExists(prefix.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return new Result(false, "Input bridges were not installed; Wine prefix does not exist");
            }
            throw new IOException("Wine prefix is missing or is not a directory: " + root);
        }
        File backup = new File(root, "cmod-input-backup");
        checkDirectory(root, backup, false);
        if (!enabled && !exists(backup)) return new Result(false, "Input bridges were not installed");
        if (enabled && context == null) throw new IOException("Missing asset context");
        ensureDirectory(root, backup);
        File lockFile = new File(backup, "installer.lock");
        if (exists(lockFile) && !regular(lockFile)) throw new IOException("Invalid installer lock");
        try (FileChannel channel = FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             FileLock ignored = acquireInstallerLock(channel)) {
            checkInterrupted();
            recover(root, backup);
            byte[] before = readOptional(new File(backup, "installed.properties"), MAX_STATE);
            State previous = State.parse(before);
            if (!enabled && previous.entries.isEmpty()) {
                return new Result(false, "Input bridges were not installed");
            }
            Plan plan = enabled
                    ? installPlan(context.getAssets(), root, backup, wineRoot, arm64ec, previous, envVars)
                    : restorePlan(root, backup, previous, envVars);
            byte[] after = plan.state.bytes();
            boolean clean = true;
            if (!plan.operations.isEmpty() || !Arrays.equals(before, after)) {
                clean = transact(root, backup, before, after, previous, plan);
            }
            if (plan.environment.isEmpty()) envVars.remove(ENV);
            else envVars.put(ENV, plan.environment);
            String detail = enabled ? "Installed 16 input bridges and 4 DirectInput delegates"
                    : "Input bridges disabled; restored " + plan.operations.size() + " files";
            if (plan.preserved > 0) detail += "; preserved " + plan.preserved + " externally changed files";
            if (!clean) detail += "; transaction committed, staging cleanup pending";
            return new Result(enabled, detail);
        } catch (java.nio.channels.OverlappingFileLockException error) {
            throw new IOException("Input bridge installer is already running", error);
        }
    }

    private static FileLock acquireInstallerLock(FileChannel channel) throws IOException {
        for (;;) {
            checkInterrupted();
            FileLock acquired = channel.tryLock();
            if (acquired != null) return acquired;
            try { Thread.sleep(25); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                InterruptedIOException failure = new InterruptedIOException("Input bridge file lock wait cancelled");
                failure.initCause(interrupted);
                throw failure;
            }
        }
    }

    private static Plan installPlan(AssetManager assets, File root, File backup, File wineRoot,
                                    boolean arm64ec, State previous, EnvVars env) throws IOException {
        // Verify the entire packaged set, including the unused 64-bit architecture, before planning
        // any replacements. A missing DLL or bad hash never produces a partial bridge suite.
        Map<String, byte[]> packaged = verifyAssets(assets);
        State next = previous.copy();
        next.active = true;
        Plan plan = new Plan(next);
        for (String directory : DIRECTORIES) {
            String arch = "syswow64".equals(directory) ? "x86" : arm64ec ? "arm64x" : "x64";
            targetDirectory(root, directory);
            for (String module : MODULES) {
                String path = relative(directory, module + ".dll");
                addInstall(plan, root, backup, path, Image.file(packaged.get(arch + "/" + module + ".dll")), previous);
            }
            for (String module : ORIGINALS) {
                byte[] delegate = originalDll(wineRoot, root, backup, directory, arch, module, previous);
                // Only this prefix-local delegate is modified. The Wine binary and restore backup
                // remain byte-identical. The alias must load as a native PE under its new basename.
                if (matches(delegate, 0x40, BUILTIN)) Arrays.fill(delegate, 0x40, 0x40 + BUILTIN.length, (byte) 0);
                String path = relative(directory, "cmod_" + module + "_original.dll");
                addInstall(plan, root, backup, path, Image.file(delegate), previous);
            }
        }
        Map<String, String> current = ownAssignments(env.get(ENV));
        for (String module : environmentModules()) {
            String value = current.get(module);
            // A reused EnvVars contains our previous n,b; do not save that as the user's baseline.
            if (!previous.environment.containsKey(module) || !"n,b".equals(normalizeOrder(value))) {
                next.environment.put(module, value);
            }
        }
        plan.environment = replaceAssignments(env.get(ENV), allNativeOverrides());
        return plan;
    }

    private static void addInstall(Plan plan, File root, File backup, String path, Image desired,
                                   State previous) throws IOException {
        File target = target(root, path);
        Image current = Image.read(target);
        Entry old = previous.entries.get(path);
        Entry entry;
        if (old == null) {
            if (path.contains("/cmod_") && !ABSENT.equals(current.identity)) {
                throw new IOException("Preserving an unowned DirectInput delegate: " + target);
            }
            entry = new Entry(path, current.identity, desired.identity);
            File original = backupFile(backup, path);
            if (exists(original)) throw new IOException("Unowned original backup: " + original);
            plan.newOriginals.put(path, current);
        } else {
            validateOriginal(backup, old);
            if (!current.identity.equals(old.installed) && !current.identity.equals(old.original)) {
                throw new IOException("Preserving externally changed input DLL: " + target);
            }
            entry = new Entry(path, old.original, desired.identity);
        }
        plan.state.entries.put(path, entry);
        plan.expectedTargets.put(path, desired.identity);
        if (!current.identity.equals(desired.identity)) plan.operations.add(new Operation(path, current, desired));
    }

    private static Plan restorePlan(File root, File backup, State previous, EnvVars env) throws IOException {
        State next = previous.copy();
        next.active = false;
        Plan plan = new Plan(next);
        // Validate all restore sources before changing the first target.
        for (Entry entry : previous.entries.values()) {
            File target = target(root, entry.path);
            Image current = Image.read(target);
            if (current.identity.equals(entry.original)) continue;
            if (!current.identity.equals(entry.installed)) {
                plan.preserved++;
                continue;
            }
            Image original = validateOriginal(backup, entry);
            plan.operations.add(new Operation(entry.path, current, original));
        }
        Map<String, String> replacements = new LinkedHashMap<>();
        Map<String, String> current = ownAssignments(env.get(ENV));
        for (String module : environmentModules()) {
            // Keep later user edits, including explicit disable (=) and a different load order.
            if (previous.environment.containsKey(module) && "n,b".equals(normalizeOrder(current.get(module)))) {
                replacements.put(module, previous.environment.get(module));
            }
        }
        plan.environment = replaceAssignments(env.get(ENV), replacements);
        return plan;
    }

    private static Map<String, byte[]> verifyAssets(AssetManager assets) throws IOException {
        Map<String, String> expected = new LinkedHashMap<>();
        try {
            JSONObject manifest = new JSONObject(new String(readAsset(assets, "manifest.json", MAX_STATE), java.nio.charset.StandardCharsets.UTF_8));
            if (manifest.getInt("version") != 1) throw new IOException("Unsupported input asset manifest version");
            JSONArray files = manifest.getJSONArray("files");
            if (files.length() != ARCHES.length * MODULES.length) throw new IOException("Incomplete input asset manifest");
            for (int i = 0; i < files.length(); i++) {
                JSONObject item = files.getJSONObject(i);
                String path = item.getString("path");
                String hash = item.getString("sha256").toLowerCase(Locale.ROOT);
                if (!assetPath(path) || !hash.matches("[0-9a-f]{64}") || expected.put(path, hash) != null) {
                    throw new IOException("Invalid or duplicate input asset: " + path);
                }
            }
        } catch (JSONException error) {
            throw new IOException("Invalid input asset manifest", error);
        }
        Map<String, byte[]> result = new LinkedHashMap<>();
        for (String arch : ARCHES) for (String module : MODULES) {
            checkInterrupted();
            String path = arch + "/" + module + ".dll";
            byte[] bytes = readAsset(assets, path, MAX_DLL);
            if (!sha256(bytes).equals(expected.get(path))) throw new IOException("Input asset SHA-256 mismatch: " + path);
            validatePe(bytes, arch);
            if (matches(bytes, 0x40, BUILTIN)) throw new IOException("Bridge must be a native Windows PE: " + path);
            result.put(path, bytes);
        }
        return result;
    }

    private static byte[] originalDll(File wineRoot, File root, File backup, String directory,
                                      String arch, String module, State previous) throws IOException {
        IOException rejected = null;
        if (wineRoot != null) {
            String sourceArch = "x86".equals(arch) ? "i386-windows"
                    : "arm64x".equals(arch) ? "aarch64-windows" : "x86_64-windows";
            File source = new File(wineRoot, "lib/wine/" + sourceArch + "/" + module + ".dll");
            try {
                byte[] bytes = readResolvedRegular(source);
                validateDelegate(bytes, arch);
                if (!matches(bytes, 0x40, BUILTIN)) throw new IOException("Wine delegate is not a real builtin PE: " + source);
                return bytes;
            } catch (IOException error) { rejected = error; }
        }
        String path = relative(directory, module + ".dll");
        Entry entry = previous.entries.get(path);
        try {
            byte[] bytes;
            if (entry == null) {
                bytes = readResolvedRegular(target(root, path));
            } else {
                Image original = validateOriginal(backup, entry);
                if (ABSENT.equals(original.identity)) throw new IOException("No original prefix DirectInput DLL");
                // A relative Wine symlink is interpreted relative to its original target directory,
                // not the different directory in which the restore backup is stored.
                if (original.link != null) {
                    Path link = new File(original.link).toPath();
                    File resolved = link.isAbsolute() ? link.toFile()
                            : target(root, path).getParentFile().toPath().resolve(link).toFile();
                    bytes = readResolvedRegular(resolved);
                } else bytes = original.bytes;
            }
            validateDelegate(bytes, arch);
            return bytes.clone();
        } catch (IOException error) {
            if (rejected != null) error.addSuppressed(rejected);
            throw new IOException("No usable " + arch + " " + module + " delegate", error);
        }
    }

    private static void validateDelegate(byte[] bytes, String arch) throws IOException {
        validatePe(bytes, arch);
        // A renamed PE that needs a basename-bound Unix companion is not a standalone delegate.
        if (contains(bytes, ascii("__wine_unix_call")) || contains(bytes, ascii("__wine_init_unix_call"))) {
            throw new IOException("DirectInput delegate requires a Wine Unix companion");
        }
        for (String module : ORIGINALS) {
            String alias = "cmod_" + module + "_original.dll";
            if (contains(bytes, ascii(alias))
                    || contains(bytes, alias.getBytes(java.nio.charset.StandardCharsets.UTF_16LE))) {
                throw new IOException("Refusing to use a bridge recursively as its own delegate");
            }
        }
    }

    private static void validatePe(byte[] bytes, String arch) throws IOException {
        if (bytes == null || bytes.length < 0x80 || bytes[0] != 'M' || bytes[1] != 'Z') throw new IOException("Not a Windows PE");
        long offset = u32(bytes, 0x3c);
        if (offset < 0x40 || offset > bytes.length - 24) throw new IOException("Invalid PE header");
        int pe = (int) offset;
        if (bytes[pe] != 'P' || bytes[pe + 1] != 'E' || bytes[pe + 2] != 0 || bytes[pe + 3] != 0) throw new IOException("Invalid PE signature");
        int machine = u16(bytes, pe + 4), sections = u16(bytes, pe + 6), optionalSize = u16(bytes, pe + 20);
        int optional = pe + 24;
        if (optionalSize < 112 || optionalSize > bytes.length - optional) throw new IOException("Invalid PE optional header");
        int magic = u16(bytes, optional);
        boolean compatible = "x86".equals(arch) ? machine == 0x014c && magic == 0x010b
                : "x64".equals(arch) ? machine == 0x8664 && magic == 0x020b
                : magic == 0x020b && (machine == 0xaa64 || machine == 0xa641 || machine == 0xa64e
                || machine == 0x8664 && hasChpeMetadata(bytes, optional, optionalSize));
        if (!compatible) throw new IOException("PE architecture does not match " + arch);
        int table = optional + optionalSize;
        if (sections < 1 || sections > 96 || sections > (bytes.length - table) / 40
                || u32(bytes, optional + 56) == 0 || matches(bytes, 0x40, PLACEHOLDER)
                || matches(bytes, 0x40, ascii("Wine fake DLL"))) throw new IOException("Incomplete or placeholder PE");
        boolean code = false;
        for (int i = 0; i < sections; i++) {
            int section = table + i * 40;
            long size = u32(bytes, section + 16), start = u32(bytes, section + 20);
            if (size > 0 && (start < table + sections * 40L || start > bytes.length || size > bytes.length - start)) {
                throw new IOException("Truncated PE section");
            }
            if (size > 0 && (u32(bytes, section + 36) & 0x20000020L) != 0) code = true;
        }
        if (!code) throw new IOException("PE contains no executable code");
    }

    private static boolean hasChpeMetadata(byte[] bytes, int optional, int optionalSize) {
        // ARM64X images may advertise AMD64 and carry their hybrid metadata in the load config.
        if (optionalSize < 112 + 11 * 8 || u32(bytes, optional + 108) <= 10) return false;
        long rva = u32(bytes, optional + 112 + 10 * 8), size = u32(bytes, optional + 116 + 10 * 8);
        int sections = u16(bytes, optional - 18), table = optional + optionalSize;
        if (size < 208 || sections > (bytes.length - table) / 40) return false;
        for (int i = 0; i < sections; i++) {
            int section = table + i * 40;
            long va = u32(bytes, section + 12), rawSize = u32(bytes, section + 16), raw = u32(bytes, section + 20);
            long delta = rva - va, at = raw + delta;
            if (delta >= 0 && delta <= rawSize - 208 && at >= 0 && at <= bytes.length - 208) {
                return u32(bytes, (int) at + 200) != 0 || u32(bytes, (int) at + 204) != 0;
            }
        }
        return false;
    }

    private static boolean transact(File root, File backup, byte[] before, byte[] after,
                                    State previous, Plan plan) throws IOException {
        Transaction transaction = new Transaction(UUID.randomUUID().toString(), before, after, plan.operations);
        File staging = transaction.directory(backup);
        boolean journaled = false, committed = false;
        try {
            ensureDirectory(root, new File(staging, "undo"));
            ensureDirectory(root, new File(staging, "next"));
            for (int i = 0; i < transaction.operations.size(); i++) {
                checkInterrupted();
                Operation operation = transaction.operations.get(i);
                writeImage(transaction.staged(backup, "undo", i), operation.before, ABSENT, root);
                writeImage(transaction.staged(backup, "next", i), operation.after, ABSENT, root);
                expect(transaction.staged(backup, "undo", i), operation.before.identity);
                expect(transaction.staged(backup, "next", i), operation.after.identity);
            }
            checkInterrupted();
            writeJournal(backup, transaction, root);
            journaled = true;
            for (Map.Entry<String, Image> item : plan.newOriginals.entrySet()) {
                checkInterrupted();
                writeImage(backupFile(backup, item.getKey()), item.getValue(), ABSENT, root);
            }
            if (plan.state.active) {
                for (Entry entry : plan.state.entries.values()) validateOriginal(backup, entry);
            }
            for (Operation operation : transaction.operations) {
                checkInterrupted();
                writeImage(target(root, operation.path), operation.after, operation.before.identity, root);
            }
            checkInterrupted();
            for (Operation operation : transaction.operations) {
                expect(target(root, operation.path), operation.after.identity);
            }
            for (Map.Entry<String, String> item : plan.expectedTargets.entrySet()) {
                expect(target(root, item.getKey()), item.getValue());
            }
            writeState(backup, after, identity(before), root);
            transaction.phase = "committed";
            writeJournal(backup, transaction, root);
            committed = true;
        } catch (IOException | RuntimeException error) {
            IOException failure = error instanceof IOException ? (IOException) error
                    : new IOException("Input bridge transaction failed", error);
            if (journaled && !committed) {
                transaction.phase = "pending";
                try { rollback(root, backup, transaction, previous, plan.state); }
                catch (IOException rollbackError) { failure.addSuppressed(rollbackError); }
            } else if (!journaled) {
                try { cleanup(backup, transaction, root); }
                catch (IOException cleanupError) { failure.addSuppressed(cleanupError); }
            }
            throw failure;
        }
        try { cleanup(backup, transaction, root); return true; }
        catch (IOException retained) { return false; }
    }

    private static void recover(File root, File backup) throws IOException {
        byte[] bytes = readOptional(new File(backup, "transaction.properties"), MAX_JOURNAL);
        if (bytes == null) return;
        Transaction transaction = Transaction.parse(bytes);
        if ("pending".equals(transaction.phase)) {
            rollback(root, backup, transaction, State.parse(transaction.before), State.parse(transaction.after));
        } else {
            byte[] expected = "committed".equals(transaction.phase) ? transaction.after : transaction.before;
            expect(new File(backup, "installed.properties"), identity(expected));
            cleanup(backup, transaction, root);
        }
    }

    private static void rollback(File root, File backup, Transaction transaction, State before, State after)
            throws IOException {
        File stateFile = new File(backup, "installed.properties");
        String stateIdentity = Image.read(stateFile).identity;
        if (!stateIdentity.equals(identity(transaction.before)) && !stateIdentity.equals(identity(transaction.after))) {
            throw new IOException("Recovery state was changed externally; journal retained");
        }
        // Read and verify every undo image before attempting recovery. Never guess missing backups.
        List<Image> undo = new ArrayList<>();
        for (int i = 0; i < transaction.operations.size(); i++) {
            Operation operation = transaction.operations.get(i);
            checkDirectory(root, transaction.staged(backup, "undo", i).getParentFile(), true);
            Image image = Image.read(transaction.staged(backup, "undo", i));
            if (!image.identity.equals(operation.before.identity)) throw new IOException("Invalid input bridge rollback image");
            undo.add(image);
        }
        IOException failure = null;
        for (int i = transaction.operations.size() - 1; i >= 0; i--) {
            Operation operation = transaction.operations.get(i);
            try {
                File target = target(root, operation.path);
                String current = Image.read(target).identity;
                if (!current.equals(operation.before.identity)) {
                    if (!current.equals(operation.after.identity)) throw new IOException("Preserving externally changed DLL during recovery: " + target);
                    writeImage(target, undo.get(i), current, root);
                }
            } catch (IOException error) { failure = combine(failure, error); }
        }
        if (failure != null) throw failure;
        for (Entry entry : after.entries.values()) if (!before.entries.containsKey(entry.path)) {
            File file = backupFile(backup, entry.path);
            if (exists(file)) writeImage(file, Image.absent(), entry.original, root);
        }
        writeState(backup, transaction.before, stateIdentity, root);
        transaction.phase = "rolledback";
        writeJournal(backup, transaction, root);
        cleanup(backup, transaction, root);
    }

    private static void writeJournal(File backup, Transaction transaction, File root) throws IOException {
        File file = new File(backup, "transaction.properties");
        String expected = Image.read(file).identity;
        if (!ABSENT.equals(expected)) {
            Transaction current = Transaction.parse(readRequired(file, MAX_JOURNAL));
            if (!current.id.equals(transaction.id)) throw new IOException("Another bridge transaction owns the journal");
        }
        writeImage(file, Image.file(transaction.bytes()), expected, root);
    }

    private static void writeState(File backup, byte[] bytes, String expected, File root) throws IOException {
        writeImage(new File(backup, "installed.properties"), bytes == null ? Image.absent() : Image.file(bytes), expected, root);
    }

    private static void cleanup(File backup, Transaction transaction, File root) throws IOException {
        for (int i = 0; i < transaction.operations.size(); i++) {
            Operation operation = transaction.operations.get(i);
            deleteStaged(transaction.staged(backup, "undo", i), operation.before.identity, root);
            deleteStaged(transaction.staged(backup, "next", i), operation.after.identity, root);
        }
        removeEmpty(new File(transaction.directory(backup), "undo"));
        removeEmpty(new File(transaction.directory(backup), "next"));
        removeEmpty(transaction.directory(backup));
        File journal = new File(backup, "transaction.properties");
        if (exists(journal)) {
            Transaction current = Transaction.parse(readRequired(journal, MAX_JOURNAL));
            if (!current.id.equals(transaction.id) || "pending".equals(current.phase)) {
                throw new IOException("Recovery journal still needed; retained");
            }
            writeImage(journal, Image.absent(), Image.read(journal).identity, root);
        }
    }

    private static void deleteStaged(File file, String expected, File root) throws IOException {
        if (exists(file)) writeImage(file, Image.absent(), expected, root);
    }

    private static void removeEmpty(File file) throws IOException {
        if (!exists(file)) return;
        if (Files.isSymbolicLink(file.toPath())) throw new IOException("Symlink in bridge staging directory");
        try { Files.delete(file.toPath()); }
        catch (DirectoryNotEmptyException retained) { /* Do not delete unknown files. */ }
    }

    private static final class Plan {
        final State state;
        final List<Operation> operations = new ArrayList<>();
        final Map<String, Image> newOriginals = new LinkedHashMap<>();
        final Map<String, String> expectedTargets = new LinkedHashMap<>();
        String environment;
        int preserved;
        Plan(State state) { this.state = state; }
    }

    private static final class Entry {
        final String path, original, installed;
        Entry(String path, String original, String installed) {
            this.path = path;
            this.original = original;
            this.installed = installed;
        }
    }

    private static final class State {
        final Map<String, Entry> entries = new LinkedHashMap<>();
        final Map<String, String> environment = new LinkedHashMap<>();
        boolean active;

        State copy() {
            State copy = new State();
            copy.entries.putAll(entries);
            copy.environment.putAll(environment);
            copy.active = active;
            return copy;
        }

        byte[] bytes() throws IOException {
            Properties properties = properties();
            properties.setProperty("active", String.valueOf(active));
            properties.setProperty("count", String.valueOf(entries.size()));
            int index = 0;
            for (Entry entry : entries.values()) {
                String key = "file." + index++ + ".";
                properties.setProperty(key + "path", entry.path);
                properties.setProperty(key + "original", entry.original);
                properties.setProperty(key + "installed", entry.installed);
            }
            for (Map.Entry<String, String> item : environment.entrySet()) {
                properties.setProperty("env." + item.getKey() + ".present", String.valueOf(item.getValue() != null));
                if (item.getValue() != null) properties.setProperty("env." + item.getKey() + ".value", item.getValue());
            }
            return serialize(properties);
        }

        static State parse(byte[] bytes) throws IOException {
            State state = new State();
            if (bytes == null) return state;
            Properties properties = parseProperties(bytes);
            state.active = booleanProperty(properties, "active");
            int count = count(properties, "count", 20);
            for (int i = 0; i < count; i++) {
                String key = "file." + i + ".", path = required(properties, key + "path");
                String original = required(properties, key + "original"), installed = required(properties, key + "installed");
                if (!targetPath(path) || !validIdentity(original) || !installed.matches("file:[0-9a-f]{64}")
                        || state.entries.put(path, new Entry(path, original, installed)) != null) throw new IOException("Invalid installed bridge record");
            }
            for (String module : environmentModules()) {
                if (properties.containsKey("env." + module + ".present")) {
                    state.environment.put(module, booleanProperty(properties, "env." + module + ".present")
                            ? required(properties, "env." + module + ".value") : null);
                }
            }
            return state;
        }
    }

    private static final class Operation {
        final String path;
        final Image before, after;
        Operation(String path, Image before, Image after) { this.path = path; this.before = before; this.after = after; }
    }

    private static final class Transaction {
        final String id;
        final byte[] before, after;
        final List<Operation> operations;
        String phase = "pending";

        Transaction(String id, byte[] before, byte[] after, List<Operation> operations) {
            this.id = id; this.before = before; this.after = after; this.operations = operations;
        }

        File directory(File backup) { return new File(backup, "transaction-" + id); }
        File staged(File backup, String kind, int index) { return new File(directory(backup), kind + "/" + index); }

        byte[] bytes() throws IOException {
            Properties properties = properties();
            properties.setProperty("id", id);
            properties.setProperty("phase", phase);
            properties.setProperty("before", encode(before));
            properties.setProperty("after", encode(after));
            properties.setProperty("count", String.valueOf(operations.size()));
            for (int i = 0; i < operations.size(); i++) {
                Operation operation = operations.get(i);
                String key = "op." + i + ".";
                properties.setProperty(key + "path", operation.path);
                properties.setProperty(key + "before", operation.before.identity);
                properties.setProperty(key + "after", operation.after.identity);
            }
            return serialize(properties);
        }

        static Transaction parse(byte[] bytes) throws IOException {
            Properties properties = parseProperties(bytes);
            String id = required(properties, "id"), phase = required(properties, "phase");
            if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                    || !("pending".equals(phase) || "committed".equals(phase) || "rolledback".equals(phase))) throw new IOException("Invalid bridge transaction");
            byte[] before = decode(required(properties, "before")), after = decode(required(properties, "after"));
            State.parse(before);
            if (after == null) throw new IOException("Missing transaction destination state");
            State.parse(after);
            List<Operation> operations = new ArrayList<>();
            List<String> paths = new ArrayList<>();
            int count = count(properties, "count", 20);
            for (int i = 0; i < count; i++) {
                String key = "op." + i + ".", path = required(properties, key + "path");
                String from = required(properties, key + "before"), to = required(properties, key + "after");
                if (!targetPath(path) || paths.contains(path) || !validIdentity(from) || !validIdentity(to)) throw new IOException("Invalid transaction operation");
                paths.add(path);
                operations.add(new Operation(path, new Image(null, null, from), new Image(null, null, to)));
            }
            Transaction transaction = new Transaction(id, before, after, operations);
            transaction.phase = phase;
            return transaction;
        }
    }

    private static final class Image {
        final byte[] bytes;
        final String link, identity;
        Image(byte[] bytes, String link, String identity) { this.bytes = bytes; this.link = link; this.identity = identity; }
        static Image file(byte[] bytes) throws IOException { return new Image(bytes, null, "file:" + sha256(bytes)); }
        static Image absent() { return new Image(null, null, ABSENT); }

        static Image read(File file) throws IOException {
            if (!exists(file)) return absent();
            BasicFileAttributes attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink()) {
                String link = Files.readSymbolicLink(file.toPath()).toString();
                return new Image(null, link, "link:" + link);
            }
            if (!attributes.isRegularFile()) throw new IOException("Expected a regular DLL or symlink: " + file);
            return file(readRequired(file, MAX_DLL));
        }
    }

    private static Image validateOriginal(File backup, Entry entry) throws IOException {
        if (ABSENT.equals(entry.original)) return Image.absent();
        Image image = Image.read(backupFile(backup, entry.path));
        if (!image.identity.equals(entry.original)) throw new IOException("Original DLL backup is missing or changed: " + entry.path);
        return image;
    }

    private static void writeImage(File file, Image image, String expected, File root) throws IOException {
        ensureDirectory(root, file.getParentFile());
        expect(file, expected);
        if (image.identity.equals(expected)) return;
        if (ABSENT.equals(image.identity)) {
            Files.delete(file.toPath());
            syncDirectory(file.getParentFile());
            return;
        }
        File temporary = new File(file.getParentFile(), ".cmod-input-" + UUID.randomUUID() + ".tmp");
        try {
            if (image.link != null) Files.createSymbolicLink(temporary.toPath(), new File(image.link).toPath());
            else {
                if (image.bytes == null || !image.identity.equals(identity(image.bytes))) throw new IOException("Missing staged image bytes");
                try (FileOutputStream output = new FileOutputStream(Files.createFile(temporary.toPath()).toFile())) {
                    output.write(image.bytes);
                    output.getFD().sync();
                }
            }
            expect(file, expected);
            // Temp and destination have the same parent. Refuse filesystems without atomic rename.
            try { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException error) { throw new IOException("Prefix filesystem lacks atomic DLL replacement", error); }
            syncDirectory(file.getParentFile());
        } finally { Files.deleteIfExists(temporary.toPath()); }
    }

    private static void expect(File file, String identity) throws IOException {
        if (!Image.read(file).identity.equals(identity)) throw new IOException("File changed during input bridge transaction: " + file);
    }

    private static File targetDirectory(File root, String directory) throws IOException {
        File result = new File(root, "drive_c/windows/" + directory);
        checkDirectory(root, result, true);
        return result;
    }

    private static File target(File root, String path) throws IOException {
        if (!targetPath(path)) throw new IOException("Invalid bridge target path");
        File file = new File(root, path);
        checkDirectory(root, file.getParentFile(), true);
        String[] names = file.getParentFile().list();
        if (names == null) throw new IOException("Cannot enumerate Wine system directory");
        for (String name : names) {
            if (!name.equals(file.getName()) && name.equalsIgnoreCase(file.getName())) {
                throw new IOException("Conflicting DLL filename case: " + new File(file.getParentFile(), name));
            }
        }
        return file;
    }

    private static File backupFile(File backup, String path) throws IOException {
        if (!targetPath(path)) throw new IOException("Invalid bridge backup path");
        File file = new File(backup, "originals/" + path.substring("drive_c/windows/".length()));
        checkDirectory(backup, file.getParentFile(), false);
        return file;
    }

    private static void checkDirectory(File root, File directory, boolean required) throws IOException {
        Path base = root.toPath().toAbsolutePath().normalize(), path = directory.toPath().toAbsolutePath().normalize();
        if (!path.startsWith(base)) throw new IOException("Bridge path escapes its prefix");
        Path current = base;
        if (Files.isSymbolicLink(current)) throw new IOException("Symlink in bridge directory: " + current);
        for (Path part : base.relativize(path)) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current) || Files.exists(current, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Unsafe bridge directory: " + current);
            }
        }
        if (required && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing Wine system directory: " + path);
    }

    private static void ensureDirectory(File root, File directory) throws IOException {
        checkDirectory(root, directory, false);
        boolean created = !exists(directory);
        Files.createDirectories(directory.toPath());
        checkDirectory(root, directory, true);
        if (created) {
            File current = directory;
            while (!current.equals(root)) {
                syncDirectory(current);
                current = current.getParentFile();
            }
            syncDirectory(root);
        }
    }

    private static void syncDirectory(File directory) {
        try (FileChannel channel = FileChannel.open(directory.toPath(), StandardOpenOption.READ)) { channel.force(true); }
        catch (IOException | UnsupportedOperationException ignored) { /* Some Android providers disallow opening directories. */ }
    }

    private static Map<String, String> ownAssignments(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String part : text.split(";", -1)) {
            int equals = part.indexOf('=');
            if (equals < 0) continue;
            for (String raw : part.substring(0, equals).split(",", -1)) {
                String module = ownModule(raw);
                if (module != null) values.put(module, part.substring(equals + 1).trim());
            }
        }
        return values;
    }

    private static String replaceAssignments(String text, Map<String, String> replacements) {
        if (replacements.isEmpty()) return text;
        List<String> parts = new ArrayList<>();
        for (String part : text.split(";", -1)) {
            int equals = part.indexOf('=');
            if (equals < 0) { parts.add(part); continue; }
            List<String> names = new ArrayList<>();
            boolean changed = false;
            for (String name : part.substring(0, equals).split(",", -1)) {
                String module = ownModule(name);
                if (module != null && replacements.containsKey(module)) changed = true;
                else names.add(name);
            }
            if (!changed) parts.add(part);
            else if (!names.isEmpty()) parts.add(String.join(",", names) + part.substring(equals));
        }
        for (Map.Entry<String, String> item : replacements.entrySet()) {
            if (item.getValue() != null) parts.add(item.getKey() + "=" + item.getValue());
        }
        while (!parts.isEmpty() && parts.get(0).isEmpty()) parts.remove(0);
        while (!parts.isEmpty() && parts.get(parts.size() - 1).isEmpty()) parts.remove(parts.size() - 1);
        return String.join(";", parts);
    }

    private static Map<String, String> allNativeOverrides() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String module : environmentModules()) values.put(module, "n,b");
        return values;
    }

    private static List<String> environmentModules() {
        List<String> names = new ArrayList<>(Arrays.asList(MODULES));
        for (String module : ORIGINALS) names.add("cmod_" + module + "_original");
        return names;
    }

    private static String ownModule(String raw) {
        String name = raw.trim().toLowerCase(Locale.ROOT);
        if (name.endsWith(".dll")) name = name.substring(0, name.length() - 4);
        return environmentModules().contains(name) ? name : null;
    }

    private static String normalizeOrder(String value) {
        if (value == null) return null;
        return value.toLowerCase(Locale.ROOT).replace(" ", "").replace("native", "n").replace("builtin", "b");
    }

    private static boolean targetPath(String path) {
        for (String directory : DIRECTORIES) {
            for (String module : MODULES) if (relative(directory, module + ".dll").equals(path)) return true;
            for (String module : ORIGINALS) if (relative(directory, "cmod_" + module + "_original.dll").equals(path)) return true;
        }
        return false;
    }

    private static boolean assetPath(String path) {
        for (String arch : ARCHES) for (String module : MODULES) if ((arch + "/" + module + ".dll").equals(path)) return true;
        return false;
    }

    private static String relative(String directory, String dll) { return "drive_c/windows/" + directory + "/" + dll; }
    private static boolean exists(File file) { return Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS); }
    private static boolean regular(File file) { return Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS); }

    private static byte[] readResolvedRegular(File file) throws IOException { return readRequired(file.getCanonicalFile(), MAX_DLL); }
    private static byte[] readOptional(File file, int limit) throws IOException { return exists(file) ? readRequired(file, limit) : null; }

    private static byte[] readRequired(File file, int limit) throws IOException {
        if (!regular(file)) throw new IOException("Missing regular bridge file: " + file);
        try (InputStream input = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)) { return read(input, limit); }
    }

    private static byte[] readAsset(AssetManager assets, String path, int limit) throws IOException {
        try (InputStream input = assets.open("cmod-input/" + path)) { return read(input, limit); }
    }

    private static byte[] read(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[32768];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > limit - output.size()) throw new IOException("Input bridge file exceeds its size limit");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static Properties properties() {
        Properties properties = new Properties();
        properties.setProperty("owner", OWNER);
        properties.setProperty("version", "1");
        return properties;
    }

    private static Properties parseProperties(byte[] bytes) throws IOException {
        Properties properties = new Properties();
        try { properties.load(new ByteArrayInputStream(bytes)); }
        catch (IllegalArgumentException error) { throw new IOException("Invalid input bridge journal", error); }
        if (!OWNER.equals(properties.getProperty("owner")) || !"1".equals(properties.getProperty("version"))) throw new IOException("Unknown input bridge journal owner or version");
        return properties;
    }

    private static byte[] serialize(Properties properties) throws IOException {
        // Stable ordering and no timestamp make repeated launches idempotent.
        List<String> keys = new ArrayList<>(properties.stringPropertyNames());
        Collections.sort(keys);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (String key : keys) {
            Properties line = new Properties();
            line.setProperty(key, properties.getProperty(key));
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            line.store(encoded, null);
            String text = new String(encoded.toByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1);
            int firstNewline = text.indexOf('\n');
            output.write(text.substring(firstNewline + 1).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        }
        return output.toByteArray();
    }

    private static String required(Properties properties, String key) throws IOException {
        String value = properties.getProperty(key);
        if (value == null) throw new IOException("Missing input bridge journal property: " + key);
        return value;
    }

    private static int count(Properties properties, String key, int limit) throws IOException {
        try {
            int count = Integer.parseInt(required(properties, key));
            if (count < 0 || count > limit) throw new NumberFormatException();
            return count;
        } catch (NumberFormatException error) { throw new IOException("Invalid input bridge record count", error); }
    }

    private static boolean booleanProperty(Properties properties, String key) throws IOException {
        String value = required(properties, key);
        if (!"true".equals(value) && !"false".equals(value)) throw new IOException("Invalid journal boolean: " + key);
        return "true".equals(value);
    }

    private static String encode(byte[] bytes) { return bytes == null ? "-" : Base64.getEncoder().encodeToString(bytes); }
    private static byte[] decode(String value) throws IOException {
        if ("-".equals(value)) return null;
        try {
            if (value.length() > MAX_STATE * 2) throw new IOException("Oversized embedded bridge state");
            byte[] bytes = Base64.getDecoder().decode(value);
            if (bytes.length > MAX_STATE) throw new IOException("Oversized embedded bridge state");
            return bytes;
        } catch (IllegalArgumentException error) { throw new IOException("Invalid embedded bridge state", error); }
    }

    private static boolean validIdentity(String identity) {
        return ABSENT.equals(identity) || identity.matches("file:[0-9a-f]{64}")
                || identity.startsWith("link:") && identity.length() > 5 && identity.length() < 8192 && identity.indexOf('\0') < 0;
    }

    private static String identity(byte[] bytes) throws IOException { return bytes == null ? ABSENT : "file:" + sha256(bytes); }
    private static String sha256(byte[] bytes) throws IOException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder text = new StringBuilder(64);
            for (byte value : hash) text.append(Character.forDigit((value >>> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
            return text.toString();
        } catch (NoSuchAlgorithmException error) { throw new IOException("SHA-256 unavailable", error); }
    }

    private static int u16(byte[] bytes, int offset) { return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8); }
    private static long u32(byte[] bytes, int offset) { return (u16(bytes, offset) | ((long) u16(bytes, offset + 2) << 16)) & 0xffffffffL; }
    private static byte[] ascii(String text) { return text.getBytes(java.nio.charset.StandardCharsets.US_ASCII); }
    private static boolean matches(byte[] bytes, int offset, byte[] value) {
        if (offset < 0 || offset > bytes.length - value.length) return false;
        for (int i = 0; i < value.length; i++) if (bytes[offset + i] != value[i]) return false;
        return true;
    }
    private static boolean contains(byte[] bytes, byte[] value) {
        for (int i = 0; i <= bytes.length - value.length; i++) if (matches(bytes, i, value)) return true;
        return false;
    }
    private static IOException combine(IOException first, IOException next) {
        if (first == null) return next;
        first.addSuppressed(next);
        return first;
    }
    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Input bridge preparation cancelled");
    }
}
