package com.winlator.cmod.xenvironment.components;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Launch-only quiescence check. This class has no Android dependency so its real logic is host-testable. */
final class WineProcessLaunchBarrier {
    static final int TERM = 15, KILL = 9;
    static final long GRACE_MS = 750, TIMEOUT_MS = 3000, POLL_MS = 40, QUIET_MS = 80;

    interface Proc {
        Map<Integer, Info> snapshot() throws IOException;
        Info read(int pid) throws IOException;
    }
    interface Clock {
        long now();
        void sleep(long millis) throws InterruptedException;
    }
    interface Signals { void send(int pid, int signal) throws IOException; }
    interface Owner { int uid(File directory) throws IOException; }

    static final class Info {
        final int pid, ppid;
        final long start;
        final char state;
        final String name;
        final boolean wine;

        Info(int pid, int ppid, long start, char state, String name, boolean wine) {
            this.pid = pid;
            this.ppid = ppid;
            this.start = start;
            this.state = state;
            this.name = name;
            this.wine = wine;
        }
        boolean live() { return state != 'Z' && state != 'X' && state != 'x'; }
        String key() { return pid + ":" + start; }
        boolean same(Info other) { return other != null && pid == other.pid && start == other.start; }
    }

    private static final class Target {
        final Info identity;
        long termAt = -1;
        boolean killed;
        Target(Info identity) { this.identity = identity; }
    }

    private final Proc proc;
    private final Clock clock;
    private final Signals signals;
    private final Object stateLock = new Object();
    private final Map<String, Target> known = new LinkedHashMap<>();
    private String uncertainCapture;
    private boolean previousGuest;

    WineProcessLaunchBarrier(Proc proc, Clock clock, Signals signals) {
        this.proc = proc;
        this.clock = clock;
        this.signals = signals;
    }

    Info launched(int pid) throws IOException {
        if (pid <= 0) return null;
        synchronized (stateLock) { previousGuest = true; }
        Map<Integer, Info> snapshot = proc.snapshot();
        synchronized (stateLock) {
            Info root = snapshot.get(pid);
            if (root != null) {
                known.put(root.key(), new Target(root));
            }
            discover(snapshot);
            return root;
        }
    }

    // A single census before the existing stop signals preserves children after reparenting.
    void capture() throws IOException {
        Map<Integer, Info> snapshot = proc.snapshot();
        synchronized (stateLock) { discover(snapshot); }
    }

    void captureFailed(IOException error) {
        synchronized (stateLock) { uncertainCapture = error.toString(); }
    }

    // Used by stop() too: never signal a recycled numeric PID from an old launcher field.
    void signalRoot(Info root, int signal) throws IOException {
        if (root != null) signalIfSame(root, signal);
    }

    void awaitStopped() throws IOException, InterruptedException {
        final long deadline = clock.now() + TIMEOUT_MS;
        long quietSince = -1;
        boolean hadTargets;
        synchronized (stateLock) { hadTargets = previousGuest || !known.isEmpty(); }
        for (;;) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Wine launch cancelled");
            Map<Integer, Info> snapshot = new LinkedHashMap<>(proc.snapshot());
            List<Target> previous;
            synchronized (stateLock) { previous = new ArrayList<>(known.values()); }
            // A hidden/unreadable known PID is not evidence of exit.
            for (Target target : previous) {
                if (!snapshot.containsKey(target.identity.pid)) {
                    Info current = proc.read(target.identity.pid);
                    if (current != null) snapshot.put(current.pid, current);
                }
            }
            List<Target> live = new ArrayList<>();
            synchronized (stateLock) {
                if (uncertainCapture != null) {
                    throw new IOException("Previous guest census failed; exit cannot be proved: " + uncertainCapture);
                }
                discover(snapshot);
                for (Target target : known.values()) {
                    Info current = snapshot.get(target.identity.pid);
                    if (target.identity.same(current) && current.live()) live.add(target);
                }
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Wine launch cancelled");
            long now = clock.now();
            if (live.isEmpty()) {
                if (!hadTargets || (quietSince >= 0 && now - quietSince >= QUIET_MS)) {
                    synchronized (stateLock) { known.clear(); previousGuest = false; }
                    return;
                }
                if (quietSince < 0) quietSince = now;
            } else {
                hadTargets = true;
                quietSince = -1;
                for (Target target : live) {
                    if (target.termAt < 0) {
                        signalIfSame(target.identity, TERM);
                        target.termAt = now;
                    } else if (!target.killed && now - target.termAt >= GRACE_MS) {
                        // Only a currently identified Wine process is eligible for escalation.
                        target.killed = signalIfSame(target.identity, KILL);
                    }
                }
            }
            if (now >= deadline) {
                StringBuilder remaining = new StringBuilder();
                for (Target target : live) {
                    if (remaining.length() > 0) remaining.append(", ");
                    remaining.append(target.identity.key()).append('(').append(target.identity.name).append(')');
                }
                throw new IOException("Previous Wine guest did not exit within " + TIMEOUT_MS
                        + " ms; launch cancelled before prefix/telemetry cleanup. Remaining: " + remaining);
            }
            clock.sleep(Math.min(POLL_MS, deadline - now));
        }
    }

    // Called under stateLock. Parent identity must still match in this census: PPID alone is insufficient.
    private void discover(Map<Integer, Info> snapshot) {
        for (Info info : snapshot.values()) {
            if (info.wine && info.live() && !known.containsKey(info.key())) known.put(info.key(), new Target(info));
        }
        boolean added;
        do {
            added = false;
            for (Info info : snapshot.values()) {
                if (!info.live() || known.containsKey(info.key())) continue;
                Info parent = snapshot.get(info.ppid);
                if (parent != null && parent.live() && info.start >= parent.start && known.containsKey(parent.key())) {
                    known.put(info.key(), new Target(info));
                    added = true;
                }
            }
        } while (added);
    }

