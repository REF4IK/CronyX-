package com.winlator.cmod.steam;

import com.winlator.cmod.core.SaveFileTransaction;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.HashMap;
import java.util.Map;

/** Waits only for the existing guest IPC. It never starts an Android Cloud transfer. */
public final class SteamCloudShutdown {
    private SteamCloudShutdown() {}

    public enum State { SKIPPED, CONFIRMED, TIMED_OUT, UNCONFIRMED, FAILED, INTERRUPTED }

    public static final class Result {
        public final State state;
        public final String report;
        public final Throwable failure;

        Result(State state, String report, Throwable failure) {
            this.state = state;
            this.report = report;
            this.failure = failure;
        }

        public boolean needsAttention() { return state != State.SKIPPED && state != State.CONFIRMED; }
    }

    public interface Clock {
        long now();
        void sleep(long millis) throws InterruptedException;
    }

    public static Result skipped() { return new Result(State.SKIPPED, "", null); }

    public static Result await(File drive, int appId, long timeoutMillis) {
        return await(drive, appId, timeoutMillis, new Clock() {
            @Override public long now() { return System.nanoTime() / 1000000; }
            @Override public void sleep(long millis) throws InterruptedException { Thread.sleep(millis); }
        });
    }

    public static Result await(File drive, int appId, long timeoutMillis, Clock clock) {
        if (appId <= 0) return skipped();
        File temporary = null;
        try {
            File base = drive.getCanonicalFile();
            long deadline = clock.now() + timeoutMillis;
            File ready = new File(base, "ludashi-steam-launcher-ready.txt");
            while (!Files.isRegularFile(ready.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                long remaining = deadline - clock.now();
                if (remaining <= 0) return unconfirmed(appId, State.TIMED_OUT, null);
                clock.sleep(Math.min(100, remaining));
            }
            temporary = Files.createTempFile(base.toPath(), ".steam-shutdown-", ".tmp").toFile();
            Files.write(temporary.toPath(), "shutdown".getBytes(StandardCharsets.UTF_8));
            SaveFileTransaction.publish(temporary, new File(base, "ludashi-launcher.shutdown"));
            File complete = new File(base, "ludashi-steam-shutdown-complete.txt");
            while (!Files.isRegularFile(complete.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                long remaining = deadline - clock.now();
                if (remaining <= 0) return unconfirmed(appId, State.TIMED_OUT, null);
                clock.sleep(Math.min(100, remaining));
            }
            String report = readReport(new File(base, "ludashi-steam-cloud-status.txt"));
            if (!confirmsExit(report, appId)) return unconfirmed(appId, State.UNCONFIRMED, null);
            return new Result(State.CONFIRMED, report + "\nsource=guest\n", null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unconfirmed(appId, State.INTERRUPTED, interrupted);
        } catch (Exception failure) {
            return unconfirmed(appId, State.FAILED, failure);
        } finally {
            if (temporary != null) temporary.delete();
        }
    }

    private static String readReport(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + read > 65536) throw new java.io.IOException("Guest Cloud report is too large");
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static boolean confirmsExit(String text, int appId) {
        try {
            Map<String, String> fields = new HashMap<>();
            for (String line : text.split("\\r?\\n")) {
                int equals = line.indexOf('=');
                if (equals > 0 && fields.put(line.substring(0, equals), line.substring(equals + 1).trim()) != null) return false;
            }
            return Integer.parseInt(fields.get("appid")) == appId && "exit".equals(fields.get("phase"))
                    && Integer.parseInt(fields.get("state")) == 2 && Integer.parseInt(fields.get("transfers")) >= 0;
        } catch (Exception invalid) { return false; }
    }

    private static Result unconfirmed(int appId, State state, Throwable failure) {
        return new Result(state, "appid=" + appId + "\nphase=exit\nstate=-1\ntransfers=0\nsource=guest\noutcome=" + state.name() + "\n", failure);
    }
}
