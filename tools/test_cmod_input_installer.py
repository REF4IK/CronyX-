"""Run the production input installer against real host files, without Gradle/APK.

    python tools/test_cmod_input_installer.py --java-home "D:/path/to/jdk-17"

Requires Python 3.9+ and JDK 17+. Downloads org.json 20240303 once, verifying a
pinned SHA-256. Sources, classes, prefixes, logs and results stay in a unique
directory under C:/Temp/opencode (or --work-dir). Nothing is cleaned recursively.
The installer and EnvVars are compiled directly from the repository, unmodified.
Synthetic PE files exercise installation, not Windows DLL execution or Wine.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request


JSON_URL = "https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar"
JSON_SHA256 = "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed"
REPO = Path(__file__).resolve().parents[1]

STUBS = {
    "android/content/Context.java": r"""
package android.content;
import android.content.res.AssetManager;
public final class Context {
    private final AssetManager assets;
    public Context(AssetManager assets) { this.assets = assets; }
    public AssetManager getAssets() { return assets; }
}
""",
    "android/content/res/AssetManager.java": r"""
package android.content.res;
import java.io.*;
import java.nio.file.*;
public final class AssetManager {
    private final Path root;
    public Runnable beforeOpen;
    public volatile int opens;
    public AssetManager(Path root) { this.root = root; }
    public InputStream open(String name) throws IOException {
        opens++;
        if (beforeOpen != null) beforeOpen.run();
        return Files.newInputStream(root.resolve(name));
    }
}
""",
    "androidx/annotation/NonNull.java": "package androidx.annotation; public @interface NonNull {}\n",
}

HARNESS = r"""
import android.content.Context;
import android.content.res.AssetManager;
import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.core.GameInputBridgeInstaller;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class InstallerHostHarness {
    static final String[] MODULES = {"xinput1_1", "xinput1_2", "xinput1_3", "xinput1_4",
        "xinput9_1_0", "xinputuap", "dinput8", "dinput"};
    static final String[] ARCHES = {"x86", "x64", "arm64x"};
    static final String[] DIRS = {"system32", "syswow64"};
    static final String ENV = "WINEDLLOVERRIDES";
    static final String INITIAL_ENV = "dxgi=n,b;XINPUT1_4.dll,d3d11=b;*xinput1_4=b;"
        + "C:\\game\\xinput1_4=n;dinput8=;lsteamclient=";
    static final byte[] BUILTIN = "Wine builtin DLL\0".getBytes(StandardCharsets.US_ASCII);
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final String FILTER = System.getProperty("cmod.installer.filter", "");
    static Path work;
    static int sequence, passed, failed, skipped;
    static final List<String> results = new ArrayList<>();
    interface Action { void run() throws Exception; }

    static void test(String name, Action action) {
        if (!FILTER.isEmpty() && !name.contains(FILTER)) return;
        try {
            action.run();
            passed++;
            results.add("PASS " + name);
            System.out.println("PASS " + name);
        } catch (Skip exception) {
            skipped++;
            results.add("SKIP " + name + ": " + exception.getMessage());
            System.out.println(results.get(results.size() - 1));
        } catch (Throwable exception) {
            failed++;
            results.add("FAIL " + name + ": " + exception);
            System.out.println(results.get(results.size() - 1));
            exception.printStackTrace(System.out);
        } finally { Thread.interrupted(); }
    }

    static final class Skip extends Exception { Skip(String reason) { super(reason); } }
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    static IOException expectIOException(Action action) throws Exception {
        try { action.run(); }
        catch (IOException expected) { return expected; }
        throw new AssertionError("Expected IOException");
    }
    static void equal(Object wanted, Object actual, String message) {
        check(Objects.equals(wanted, actual), message + " expected=" + wanted + " actual=" + actual);
    }
    static void bytes(byte[] wanted, Path actual, String message) throws IOException {
        check(Arrays.equals(wanted, Files.readAllBytes(actual)), message + ": " + actual);
    }
    static String hash(byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            text.append(String.format(Locale.ROOT, "%02x", value & 255));
        }
        return text.toString();
    }
    static void write(Path path, byte[] bytes) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, bytes);
    }
    static byte[] pe(String arch, int seed, boolean builtin) {
        byte[] bytes = new byte[1024];
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put(0, (byte)'M').put(1, (byte)'Z').putInt(0x3c, 0x80);
        b.putInt(0x80, 0x4550);
        boolean x86 = arch.equals("x86");
        int optionalSize = x86 ? 224 : 240, opt = 0x98, section = opt + optionalSize;
        b.putShort(0x84, (short)(x86 ? 0x14c : arch.equals("x64") ? 0x8664 : 0xaa64));
        b.putShort(0x86, (short)1).putShort(0x94, (short)optionalSize).putShort(0x96, (short)0x2102);
        b.putShort(opt, (short)(x86 ? 0x10b : 0x20b));
        b.putInt(opt + 4, 0x200).putInt(opt + 16, 0x1000).putInt(opt + 20, 0x1000);
        if (x86) b.putInt(opt + 28, 0x10000000);
        else b.putLong(opt + 24, 0x180000000L);
        b.putInt(opt + 32, 0x1000).putInt(opt + 36, 0x200);
        b.putShort(opt + 40, (short)6).putShort(opt + 48, (short)6);
        b.putInt(opt + 56, 0x2000).putInt(opt + 60, 0x200).putShort(opt + 68, (short)2);
        b.putInt(opt + (x86 ? 92 : 108), 16);
        System.arraycopy(".text".getBytes(StandardCharsets.US_ASCII), 0, bytes, section, 5);
        b.putInt(section + 8, 0x200).putInt(section + 12, 0x1000);
        b.putInt(section + 16, 0x200).putInt(section + 20, 0x200).putInt(section + 36, 0x60000020);
        // DllMain returns TRUE. These PE images are fixtures; the harness never executes them.
        if (arch.equals("arm64x")) { b.putInt(0x200, 0x52800020).putInt(0x204, 0xd65f03c0); }
        else {
            b.put(0x200, (byte)0xb8).putInt(0x201, 1).put(0x205, (byte)(x86 ? 0xc2 : 0xc3));
            if (x86) b.putShort(0x206, (short)12);
        }
        b.putInt(0x240, seed);
        if (builtin) System.arraycopy(BUILTIN, 0, bytes, 0x40, BUILTIN.length);
        return bytes;
    }

    static final class Fixture {
        final Path base, root, assets, wine, backup;
        final AssetManager manager;
        final Context context;
        final boolean arm;
        final EnvVars env = new EnvVars();
        final Map<String, byte[]> initial = new LinkedHashMap<>();
        int generation = 1;
        Fixture(boolean arm) throws Exception {
            this.arm = arm;
            base = work.resolve(String.format(Locale.ROOT, "%03d fixture with spaces", ++sequence));
            root = base.resolve("prefix"); assets = base.resolve("assets"); wine = base.resolve("wine");
            backup = root.resolve("cmod-input-backup");
            manager = new AssetManager(assets); context = new Context(manager);
            env.put(ENV, INITIAL_ENV); env.put("KEEP", "untouched value");
            generate(1);
            int seed = 100;
            for (String dir : DIRS) {
                Files.createDirectories(root.resolve("drive_c/windows/" + dir));
                String arch = dir.equals("syswow64") ? "x86" : arm ? "arm64x" : "x64";
                for (String name : MODULES) {
                    String relative = relative(dir, name + ".dll");
                    byte[] original = pe(arch, seed++, true);
                    initial.put(relative, original); write(root.resolve(relative), original);
                }
            }
        }
        void generate(int next) throws Exception {
            generation = next;
            JSONArray files = new JSONArray();
            int seed = next * 1000;
            for (String arch : ARCHES) {
                for (String name : MODULES) {
                    String path = arch + "/" + name + ".dll";
                    byte[] data = pe(arch, seed++, false);
                    write(assets.resolve("cmod-input/" + path), data);
                    files.put(new JSONObject().put("path", path).put("sha256", hash(data)));
                }
                String source = arch.equals("x86") ? "i386-windows"
                    : arch.equals("x64") ? "x86_64-windows" : "aarch64-windows";
                for (String name : new String[]{"dinput", "dinput8"}) {
                    write(wine.resolve("lib/wine/" + source + "/" + name + ".dll"), pe(arch, seed++, true));
                }
            }
            write(manifest(), new JSONObject().put("version", 1).put("files", files).toString().getBytes(StandardCharsets.UTF_8));
        }
        Path manifest() { return assets.resolve("cmod-input/manifest.json"); }
        JSONObject json() throws Exception { return new JSONObject(new String(Files.readAllBytes(manifest()), StandardCharsets.UTF_8)); }
        void manifest(JSONObject value) throws Exception { write(manifest(), value.toString().getBytes(StandardCharsets.UTF_8)); }
        GameInputBridgeInstaller.Result prepare(boolean enabled) throws IOException {
            return GameInputBridgeInstaller.prepare(context, root.toFile(), arm, wine.toFile(), env, enabled);
        }
        void installed() throws Exception {
            for (String dir : DIRS) {
                String arch = dir.equals("syswow64") ? "x86" : arm ? "arm64x" : "x64";
                for (String name : MODULES) {
                    bytes(Files.readAllBytes(assets.resolve("cmod-input/" + arch + "/" + name + ".dll")),
                        root.resolve(relative(dir, name + ".dll")), "bridge contents");
                }
                String source = arch.equals("x86") ? "i386-windows"
                    : arch.equals("x64") ? "x86_64-windows" : "aarch64-windows";
                for (String name : new String[]{"dinput", "dinput8"}) {
                    byte[] expected = Files.readAllBytes(wine.resolve("lib/wine/" + source + "/" + name + ".dll"));
                    Arrays.fill(expected, 0x40, 0x40 + BUILTIN.length, (byte)0);
                    bytes(expected, root.resolve(relative(dir, "cmod_" + name + "_original.dll")), "delegate contents");
                }
            }
            equal("true", properties(backup.resolve("installed.properties")).getProperty("active"), "active marker");
            cleanJournal(); originals();
            equal("untouched value", env.get("KEEP"), "unrelated environment");
        }
        void restored() throws Exception {
            for (Map.Entry<String, byte[]> entry : initial.entrySet()) bytes(entry.getValue(), root.resolve(entry.getKey()), "restored original");
            for (String dir : DIRS) for (String name : new String[]{"dinput", "dinput8"}) {
                check(!Files.exists(root.resolve(relative(dir, "cmod_" + name + "_original.dll")), LinkOption.NOFOLLOW_LINKS), "delegate must be absent");
            }
            cleanJournal();
        }
        void originals() throws Exception {
            for (Map.Entry<String, byte[]> entry : initial.entrySet()) {
                bytes(entry.getValue(), original(entry.getKey()), "first backup must never be reset");
            }
        }
        Path original(String path) { return backup.resolve("originals/" + path.substring("drive_c/windows/".length())); }
        void cleanJournal() throws Exception {
            check(!Files.exists(backup.resolve("transaction.properties")), "transaction journal was not retired");
            if (Files.isDirectory(backup)) try (java.util.stream.Stream<Path> stream = Files.walk(backup)) {
                check(!stream.anyMatch(p -> p.getFileName().toString().startsWith("transaction-")), "staging directory was not retired");
            }
        }
    }

    static String relative(String dir, String name) { return "drive_c/windows/" + dir + "/" + name; }
    static Map<String, String> targets(Fixture f) throws Exception {
        Map<String, String> map = new TreeMap<>();
        for (String dir : DIRS) {
            List<String> names = new ArrayList<>();
            for (String name : MODULES) names.add(name + ".dll");
            names.add("cmod_dinput_original.dll"); names.add("cmod_dinput8_original.dll");
            for (String name : names) {
                String path = relative(dir, name); Path file = f.root.resolve(path);
                map.put(path, Files.isSymbolicLink(file) ? "link:" + Files.readSymbolicLink(file)
                    : Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? hash(Files.readAllBytes(file)) : "absent");
            }
        }
        return map;
    }
    static Map<String, String> environment(EnvVars env) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String name : env) map.put(name, env.get(name));
        return map;
    }
    static Properties properties(Path path) throws Exception {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(path)) { p.load(in); }
        return p;
    }
    static void noReplacement(Fixture f, Action change, Action call) throws Exception {
        change.run();
        Map<String, String> before = targets(f), env = environment(f.env);
        byte[] state = Files.exists(f.backup.resolve("installed.properties"))
            ? Files.readAllBytes(f.backup.resolve("installed.properties")) : null;
        expectIOException(call);
        equal(before, targets(f), "failure must leave every target intact");
        equal(env, environment(f.env), "failure must leave complete environment intact");
        if (state != null) bytes(state, f.backup.resolve("installed.properties"), "failure changed installed state");
        else check(!Files.exists(f.backup.resolve("installed.properties")), "failed preflight created state");
        f.cleanJournal();
    }

    static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    static Object call(Class<?> type, String name, Class<?>[] signature, Object receiver, Object... args) throws Exception {
        Method method = type.getDeclaredMethod(name, signature); method.setAccessible(true);
        try { return method.invoke(receiver, args); }
        catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception) throw (Exception)cause;
            throw new AssertionError(cause);
        }
    }
    static Class<?> nested(String name) throws Exception {
        return Class.forName("com.winlator.cmod.core.GameInputBridgeInstaller$" + name);
    }
    static void image(Path target, Object image) throws Exception {
        String identity = (String)field(image, "identity");
        Files.createDirectories(target.getParent());
        Files.deleteIfExists(target);
        if (identity.equals("absent")) return;
        String link = (String)field(image, "link");
        if (link != null) Files.createSymbolicLink(target, Paths.get(link));
        else write(target, (byte[])field(image, "bytes"));
    }

    // Only construct a stopped/crashed transaction fixture. Recovery is exclusively public prepare().
    @SuppressWarnings("unchecked")
    static Path pending(Fixture f, boolean installing, int applied, boolean publishState, String phase) throws Exception {
        Files.createDirectories(f.backup);
        Path stateFile = f.backup.resolve("installed.properties");
        byte[] before = Files.exists(stateFile) ? Files.readAllBytes(stateFile) : null;
        Class<?> stateType = nested("State");
        Object previous = call(stateType, "parse", new Class<?>[]{byte[].class}, null, (Object)before);
        Object plan = installing
            ? call(GameInputBridgeInstaller.class, "installPlan",
                new Class<?>[]{AssetManager.class, File.class, File.class, File.class, boolean.class, stateType, EnvVars.class},
                null, f.manager, f.root.toFile(), f.backup.toFile(), f.wine.toFile(), f.arm, previous, f.env)
            : call(GameInputBridgeInstaller.class, "restorePlan",
                new Class<?>[]{File.class, File.class, stateType, EnvVars.class},
                null, f.root.toFile(), f.backup.toFile(), previous, f.env);
        Object next = field(plan, "state");
        byte[] after = (byte[])call(stateType, "bytes", new Class<?>[0], next);
        List<Object> ops = (List<Object>)field(plan, "operations");
        Class<?> transactionType = nested("Transaction");
        Constructor<?> ctor = transactionType.getDeclaredConstructor(String.class, byte[].class, byte[].class, List.class);
        ctor.setAccessible(true);
        String id = UUID.randomUUID().toString();
        Object transaction = ctor.newInstance(id, before, after, ops);
        Field phaseField = transactionType.getDeclaredField("phase"); phaseField.setAccessible(true); phaseField.set(transaction, phase);
        Path staging = f.backup.resolve("transaction-" + id);
        Files.createDirectories(staging.resolve("undo")); Files.createDirectories(staging.resolve("next"));
        for (int i = 0; i < ops.size(); i++) {
            image(staging.resolve("undo/" + i), field(ops.get(i), "before"));
            image(staging.resolve("next/" + i), field(ops.get(i), "after"));
        }
        if (!phase.equals("rolledback")) {
            for (Map.Entry<String, Object> entry : ((Map<String, Object>)field(plan, "newOriginals")).entrySet()) {
                image(f.original(entry.getKey()), entry.getValue());
            }
        }
        write(f.backup.resolve("transaction.properties"),
            (byte[])call(transactionType, "bytes", new Class<?>[0], transaction));
        for (int i = 0; i < Math.min(applied, ops.size()); i++) {
            Object operation = ops.get(i);
            image(f.root.resolve((String)field(operation, "path")), field(operation, "after"));
        }
        if (publishState) write(stateFile, after);
        return staging;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static OpenOption denyDelete() throws Exception {
        if (!WINDOWS) throw new Skip("NOSHARE_DELETE requires Windows real filesystem");
        Class<?> type = Class.forName("com.sun.nio.file.ExtendedOpenOption");
        return (OpenOption)Enum.valueOf((Class)type, "NOSHARE_DELETE");
    }

    static void lifecycle(boolean arm) throws Exception {
        Fixture f = new Fixture(arm);
        String label = arm ? "arm64ec" : "x86_64";
        test(label + " first install: all 20 files, original backups, env", () -> {
            check(f.prepare(true).installed, "not installed"); f.installed();
            String overrides = f.env.get(ENV);
            for (String name : MODULES) check(overrides.contains(name + "=n,b"), "missing exact override " + name);
            check(overrides.contains("dxgi=n,b") && overrides.contains("d3d11=b")
                && overrides.contains("*xinput1_4=b") && overrides.contains("C:\\game\\xinput1_4=n")
                && overrides.contains("lsteamclient="), "foreign overrides lost");
        });
        test(label + " repeat install: state, backups and timestamps idempotent", () -> {
            byte[] state = Files.readAllBytes(f.backup.resolve("installed.properties"));
            Map<String, String> before = targets(f);
            java.nio.file.attribute.FileTime time = Files.getLastModifiedTime(f.root.resolve(relative("system32", "dinput8.dll")));
            check(f.prepare(true).installed, "repeat not installed"); f.installed();
            bytes(state, f.backup.resolve("installed.properties"), "repeat state");
            equal(before, targets(f), "repeat contents");
            equal(time, Files.getLastModifiedTime(f.root.resolve(relative("system32", "dinput8.dll"))), "repeat rewrote target");
        });
        test(label + " disable: restore exact first originals + neutral env", () -> {
            check(!f.prepare(false).installed, "disable result"); f.restored(); f.originals();
            check(f.env.get(ENV).contains("xinput1_4=b") && f.env.get(ENV).contains("dinput8="), "original overrides not restored");
            check(!f.env.get(ENV).contains("cmod_dinput_original="), "delegate env leaked");
        });
        test(label + " repeat disable + re-enable keep original backups", () -> {
            byte[] state = Files.readAllBytes(f.backup.resolve("installed.properties"));
            Map<String, String> env = environment(f.env);
            f.prepare(false); f.restored(); f.originals();
            bytes(state, f.backup.resolve("installed.properties"), "repeat disable state");
            equal(env, environment(f.env), "repeat disable env");
            f.prepare(true); f.installed(); f.prepare(false); f.restored(); f.originals();
        });
    }

    static void badAssets() throws Exception {
        String[] variants = {"malformed JSON", "unsupported version", "missing record", "duplicate record",
            "path traversal", "bad SHA text", "asset hash mismatch", "unused arch hash mismatch",
            "missing asset", "wrong machine", "builtin bridge", "placeholder PE"};
        for (String variant : variants) test("preflight " + variant + " before any replacement", () -> {
            Fixture f = new Fixture(false);
            noReplacement(f, () -> {
                JSONObject manifest = f.json(); JSONArray files = manifest.getJSONArray("files");
                if (variant.equals("malformed JSON")) { write(f.manifest(), "{broken".getBytes(StandardCharsets.UTF_8)); return; }
                if (variant.equals("unsupported version")) manifest.put("version", 2);
                else if (variant.equals("missing record")) files.remove(23);
                else if (variant.equals("duplicate record")) files.put(23, files.getJSONObject(0));
                else if (variant.equals("path traversal")) files.getJSONObject(0).put("path", "../x64/dinput.dll");
                else if (variant.equals("bad SHA text")) files.getJSONObject(0).put("sha256", "wrong");
                else {
                    int index = variant.equals("unused arch hash mismatch") ? 23 : 15;
                    JSONObject item = files.getJSONObject(index);
                    Path asset = f.assets.resolve("cmod-input/" + item.getString("path"));
                    if (variant.equals("missing asset")) Files.delete(asset);
                    else {
                        byte[] data = Files.readAllBytes(asset);
                        if (variant.equals("wrong machine")) ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putShort(0x84, (short)0x14c);
                        else if (variant.equals("builtin bridge")) System.arraycopy(BUILTIN, 0, data, 0x40, BUILTIN.length);
                        else if (variant.equals("placeholder PE")) System.arraycopy("Wine placeholder DLL".getBytes(StandardCharsets.US_ASCII), 0, data, 0x40, 20);
                        else data[data.length - 1] ^= 17;
                        write(asset, data);
                        if (variant.equals("wrong machine") || variant.equals("builtin bridge") || variant.equals("placeholder PE")) item.put("sha256", hash(data));
                    }
                }
                f.manifest(manifest);
            }, () -> f.prepare(true));
        });
    }

    static void backupCases() throws Exception {
        for (String fault : new String[]{"missing", "corrupt"}) {
            Fixture f = new Fixture(false); f.prepare(true);
            String path = relative("syswow64", "dinput.dll");
            Path original = f.original(path);
            if (fault.equals("missing")) Files.delete(original);
            else write(original, "corrupted backup".getBytes(StandardCharsets.UTF_8));
            test(fault + " backup blocks re-install without target/env changes", () ->
                noReplacement(f, () -> {}, () -> f.prepare(true)));
            test(fault + " backup blocks disable before any target is restored", () ->
                noReplacement(f, () -> {}, () -> f.prepare(false)));
            test(fault + " backup repaired: disable recovers all originals", () -> {
                write(original, f.initial.get(path)); f.prepare(false); f.restored(); f.originals();
            });
        }
        test("orphan backup is preserved, initial install refused", () -> {
            Fixture f = new Fixture(false);
            Path orphan = f.original(relative("system32", "xinput1_1.dll"));
            byte[] foreign = "unowned backup".getBytes(StandardCharsets.UTF_8);
            noReplacement(f, () -> write(orphan, foreign), () -> f.prepare(true));
            bytes(foreign, orphan, "orphan backup was overwritten");
        });
        test("unowned cmod delegate is preserved, initial install refused", () -> {
            Fixture f = new Fixture(false); Path alias = f.root.resolve(relative("system32", "cmod_dinput_original.dll"));
            byte[] foreign = pe("x64", 778, false);
            noReplacement(f, () -> write(alias, foreign), () -> f.prepare(true));
            bytes(foreign, alias, "unowned delegate was overwritten");
        });
        test("external DLL edit survives disable and repeat disable; backup unchanged", () -> {
            Fixture f = new Fixture(false); f.prepare(true);
            String path = relative("system32", "xinput1_3.dll");
            byte[] foreign = pe("x64", 771, false); write(f.root.resolve(path), foreign);
            f.env.put(ENV, f.env.get(ENV) + ";xinput1_4=b;other=n");
            GameInputBridgeInstaller.Result result = f.prepare(false);
            check(!result.installed && result.detail.contains("preserved 1"), "external edit not reported");
            bytes(foreign, f.root.resolve(path), "external DLL changed");
            for (Map.Entry<String, byte[]> entry : f.initial.entrySet()) {
                if (!entry.getKey().equals(path)) bytes(entry.getValue(), f.root.resolve(entry.getKey()), "other original not restored");
            }
            check(f.env.get(ENV).contains("xinput1_4=b") && f.env.get(ENV).contains("other=n"), "later env edit lost");
            f.prepare(false); bytes(foreign, f.root.resolve(path), "repeat disable changed user DLL"); f.originals(); f.cleanJournal();
        });
        test("external DLL edit blocks enabled install without replacing any other file", () -> {
            Fixture f = new Fixture(false); f.prepare(true);
            noReplacement(f, () -> write(f.root.resolve(relative("syswow64", "xinput1_2.dll")), pe("x86", 999, false)), () -> f.prepare(true));
            f.originals();
        });
        test("version upgrade changes bridges/delegates but never resets original backup", () -> {
            Fixture f = new Fixture(false); f.prepare(true);
            String old = hash(Files.readAllBytes(f.root.resolve(relative("system32", "dinput8.dll"))));
            f.generate(2); f.prepare(true); f.installed();
            check(!old.equals(hash(Files.readAllBytes(f.root.resolve(relative("system32", "dinput8.dll"))))), "upgrade did not replace bridge");
            f.prepare(false); f.restored(); f.originals();
        });
        test("originally absent XInput stays absent after disable", () -> {
            Fixture f = new Fixture(false); String path = relative("system32", "xinput1_1.dll");
            Files.delete(f.root.resolve(path)); f.initial.remove(path);
            f.prepare(true); f.installed(); f.prepare(false); f.restored();
            check(!Files.exists(f.root.resolve(path)), "absent original was invented");
            check(!Files.exists(f.original(path)), "absent original got a backup file");
        });
        test("initially missing WINEDLLOVERRIDES key is removed on disable", () -> {
            Fixture f = new Fixture(false); f.env.remove(ENV); f.prepare(true); f.prepare(false); f.restored();
            check(!f.env.has(ENV), "empty injected environment key leaked");
            equal("untouched value", f.env.get("KEEP"), "foreign env key");
        });
    }

    static void lockedCopy(boolean update, int position) throws Exception {
        OpenOption deny = denyDelete();
        Fixture f = new Fixture(false);
        if (update) { f.prepare(true); f.generate(2); }
        List<String> paths = new ArrayList<>();
        for (String dir : DIRS) {
            for (String name : MODULES) paths.add(relative(dir, name + ".dll"));
            if (update) { paths.add(relative(dir, "cmod_dinput_original.dll")); paths.add(relative(dir, "cmod_dinput8_original.dll")); }
        }
        Path locked = f.root.resolve(paths.get(position));
        Map<String, String> before = targets(f), env = environment(f.env);
        byte[] state = update ? Files.readAllBytes(f.backup.resolve("installed.properties")) : null;
        IOException failure;
        try (FileChannel ignored = FileChannel.open(locked, StandardOpenOption.READ, deny)) {
            failure = expectIOException(() -> f.prepare(true));
        }
        equal(before, targets(f), "partial copy failure did not roll back all targets at position " + position);
        equal(env, environment(f.env), "failed transaction published environment");
        f.cleanJournal();
        check(failure.getSuppressed().length == 0, "rollback failed: " + Arrays.toString(failure.getSuppressed()));
        check(failure.getMessage().contains(locked.getFileName().toString()), "failure was not the locked target: " + failure);
        if (update) { f.originals(); bytes(state, f.backup.resolve("installed.properties"), "failed upgrade changed installed manifest"); }
        else check(!Files.exists(f.backup.resolve("installed.properties")), "first failure retained installed state");
        f.prepare(true); f.installed(); f.prepare(false); f.restored(); f.originals();
    }

    static void recoveryCases() throws Exception {
        for (boolean arm : new boolean[]{false, true}) {
            for (int applied : new int[]{0, 7, 20}) {
                final int count = applied;
                test((arm ? "arm64ec" : "x86_64") + " pending first install after " + count + " replacements -> public disable", () -> {
                    Fixture f = new Fixture(arm); Map<String, String> env = environment(f.env);
                    pending(f, true, count, count == 20, "pending");
                    check(!f.prepare(false).installed, "recovery disable result"); f.restored();
                    equal(env, environment(f.env), "recovery touched never-published env");
                    check(!Files.exists(f.backup.resolve("installed.properties")), "first recovery did not restore absent state");
                    f.prepare(true); f.installed(); f.prepare(false); f.restored(); f.originals();
                });
            }
        }
        test("pending upgrade rolls back, then disable restores first originals", () -> {
            Fixture f = new Fixture(false); f.prepare(true); f.generate(2);
            pending(f, true, 13, false, "pending"); f.prepare(false); f.restored(); f.originals();
        });
        test("pending install rolls back before next enabled launch", () -> {
            Fixture f = new Fixture(false); pending(f, true, 12, false, "pending");
            f.prepare(true); f.installed(); f.prepare(false); f.restored(); f.originals();
        });
        test("pending disable rolls back before next enabled launch", () -> {
            Fixture f = new Fixture(false); f.prepare(true);
            pending(f, false, 11, false, "pending"); f.prepare(true); f.installed();
            f.prepare(false); f.restored(); f.originals();
        });
        test("committed journal tolerates partially cleaned undo snapshots", () -> {
            Fixture f = new Fixture(false); Path staging = pending(f, true, 20, true, "committed");
            Files.deleteIfExists(staging.resolve("undo/0")); Files.deleteIfExists(staging.resolve("next/1"));
            f.prepare(false); f.restored(); f.originals();
        });
        test("rolled-back journal cleanup is idempotent", () -> {
            Fixture f = new Fixture(false); f.prepare(true); f.generate(2);
            Path staging = pending(f, true, 0, false, "rolledback"); Files.deleteIfExists(staging.resolve("undo/0"));
            f.prepare(true); f.installed(); f.prepare(false); f.restored(); f.originals();
        });
        test("damaged recovery undo blocks all replacement; repair permits public recovery", () -> {
            Fixture f = new Fixture(false); Path staging = pending(f, true, 8, false, "pending");
            Path undo = staging.resolve("undo/2"); byte[] good = Files.readAllBytes(undo);
            write(undo, "corrupt undo".getBytes(StandardCharsets.UTF_8));
            Map<String, String> before = targets(f), env = environment(f.env);
            expectIOException(() -> f.prepare(false)); equal(before, targets(f), "damaged undo changed targets");
            equal(env, environment(f.env), "damaged undo changed env");
            check(Files.exists(f.backup.resolve("transaction.properties")), "damaged undo lost journal");
            write(undo, good); f.prepare(false); f.restored();
        });
        test("external edit during pending transaction is preserved; journal retained for repair", () -> {
            Fixture f = new Fixture(false); pending(f, true, 10, false, "pending");
            Path target = f.root.resolve(relative("system32", "xinput1_2.dll"));
            byte[] managed = Files.readAllBytes(target), foreign = pe("x64", 555, false);
            write(target, foreign); expectIOException(() -> f.prepare(false));
            bytes(foreign, target, "recovery overwrote a user edit");
            check(Files.exists(f.backup.resolve("transaction.properties")), "conflicted recovery lost journal");
            write(target, managed); f.prepare(false); f.restored();
        });
    }

    static void interruptionCases() throws Exception {
        test("pre-interrupted public prepare makes no filesystem/env change", () -> {
            Fixture f = new Fixture(false); Map<String, String> before = targets(f), env = environment(f.env);
            Thread.currentThread().interrupt();
            try { expectIOException(() -> f.prepare(true)); check(Thread.currentThread().isInterrupted(), "interrupt lost"); }
            finally { Thread.interrupted(); }
            equal(before, targets(f), "pre-interrupted targets"); equal(env, environment(f.env), "pre-interrupted env");
            check(!Files.exists(f.backup), "pre-interrupted created backup directory");
        });
        test("interrupt during real asset read leaves every original untouched", () -> {
            Fixture f = new Fixture(false); Map<String, String> before = targets(f), env = environment(f.env);
            f.manager.beforeOpen = () -> { if (f.manager.opens == 10) Thread.currentThread().interrupt(); };
            try { expectIOException(() -> f.prepare(true)); check(Thread.currentThread().isInterrupted(), "asset interrupt lost"); }
            finally { Thread.interrupted(); f.manager.beforeOpen = null; }
            equal(before, targets(f), "asset interruption changed DLLs"); equal(env, environment(f.env), "asset interruption changed env"); f.cleanJournal();
            f.prepare(false); f.restored();
        });
        test("clear interrupted launch -> public disable recovers pending original prefix", () -> {
            Fixture f = new Fixture(false); pending(f, true, 14, false, "pending");
            Map<String, String> before = targets(f);
            Thread.currentThread().interrupt();
            try { expectIOException(() -> f.prepare(false)); }
            finally { Thread.interrupted(); }
            equal(before, targets(f), "interrupted recovery touched DLLs");
            f.prepare(false); f.restored();
        });
    }

    static void missingPrefixCases() throws Exception {
        test("missing prefix disable: no directory creation or environment mutation", () -> {
            Fixture f = new Fixture(false); Path missing = f.base.resolve("not created prefix");
            Map<String, String> env = environment(f.env);
            GameInputBridgeInstaller.Result result = GameInputBridgeInstaller.prepare(
                f.context, missing.toFile(), false, f.wine.toFile(), f.env, false);
            check(!result.installed, "missing prefix reported installed");
            check(!Files.exists(missing, LinkOption.NOFOLLOW_LINKS), "disable created the missing prefix");
            equal(env, environment(f.env), "missing prefix disable changed env");
            equal(0, f.manager.opens, "missing prefix disable read assets");
        });
        test("missing prefix enable failure -> disable succeeds for original Wine launch", () -> {
            Fixture f = new Fixture(false); Path missing = f.base.resolve("Wine creates this prefix");
            Map<String, String> env = environment(f.env);
            expectIOException(() -> GameInputBridgeInstaller.prepare(
                f.context, missing.toFile(), false, f.wine.toFile(), f.env, true));
            check(!GameInputBridgeInstaller.prepare(
                f.context, missing.toFile(), false, f.wine.toFile(), f.env, false).installed, "fallback disable result");
            check(!Files.exists(missing, LinkOption.NOFOLLOW_LINKS), "fallback created the prefix");
            equal(env, environment(f.env), "fallback changed env");
            equal(0, f.manager.opens, "missing prefix fallback read assets");
        });
        test("existing prefix path is a file: disable throws without touching file or env", () -> {
            Fixture f = new Fixture(false); Path file = f.base.resolve("prefix is a file");
            byte[] data = "user file".getBytes(StandardCharsets.UTF_8); write(file, data);
            Map<String, String> env = environment(f.env);
            expectIOException(() -> GameInputBridgeInstaller.prepare(
                f.context, file.toFile(), false, f.wine.toFile(), f.env, false));
            bytes(data, file, "non-directory prefix was changed");
            equal(env, environment(f.env), "non-directory prefix changed env");
        });
    }

    static void sameProcessLock() throws Exception {
        Fixture f = new Fixture(false); Files.createDirectories(f.backup);
        Path lock = f.backup.resolve("installer.lock");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            noReplacement(f, () -> {}, () -> f.prepare(true));
        }
        f.prepare(true); f.installed();
    }
    static Process lockChild(Fixture f) throws Exception {
        Files.createDirectories(f.backup);
        String java = Paths.get(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java").toString();
        Process child = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
            InstallerHostHarness.class.getName(), "hold-lock", f.backup.toString()).inheritIO().start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(f.backup.resolve("ready"))) {
            if (!child.isAlive()) throw new AssertionError("file-lock child exited " + child.exitValue());
            if (System.nanoTime() > deadline) { child.destroyForcibly(); throw new AssertionError("file-lock child timeout"); }
            Thread.sleep(10);
        }
        return child;
    }
    static void crossProcessLock(boolean interrupt) throws Exception {
        Fixture f = new Fixture(false); Process child = lockChild(f);
        AtomicReference<Throwable> error = new AtomicReference<>(); AtomicBoolean complete = new AtomicBoolean();
        CountDownLatch start = new CountDownLatch(1);
        Thread thread = new Thread(() -> {
            start.countDown();
            try { f.prepare(true); complete.set(true); }
            catch (Throwable exception) { error.set(exception); }
        }, "installer-file-lock-worker");
        try {
            thread.start(); check(start.await(2, TimeUnit.SECONDS), "lock worker did not start");
            Thread.sleep(150);
            check(thread.isAlive() && !complete.get() && f.manager.opens == 0, "prepare bypassed the external file lock");
            if (interrupt) {
                long interruptAt = System.nanoTime();
                thread.interrupt(); thread.join(3000);
                check(System.nanoTime() - interruptAt < TimeUnit.SECONDS.toNanos(4), "interrupt blocked until external lock timeout");
                check(!thread.isAlive() && error.get() instanceof IOException, "interrupt did not abort file-lock wait: " + error.get());
                check(!Files.exists(f.backup.resolve("installed.properties")), "interrupted lock wait changed state"); f.restored();
            }
        } finally {
            write(f.backup.resolve("release"), new byte[]{1});
            if (!child.waitFor(5, TimeUnit.SECONDS)) {
                child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS);
                throw new AssertionError("lock subprocess ignored explicit release");
            }
            equal(0, child.exitValue(), "lock subprocess must exit after explicit parent release, not its own timeout");
        }
        thread.join(10000); check(!thread.isAlive(), "lock worker remained alive");
        if (!interrupt) { check(error.get() == null && complete.get(), "serialized install failed: " + error.get()); f.installed(); }
    }

    static void symlinkCases() throws Exception {
        Path destination = work.resolve("symlink capability target"); write(destination, new byte[]{1});
        Path probe = work.resolve("symlink capability probe");
        boolean available;
        String reason = "";
        try { Files.createSymbolicLink(probe, destination.getFileName()); available = Files.isSymbolicLink(probe); }
        catch (IOException | UnsupportedOperationException | SecurityException exception) { available = false; reason = exception.toString(); }
        final boolean canLink = available; final String why = reason;
        test("symlink original is restored as the same relative link; Wine source untouched", () -> {
            if (!canLink) throw new Skip("real symlink creation unavailable: " + why);
            Fixture f = new Fixture(false); String path = relative("system32", "xinput1_4.dll");
            Path target = f.root.resolve(path), outside = f.base.resolve("original target.dll");
            byte[] original = f.initial.get(path); write(outside, original); Files.delete(target);
            Path raw = target.getParent().relativize(outside); Files.createSymbolicLink(target, raw);
            f.prepare(true); f.prepare(false);
            check(Files.isSymbolicLink(target), "original symlink became a regular file"); equal(raw, Files.readSymbolicLink(target), "relative symlink changed");
            bytes(original, outside, "installer wrote through original symlink"); f.cleanJournal();
        });
        test("symlink system directory is refused without changing outside files", () -> {
            if (!canLink) throw new Skip("real symlink creation unavailable: " + why);
            Fixture f = new Fixture(false); Path dir = f.root.resolve("drive_c/windows/system32"), moved = f.base.resolve("outside system32");
            Files.move(dir, moved); Files.createSymbolicLink(dir, moved);
            Map<String, String> before = targets(f); expectIOException(() -> f.prepare(true)); equal(before, targets(f), "symlink directory changed outside files");
        });
        test("broken original symlink is backed up/restored without following it", () -> {
            if (!canLink) throw new Skip("real symlink creation unavailable: " + why);
            Fixture f = new Fixture(false); Path target = f.root.resolve(relative("system32", "xinput1_2.dll"));
            Files.delete(target); Path raw = Paths.get("missing-original.dll"); Files.createSymbolicLink(target, raw);
            f.prepare(true); f.prepare(false); check(Files.isSymbolicLink(target), "broken original symlink lost"); equal(raw, Files.readSymbolicLink(target), "broken symlink text changed"); f.cleanJournal();
        });
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("hold-lock")) {
            Path backup = Paths.get(args[1]);
            try (FileChannel channel = FileChannel.open(backup.resolve("installer.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                write(backup.resolve("ready"), new byte[]{1});
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (!Files.exists(backup.resolve("release"))) {
                    if (System.nanoTime() > deadline) throw new IOException("parent did not release test lock");
                    Thread.sleep(10);
                }
            }
            return;
        }
        work = Paths.get(args[0]).toAbsolutePath(); Files.createDirectories(work);
        System.out.println("HOST=" + System.getProperty("os.name") + "; JAVA=" + System.getProperty("java.version")
            + "; FS=" + Files.getFileStore(work).type() + "; WORK=" + work);
        lifecycle(false); lifecycle(true); badAssets(); backupCases();
        for (int i = 0; i < 16; i++) { final int position = i;
            test("Windows locked target first-install position " + i + " -> complete rollback + retry", () -> lockedCopy(false, position)); }
        for (int i = 0; i < 20; i++) { final int position = i;
            test("Windows locked target upgrade position " + i + " -> complete rollback + retry", () -> lockedCopy(true, position)); }
        recoveryCases(); interruptionCases(); missingPrefixCases();
        test("same-process real file lock is enforced", InstallerHostHarness::sameProcessLock);
        test("cross-process real file lock serializes public prepare", () -> crossProcessLock(false));
        test("interrupt while waiting for external file lock aborts prepare", () -> crossProcessLock(true));
        symlinkCases();
        JSONObject report = new JSONObject().put("passed", passed).put("failed", failed).put("skipped", skipped)
            .put("os", System.getProperty("os.name")).put("filesystem", Files.getFileStore(work).type())
            .put("cases", new JSONArray(results));
        write(work.resolve("results.json"), report.toString(2).getBytes(StandardCharsets.UTF_8));
        System.out.println("RESULT passed=" + passed + " failed=" + failed + " skipped=" + skipped);
        if (failed > 0) System.exit(1);
    }
}
"""


def find_jdk(explicit):
    executable = "javac.exe" if os.name == "nt" else "javac"
    candidates = [Path(explicit)] if explicit else []
    if not explicit:
        if os.environ.get("JAVA_HOME"):
            candidates.append(Path(os.environ["JAVA_HOME"]))
        candidates.extend((REPO / "jdk-17.0.2", REPO.parent / "sdkkkk" / "jdk-17.0.2"))
        if shutil.which("javac"):
            candidates.append(Path(shutil.which("javac")).resolve().parents[1])
    for candidate in candidates:
        if (candidate / "bin" / executable).is_file():
            return candidate.resolve()
    raise RuntimeError("JDK not found; pass --java-home pointing to JDK 17+")


def pinned_json(cache):
    cache.mkdir(parents=True, exist_ok=True)
    jar = cache / "json-20240303.jar"
    data = jar.read_bytes() if jar.is_file() else urllib.request.urlopen(JSON_URL, timeout=30).read()
    actual = hashlib.sha256(data).hexdigest()
    if actual != JSON_SHA256:
        raise RuntimeError(f"org.json SHA-256 mismatch: {actual}; expected {JSON_SHA256}")
    if not jar.is_file():
        temporary = cache / f"json-20240303.{os.getpid()}.partial"
        temporary.write_bytes(data)
        temporary.replace(jar)
    return jar


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", help="JDK 17+ directory")
    parser.add_argument("--work-dir", type=Path, help="Parent for a unique run directory; kept after run")
    parser.add_argument("--timeout", type=int, default=900, help="Java suite deadline in seconds")
    parser.add_argument("--filter", default="", help="Run only case names containing this text")
    args = parser.parse_args()
    jdk = find_jdk(args.java_home)
    cache_root = Path("C:/Temp/opencode") if os.name == "nt" else Path(tempfile.gettempdir()) / "opencode"
    cache = cache_root / "cmod-input-installer-cache"
    jar = pinned_json(cache)
    parent = args.work_dir or cache_root / "cmod-input-installer-tests"
    parent.mkdir(parents=True, exist_ok=True)
    run = Path(tempfile.mkdtemp(prefix=time.strftime("run-%Y%m%d-%H%M%S-"), dir=str(parent)))
    src, classes, cases = run / "src", run / "classes", run / "cases"
    classes.mkdir()
    for relative, text in {**STUBS, "InstallerHostHarness.java": HARNESS}.items():
        target = src / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    production = [REPO / "app/src/main/java/com/winlator/cmod/core" / name
                  for name in ("GameInputBridgeInstaller.java", "EnvVars.java")]
    source_hashes = {str(path.relative_to(REPO)): hashlib.sha256(path.read_bytes()).hexdigest()
                     for path in production}
    (run / "sources.json").write_text(json.dumps(source_hashes, indent=2), encoding="utf-8")
    extension = ".exe" if os.name == "nt" else ""
    javac = [str(jdk / "bin" / f"javac{extension}"), "--release", "8", "-encoding", "UTF-8",
             "-proc:none", "-cp", str(jar), "-d", str(classes)]
    javac.extend(str(path) for path in production)
    javac.extend(str(path) for path in src.rglob("*.java"))
    print(f"Run directory: {run}", flush=True)
    print(f"org.json SHA256: {JSON_SHA256}", flush=True)
    compiled = subprocess.run(javac, text=True, capture_output=True, timeout=60)
    (run / "javac.log").write_text(compiled.stdout + compiled.stderr, encoding="utf-8")
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr, end="")
        return compiled.returncode
    print("javac: PASS (real production Installer + EnvVars, minimal Android stubs)", flush=True)
    command = [str(jdk / "bin" / f"java{extension}"), "-ea", f"-Dcmod.installer.filter={args.filter}",
               "-cp", os.pathsep.join((str(classes), str(jar))),
               "InstallerHostHarness", str(cases)]
    executed = subprocess.Popen(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    timed_out = threading.Event()

    def stop_test():
        timed_out.set()
        executed.kill()

    deadline = threading.Timer(args.timeout, stop_test)
    deadline.daemon = True
    deadline.start()
    try:
        with (run / "host.log").open("w", encoding="utf-8") as log:
            for line in executed.stdout:
                log.write(line)
                log.flush()
                print(line, end="", flush=True)
        returncode = executed.wait()
    finally:
        deadline.cancel()
        executed.stdout.close()
    if timed_out.is_set():
        raise RuntimeError(f"Java suite exceeded {args.timeout}s; partial output: {run / 'host.log'}")
    print(f"Report: {cases / 'results.json'}", flush=True)
    for path in production:
        if hashlib.sha256(path.read_bytes()).hexdigest() != source_hashes[str(path.relative_to(REPO))]:
            raise RuntimeError(f"Production source changed during run; rerun tests: {path}")
    return returncode


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        sys.exit(2)
