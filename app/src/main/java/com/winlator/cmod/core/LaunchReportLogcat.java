package com.winlator.cmod.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Bounded snapshots of a single app PID; never asks for the device's full logcat. */
final class LaunchReportLogcat {
    private static final java.util.regex.Pattern EPOCH = java.util.regex.Pattern.compile(
            "^\\s*([0-9]{1,14}\\.[0-9]{1,9})\\s+([0-9]{1,10})\\s+[0-9]{1,10}\\s+[VDIWEFAS]\\s");
    private static final ScheduledExecutorService timeouts = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "report-io-timeout");
        thread.setDaemon(true);
        return thread;
    });

    static ScheduledFuture<?> closeAfter(InputStream input) {
        return timeouts.schedule(() -> { try { input.close(); } catch (Exception ignored) { } }, 2, TimeUnit.SECONDS);
    }

    static String capture(int pid, long since, long until) {
        if (pid <= 0) return "[app logcat unavailable: unknown PID]\n";
        java.lang.Process process = null;
        ScheduledFuture<?> timeout = null;
        try {
            process = new ProcessBuilder("logcat", "-d", "-b", "main,system,crash", "-t", "2000",
                    "-v", "epoch", "--pid=" + pid).redirectErrorStream(true).start();
            java.lang.Process running = process;
            timeout = timeouts.schedule(running::destroy, 2, TimeUnit.SECONDS);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            boolean capped;
            try (InputStream input = process.getInputStream()) {
                byte[] block = new byte[8192];
                int count;
                while (bytes.size() < 512 * 1024 && (count = input.read(block, 0, Math.min(block.length, 512 * 1024 - bytes.size()))) != -1)
                    bytes.write(block, 0, count);
                capped = bytes.size() == 512 * 1024;
            }
            return formatSnapshot(bytes.toString(StandardCharsets.UTF_8.name()), pid, since, until, capped, process.isAlive());
        } catch (Exception e) {
            return "[app logcat unavailable: " + e.getClass().getSimpleName() + "]\n";
        } finally {
            if (timeout != null) timeout.cancel(false);
            if (process != null) process.destroy();
        }
    }

    static String formatSnapshot(String raw, int pid, long since, long until, boolean capped, boolean stopped) {
        StringBuilder out = new StringBuilder("[app logcat snapshot; pid=" + pid + "; up to 2000 recent lines]\n");
        String[] lines = raw.split("\n", -1);
        int matched = 0;
        // Ignore a potentially incomplete final line when the byte limit was reached.
        for (int i = 0; i < lines.length - (capped ? 1 : 0); i++) {
            String line = lines[i];
            java.util.regex.Matcher header = EPOCH.matcher(line);
            if (!header.find()) continue;
            try {
                long timestamp = Math.round(Double.parseDouble(header.group(1)) * 1000);
                if (Integer.parseInt(header.group(2)) == pid && timestamp >= since && timestamp <= until) {
                    out.append(line).append('\n'); matched++;
                }
            } catch (NumberFormatException ignored) { }
        }
        if (matched == 0) out.append("[no retained app lines for this time interval]\n");
        if (capped) out.append("[app snapshot byte limit reached]\n");
        if (stopped) out.append("[app snapshot stopped at timeout or output limit]\n");
        return out.toString();
    }
}
