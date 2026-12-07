"""Host regression for the production launcher methods; no APK or native bridge.

python tools/test_cmod_launch.py --java-home "D:/path/to/jdk-17"

Extracts prepare/resolve/recover/interrupt/closed-check/stop verbatim and
compiles them with the real EnvVars. Installers/session are fault-injection
stubs: this tests their caller, not installer files or Android lifecycle wiring.
Real java.io.File covers host paths; a lexical POSIX File adapter additionally
covers Android/PRoot paths on Windows (not symlink/filesystem behavior).
Generated sources/classes stay under --work-dir or C:/Temp/opencode.
"""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/com/winlator/cmod"


def method(source, name):
    declaration = re.search(
        r"(?m)^    (?:(?:public|protected|private|static|final|synchronized)\s+)*"
        r"[\w<>?\[\].]+\s+" + re.escape(name) + r"\s*\(", source)
    if declaration is None:
        raise RuntimeError(f"Production method missing: {name}")
    opening = source.index("{", declaration.end())
    depth = 0
    # Comments and literals must not contribute braces to the method boundary.
    tokens = re.compile(r'//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|'
                        r"'(?:\\.|[^'\\])*'|[{}]")
    for token in tokens.finditer(source, opening):
        if token.group() == "{":
            depth += 1
        elif token.group() == "}":
            depth -= 1
            if depth == 0:
                return source[declaration.start():token.end()]
    raise RuntimeError(f"Unclosed production method: {name}")