    private boolean signalIfSame(Info identity, int signal) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Wine launch/stop interrupted");
        Info current = proc.read(identity.pid);
        if (!identity.same(current) || !current.live() || (signal == KILL && !current.wine)) return false;
        if (Thread.currentThread().isInterrupted()) throw new IOException("Wine launch/stop interrupted");
        // Recheck starttime immediately before kill(2); Java/Android provides no atomic pidfd signal API.
        signals.send(current.pid, signal);
        return true;
    }

    /** Same-app UID only. Unlike ProcessHelper's substring filter, foreign processes are never targets. */
    static final class ProcFs implements Proc {
        private final File directory;
        private final int uid, self;
        private final Owner owner;

        ProcFs(File directory, int uid, int self, Owner owner) {
            this.directory = directory;
            this.uid = uid;
            this.self = self;
            this.owner = owner;
        }

        @Override public Map<Integer, Info> snapshot() throws IOException {
            File[] entries = directory.listFiles();
            if (entries == null) throw new IOException("Cannot enumerate " + directory);
            Map<Integer, Info> result = new LinkedHashMap<>();
            for (File entry : entries) {
                if (!entry.getName().matches("[0-9]+")) continue;
                int pid;
                try { pid = Integer.parseInt(entry.getName()); }
                catch (NumberFormatException ignored) { continue; }
                Info info = read(pid, false);
                if (info != null) result.put(pid, info);
            }
            return result;
        }

        @Override public Info read(int pid) throws IOException { return read(pid, true); }

        private Info read(int pid, boolean required) throws IOException {
            if (pid <= 0 || pid == self) return null;
            File entry = new File(directory, Integer.toString(pid));
            try {
                String status;
                try { status = text(new File(entry, "status")); }
                catch (NoSuchFileException vanished) { return null; }
                catch (IOException denied) {
                    // Android hides other UIDs' /proc entries. An unreadable known/own PID is an error.
                    try {
                        if (!required && owner.uid(entry) != uid) return null;
                    } catch (IOException ownership) {
                        if (!required) return null;
                    }
                    throw new IOException("Cannot verify owner of PID " + pid, denied);
                }
                boolean owned = false, hasUid = false;
                for (String line : status.split("\n")) {
                    if (line.startsWith("Uid:")) {
                        String[] ids = line.substring(4).trim().split("\\s+");
                        if (ids.length < 2) throw new IOException("Incomplete UID for PID " + pid);
                        hasUid = true;
                        owned = Integer.parseInt(ids[1]) == uid;
                        break;
                    }
                }
                if (!hasUid) throw new IOException("Missing UID for PID " + pid);
                if (!owned) return null;
                Info before = parseStat(text(new File(entry, "stat")), false);
                String cmdline = before.live() ? text(new File(entry, "cmdline")) : "";
                Info after = parseStat(text(new File(entry, "stat")), false);
                if (!before.same(after)) return null;
                if (after.pid != pid) throw new IOException("Inconsistent /proc PID " + pid);
                boolean wine = wineName(after.name) || wineCommand(cmdline);
                return new Info(pid, after.ppid, after.start, after.state, after.name, wine);
            } catch (NoSuchFileException vanished) {
                return null;
            } catch (NumberFormatException malformed) {
                throw new IOException("Malformed /proc identity for PID " + pid, malformed);
            }
        }

        private static String text(File file) throws IOException {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        }
    }

    static Info parseStat(String stat, boolean wine) throws IOException {
        int open = stat.indexOf('('), close = stat.lastIndexOf(')');
        if (open <= 0 || close <= open) throw new IOException("Malformed /proc stat");
        String[] fields = stat.substring(close + 1).trim().split("\\s+");
        if (fields.length < 20 || fields[0].length() != 1) throw new IOException("Incomplete /proc stat");
        try {
            return new Info(Integer.parseInt(stat.substring(0, open).trim()), Integer.parseInt(fields[1]),
                    Long.parseLong(fields[19]), fields[0].charAt(0), stat.substring(open + 1, close), wine);
        } catch (NumberFormatException malformed) { throw new IOException("Malformed /proc stat identity", malformed); }
    }

    private static boolean wineName(String raw) {
        String normalized = raw.trim();
        if (normalized.length() >= 2 && normalized.startsWith("\"") && normalized.endsWith("\"")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        String name = new File(normalized.replace('\\', '/')).getName().toLowerCase(Locale.ENGLISH);
        return name.equals("wine") || name.equals("wine64") || name.equals("wineserver")
                || name.startsWith("wine-preload") || name.startsWith("wine64-preload")
                || name.endsWith(".exe") || name.endsWith(".exe.so");
    }

    private static boolean wineCommand(String cmdline) {
        String[] args = cmdline.split("\\x00");
        if (args.length == 0) return false;
        if (wineName(args[0])) return true;
        String loader = new File(args[0]).getName().toLowerCase(Locale.ENGLISH);
        if (!(loader.equals("box64") || loader.equals("box86") || loader.equals("proot")
                || loader.equals("libproot.so") || loader.startsWith("linker") || loader.startsWith("ld-linux")
                || loader.equals("fexinterpreter") || loader.equals("fexloader"))) return false;
        for (int i = 1; i < args.length; i++) if (wineName(args[i])) return true;
        return false;
    }
}