HARNESS = r'''
import java.io.*;
import java.nio.file.*;
import java.util.*;
import com.winlator.cmod.core.EnvVars;

public final class LaunchHostHarness {
    static final List<String> calls = new ArrayList<>();
    static final Map<String, Throwable> faults = new HashMap<>();
    static final Set<String> interrupts = new HashSet<>();
    static final Set<String> closes = new HashSet<>();
    static GameRumbleSession closingSession;
    static boolean globalInstalled, localInstalled;
    static File work;
    static int passed;
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    static void eq(Object expected, Object actual) { check(Objects.equals(expected, actual), expected + " != " + actual); }
    interface Action { void run() throws Exception; }
    static void test(String name, Action action) throws Exception {
        calls.clear(); faults.clear(); interrupts.clear(); closes.clear(); closingSession = null;
        globalInstalled = localInstalled = false;
        Thread.interrupted();
        try { action.run(); passed++; System.out.println("PASS " + name); }
        finally { Thread.interrupted(); }
    }
    static Throwable failure(Action action) throws Exception {
        try { action.run(); } catch (IOException | RuntimeException | LinkageError error) { return error; }
        throw new AssertionError("Expected failure");
    }
    static void closeAt(String phase) {
        if (closes.remove(phase)) closingSession.close();
    }
    static void hit(String phase) throws IOException {
        calls.add(phase);
        if (phase.endsWith(":off")) check(!Thread.currentThread().isInterrupted(), "rollback inherited interrupt");
        if (interrupts.remove(phase)) Thread.currentThread().interrupt();
        closeAt(phase);
        Throwable error = faults.remove(phase);
        if (error instanceof IOException) throw (IOException)error;
        if (error instanceof RuntimeException) throw (RuntimeException)error;
        if (error instanceof LinkageError) throw (LinkageError)error;
    }
    static final class Container {}
    static final class Shortcut {}
    static final class Log { static void w(String tag, String text, Throwable error) {} }
    static final class ImageFs {
        File getRootDir() { return work; }
        File getTmpDir() { return new File(work, "usr/tmp"); }
        String getWinePath() { return new File(work, "wine").getPath(); }
    }
    static final class Environment {
        ImageFs getImageFs() { return new ImageFs(); }
        Object getContext() { return this; }
    }
    static final class GameInputBridgeInstaller {
        static void prepare(Object context, File prefix, boolean arm, File wine, EnvVars env, boolean on) throws IOException {
            eq(resolveGameInputPrefix(work, env.get("WINEPREFIX"), false), prefix);
            globalInstalled = on;
            hit("global:" + (on ? "on" : "off"));
            env.put("STAGED_BRIDGE", on);
        }
    }
    static final class GameLocalInputBridge {
        static void prepare(Object context, Container container, Shortcut shortcut, boolean on) throws IOException {
            localInstalled = on;
            hit("local:" + (on ? "on" : "off"));
        }
    }
    static final class GameRumbleSession {
        boolean enabled = true, prepared, closed;
        String error;
        boolean isEnabled() { return enabled; }
        boolean isClosed() { return closed; }
        void prepare(EnvVars env) throws IOException {
            closeAt("session:enter");
            if (closed) throw new IOException("Game input session is closed");
            prepared = true;
            env.put("CMOD_INPUT_FILE", "fresh-file");
            env.put("CMOD_INPUT_TOKEN", "fedcba9876543210");
            env.put("CMOD_INPUT_PORT", 41000);
            hit("session:prepare");
        }
        void prepare(EnvVars env, File directory, String guest) throws IOException { prepare(env); }
        void stopGuest() { prepared = false; calls.add("session:stop"); }
        void setPreparationError(String message) { error = message; stopGuest(); }
        void close() { closed = true; stopGuest(); }
    }
    final Environment environment = new Environment();
    final GameRumbleSession gameRumbleSession = new GameRumbleSession();
    int execCount;
    boolean isProotLaunch() { return false; }
    __PRODUCTION_METHODS__
    void guardedExec() { checkGameInputLaunch(); execCount++; }

    // Only java.io.File's lexical POSIX contract is adapted; resolver body is verbatim.
    static final class PosixResolver {
        static final class File {
            static final String separator = "/";
            final String path;
            File(String path) { this.path = path; }
            File(File parent, String child) { this(parent.path + "/" + child); }
            boolean isAbsolute() { return path.startsWith("/"); }
            String getCanonicalPath() throws IOException {
                if (!isAbsolute()) throw new IOException("Fixture must be absolute: " + path);
                Deque<String> parts = new ArrayDeque<>();
                for (String part : path.split("/+")) {
                    if (part.equals("..")) { if (!parts.isEmpty()) parts.removeLast(); }
                    else if (!part.isEmpty() && !part.equals(".")) parts.addLast(part);
                }
                return "/" + String.join("/", parts);
            }
            File getCanonicalFile() throws IOException { return new File(getCanonicalPath()); }
        }
        __PRODUCTION_RESOLVER__
    }
    static EnvVars env() {
        EnvVars env = new EnvVars();
        env.put("KEEP", "user value");
        for (String key : new String[]{"CMOD_INPUT_FILE", "CMOD_INPUT_TOKEN", "CMOD_INPUT_PORT"}) env.put(key, "stale");
        return env;
    }
    static void stopped(LaunchHostHarness launcher, EnvVars env) {
        check(!globalInstalled && !localInstalled && !launcher.gameRumbleSession.prepared, "partial prepared state");
        eq("user value", env.get("KEEP"));
        for (String key : new String[]{"CMOD_INPUT_FILE", "CMOD_INPUT_TOKEN", "CMOD_INPUT_PORT"}) check(!env.has(key), key);
        check(!env.has("STAGED_BRIDGE"), "failed environment was committed");
    }
    public static void main(String[] args) throws Exception {
        work = new File(args[0]).getCanonicalFile();
        String[][] paths = {
            {"default", null, "false", "/imagefs/home/xuser/.wine"},
            {"empty", "", "true", "/imagefs/home/xuser/.wine"},
            {"absolute", "/external/prefix", "false", "/external/prefix"},
            {"relative", "prefixes/../custom", "false", "/imagefs/custom"},
            {"PRoot absolute", "/home/other/.wine", "true", "/imagefs/home/other/.wine"},
            {"PRoot relative", "../other/.wine", "true", "/imagefs/home/other/.wine"},
            {"PRoot translated", "/imagefs/home/xuser/.wine", "true", "/imagefs/home/xuser/.wine"},
            {"PRoot sibling boundary", "/imagefs-other/.wine", "true", "/imagefs/imagefs-other/.wine"}
        };
        for (String[] path : paths) test("POSIX resolve " + path[0], () -> eq(path[3], PosixResolver.resolveGameInputPrefix(
                new PosixResolver.File("/imagefs"), path[1], Boolean.parseBoolean(path[2])).getCanonicalPath()));
        test("real File default/custom absolute/custom relative", () -> {
            eq(new File(work, "home/xuser/.wine").getCanonicalFile(), resolveGameInputPrefix(work, null, false));
            File custom = new File(work.getParentFile(), "custom prefix").getCanonicalFile();
            eq(custom, resolveGameInputPrefix(work, custom.getPath(), false));
            eq(new File(work, "custom").getCanonicalFile(), resolveGameInputPrefix(work, "prefixes/../custom", false));
            eq(custom, resolveGameInputPrefix(work, "../custom prefix", false));
        });
        test("success commits final prefix/environment", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env(); env.put("WINEPREFIX", "custom");
            launcher.prepareGameInput(env, false, null, null);
            eq(Arrays.asList("global:on", "local:on", "session:prepare"), calls);
            check(globalInstalled && localInstalled && launcher.gameRumbleSession.prepared, "not prepared");
            eq("fedcba9876543210", env.get("CMOD_INPUT_TOKEN")); eq("user value", env.get("KEEP"));
        });
        test("IOException restores both installers and falls back", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            faults.put("session:prepare", new IOException("map failed"));
            launcher.prepareGameInput(env, false, null, null);
            stopped(launcher, env); eq("map failed", launcher.gameRumbleSession.error);
            eq(Arrays.asList("global:on", "local:on", "session:prepare", "session:stop", "global:off", "local:off"), calls);
        });
        for (String phase : new String[]{"global:on", "local:on", "session:prepare"}) {
            for (boolean linkage : new boolean[]{false, true}) test((linkage ? "LinkageError " : "RuntimeException ") + phase, () -> {
                LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
                Throwable original = linkage ? new UnsatisfiedLinkError(phase) : new IllegalStateException(phase);
                faults.put(phase, original);
                eq(original, failure(() -> launcher.prepareGameInput(env, false, null, null)));
                stopped(launcher, env); check(calls.containsAll(Arrays.asList("global:off", "local:off")), "rollback missing");
            });
        }
        for (String phase : new String[]{"local:on", "session:prepare"}) test("cancellation " + phase, () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env(); interrupts.add(phase);
            check(failure(() -> launcher.prepareGameInput(env, false, null, null)) instanceof IllegalStateException, "cancellation lost");
            check(Thread.currentThread().isInterrupted(), "interrupt lost"); stopped(launcher, env);
            check(calls.containsAll(Arrays.asList("global:off", "local:off")), "rollback missing");
        });
        test("pre-cancelled launch makes no changes", () -> {
            Thread.currentThread().interrupt();
            failure(() -> new LaunchHostHarness().prepareGameInput(env(), false, null, null));
            check(calls.isEmpty() && Thread.currentThread().isInterrupted(), "pre-cancelled launch mutated state");
        });
        test("rollback failure aborts, preserves cause/suppressed/interrupt", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            IOException original = new IOException("prepare"); IOException recovery = new IOException("restore");
            faults.put("session:prepare", original); faults.put("local:off", recovery); interrupts.add("session:prepare");
            Throwable error = failure(() -> launcher.prepareGameInput(env, false, null, null));
            eq(recovery, error.getCause()); eq(original, recovery.getSuppressed()[0]);
            check(Thread.currentThread().isInterrupted(), "interrupt lost after failed rollback"); stopped(launcher, env);
        });
        for (int kind = 0; kind < 3; kind++) {
            final Throwable restore = kind == 0 ? new IOException("prefix restore")
                    : kind == 1 ? new IllegalStateException("prefix restore") : new UnsatisfiedLinkError("prefix restore");
            test("global restore " + restore.getClass().getSimpleName() + " still attempts local restore", () -> {
                LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
                IOException original = new IOException("session prepare");
                faults.put("session:prepare", original); faults.put("global:off", restore);
                interrupts.add("session:prepare");
                Throwable error = failure(() -> launcher.prepareGameInput(env, false, null, null));
                check(error instanceof IllegalStateException, "rollback failure did not abort");
                eq(restore, error.getCause()); eq(Arrays.asList(original), Arrays.asList(restore.getSuppressed()));
                check(calls.indexOf("global:off") >= 0 && calls.indexOf("local:off") > calls.indexOf("global:off"), "local restore skipped after global error");
                check(!localInstalled && !launcher.gameRumbleSession.prepared, "local/session cleanup skipped");
                check(!env.has("CMOD_INPUT_TOKEN") && !env.has("STAGED_BRIDGE"), "failed preparation committed");
                check(Thread.currentThread().isInterrupted(), "interrupt lost after prefix restore failure");
                eq(0, launcher.execCount);
            });
        }
        test("both restore failures retain secondary/original errors and interrupt", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            LinkageError original = new UnsatisfiedLinkError("session prepare");
            IOException global = new IOException("prefix restore");
            LinkageError local = new UnsatisfiedLinkError("local restore");
            faults.put("session:prepare", original); faults.put("global:off", global); faults.put("local:off", local);
            interrupts.add("session:prepare");
            Throwable error = failure(() -> launcher.prepareGameInput(env, false, null, null));
            check(error instanceof IllegalStateException, "double restore failure did not abort");
            eq(global, error.getCause()); eq(Arrays.asList(local, original), Arrays.asList(global.getSuppressed()));
            eq(1, Collections.frequency(calls, "global:off")); eq(1, Collections.frequency(calls, "local:off"));
            check(!launcher.gameRumbleSession.prepared && !env.has("CMOD_INPUT_TOKEN"), "session/token remained prepared");
            check(Thread.currentThread().isInterrupted(), "interrupt lost after double restore failure");
            eq(0, launcher.execCount);
        });
        test("post-prepare cancellation: shutdown retires session, next disabled launch restores DLLs", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            launcher.prepareGameInput(env, false, null, null);
            Thread.currentThread().interrupt();
            failure(launcher::guardedExec);
            eq(0, launcher.execCount);
            launcher.stopGameInput();
            check(!launcher.gameRumbleSession.prepared && globalInstalled && localInstalled, "unexpected staged state");
            check(Thread.interrupted(), "cancellation flag missing");
            launcher.gameRumbleSession.enabled = false;
            launcher.prepareGameInput(env, false, null, null);
            check(!globalInstalled && !localInstalled && !launcher.gameRumbleSession.prepared, "next launch did not restore");
            check(!env.has("CMOD_INPUT_TOKEN"), "old token survived");
        });
        test("closed before prepare changes neither installers nor environment", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            launcher.gameRumbleSession.close(); calls.clear();
            String originalEnv = env.toString();
            Throwable error = failure(() -> launcher.prepareGameInput(env, false, null, null));
            check(error instanceof IllegalStateException && error.getMessage().contains("activity closed"), "closed launch accepted");
            eq(originalEnv, env.toString());
            check(calls.isEmpty() && !globalInstalled && !localInstalled && !launcher.gameRumbleSession.prepared, "closed launch mutated state");
            check(!Thread.currentThread().isInterrupted(), "test must not rely on interrupt");
            failure(launcher::guardedExec); eq(0, launcher.execCount);
        });
        for (String phase : new String[]{"global:on", "session:prepare"}) test("closed during " + phase + " restores both and aborts", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            closingSession = launcher.gameRumbleSession; closes.add(phase);
            Throwable error = failure(() -> launcher.prepareGameInput(env, false, null, null));
            check(error instanceof IllegalStateException && error.getMessage().contains("activity closed"), "closed preparation continued");
            stopped(launcher, env);
            check(calls.containsAll(Arrays.asList("global:off", "local:off")), "rollback missing");
            eq(null, launcher.gameRumbleSession.error);
            if (phase.equals("global:on")) check(!calls.contains("session:prepare"), "prepared after closure");
            check(!Thread.currentThread().isInterrupted(), "test must not rely on interrupt");
            failure(launcher::guardedExec); eq(0, launcher.execCount);
        });
        test("close at session entry: IOException rollback cannot continue into exec", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            closingSession = launcher.gameRumbleSession; closes.add("session:enter");
            Throwable error = failure(() -> launcher.prepareGameInput(env, false, null, null));
            check(error instanceof IllegalStateException && error.getMessage().contains("activity closed"), "closed IOException fell back to launch");
            eq("Game input session is closed", launcher.gameRumbleSession.error);
            stopped(launcher, env);
            check(calls.containsAll(Arrays.asList("global:off", "local:off")), "rollback missing");
            check(!Thread.currentThread().isInterrupted(), "test must not rely on interrupt");
            failure(launcher::guardedExec); eq(0, launcher.execCount);
        });
        test("close between prepare and exec keeps shutdown/next launch consistent", () -> {
            LaunchHostHarness launcher = new LaunchHostHarness(); EnvVars env = env();
            launcher.prepareGameInput(env, false, null, null);
            launcher.gameRumbleSession.close();
            Throwable error = failure(launcher::guardedExec);
            check(error instanceof IllegalStateException && error.getMessage().contains("activity closed"), "exec after activity exit");
            eq(0, launcher.execCount); launcher.stopGameInput();
            check(globalInstalled && localInstalled && !launcher.gameRumbleSession.prepared, "inconsistent staged state");
            check(!Thread.currentThread().isInterrupted(), "test must not rely on interrupt");
            LaunchHostHarness next = new LaunchHostHarness(); next.gameRumbleSession.enabled = false;
            next.prepareGameInput(env, false, null, null);
            check(!globalInstalled && !localInstalled && !next.gameRumbleSession.prepared, "next activity did not restore");
            check(!env.has("CMOD_INPUT_TOKEN"), "old token survived");
            failure(launcher::guardedExec); eq(0, launcher.execCount);
        });
        System.out.println("OK (" + passed + " tests)");
    }
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, default=os.environ.get("JAVA_HOME"))
    parser.add_argument("--work-dir", type=Path, default=Path("C:/Temp/opencode") if os.name == "nt" else Path(tempfile.gettempdir()))
    args = parser.parse_args()
    suffix = ".exe" if os.name == "nt" else ""
    javac = str(args.java_home / "bin" / ("javac" + suffix)) if args.java_home else shutil.which("javac")
    java = str(args.java_home / "bin" / ("java" + suffix)) if args.java_home else shutil.which("java")
    if not javac or not java:
        parser.error("JDK is required; pass --java-home")
    source = (JAVA / "xenvironment/components/GuestProgramLauncherComponent.java").read_text(encoding="utf-8")
    names = ("checkGuestLaunchInterrupted", "checkGameInputLaunch", "prepareGameInput", "resolveGameInputPrefix", "recoverGameInput", "stopGameInput")
    harness = HARNESS.replace("__PRODUCTION_METHODS__", "\n".join(method(source, name) for name in names))
    harness = harness.replace("__PRODUCTION_RESOLVER__", method(source, "resolveGameInputPrefix"))
    for launcher in ("Guest", "Bionic", "Glibc"):
        path = JAVA / f"xenvironment/components/{launcher}ProgramLauncherComponent.java"
        body = method(source if launcher == "Guest" else path.read_text(encoding="utf-8"), "execGuestProgram")
        execs = list(re.finditer(r"\breturn\s+ProcessHelper\.exec\s*\(", body))
        if len(execs) != 1 or not body[:execs[0].start()].rstrip().endswith("checkGameInputLaunch();"):
            raise RuntimeError(f"Missing immediate closed-session/interrupt guard before {launcher} guest exec")
        print(f"PASS guarded exec placement: {launcher}", flush=True)
    args.work_dir.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="cmod-launch-", dir=args.work_dir))
    sources = {
        "LaunchHostHarness.java": harness,
        "com/winlator/cmod/BuildConfig.java": "package com.winlator.cmod; public final class BuildConfig { public static final boolean DEBUG = false; }",
        "androidx/annotation/NonNull.java": "package androidx.annotation; public @interface NonNull {}",
    }
    for name, text in sources.items():
        path = work / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
    print("Launcher SHA256:", hashlib.sha256(source.encode("utf-8")).hexdigest(), flush=True)
    print("Artifacts:", work, flush=True)
    subprocess.run([javac, "--release", "8", "-encoding", "UTF-8", "-d", str(work),
                    *(str(work / name) for name in sources), str(JAVA / "core/EnvVars.java")], check=True, timeout=60)
    subprocess.run([java, "-cp", str(work), "LaunchHostHarness", str(work / "imagefs")], check=True, timeout=30)


if __name__ == "__main__":
    main()
