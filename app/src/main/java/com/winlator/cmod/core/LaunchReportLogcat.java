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

    static final class Result {
        final String text, failure;
        final long through;
        Result(String text, long through, String failure) {
            this.text = text; this.through = through; this.failure = failure;
        }
    }

    static Result capture(int pid, long since, long until) {
        if (pid <= 0) return new Result("", since - 1, "unknown PID");
        java.lang.Process process = null;
        ScheduledFuture<?> timeout = null;
        java.util.concurrent.atomic.AtomicBoolean timedOut = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            String start = String.format(java.util.Locale.ROOT, "%d.%03d", since / 1000, since % 1000);
            process = new ProcessBuilder("logcat", "-d", "-b", "main,system,crash", "-T", start,
                    "-v", "epoch", "--pid=" + pid).redirectErrorStream(true).start();
            java.lang.Process running = process;
            timeout = timeouts.schedule(() -> { timedOut.set(true); running.destroyForcibly(); }, 4, TimeUnit.SECONDS);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            int limit = 2 * 1024 * 1024;
            try (InputStream input = process.getInputStream()) {
                byte[] block = new byte[8192];
                int count;
                while (bytes.size() <= limit && (count = input.read(block, 0, Math.min(block.length, limit + 1 - bytes.size()))) != -1)
                    bytes.write(block, 0, count);
            }
            boolean capped = bytes.size() > limit;
            if (!capped && (!process.waitFor(1, TimeUnit.SECONDS) || timedOut.get())) return new Result("", since - 1, "timeout");
            if (!capped && process.exitValue() != 0) return new Result("", since - 1, "exit=" + process.exitValue());
            return parse(bytes.toString(StandardCharsets.UTF_8.name()), pid, since, until, capped);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return new Result("", since - 1, timedOut.get() ? "timeout" : e.getClass().getSimpleName());
        } finally {
            if (timeout != null) timeout.cancel(false);
            if (process != null) process.destroy();
        }
    }

    static long epochMillis(String epoch) {
        int dot = epoch.indexOf('.');
        long result = Long.parseLong(epoch.substring(0, dot)) * 1000;
        for (int i = dot + 1, scale = 100; i < epoch.length() && scale > 0; i++, scale /= 10)
            result += (epoch.charAt(i) - '0') * scale;
        return result;
    }

    static Result parse(String raw, int pid, long since, long until, boolean capped) {
        StringBuilder out = new StringBuilder();
        String[] lines = raw.split("\n", -1);
        long last = since;
        int boundary = 0;
        // Ignore a potentially incomplete final line when the byte limit was reached.
        for (int i = 0; i < lines.length - (capped ? 1 : 0); i++) {
            String line = lines[i];
            java.util.regex.Matcher header = EPOCH.matcher(line);
            if (!header.find()) continue;
            try {
                long timestamp = epochMillis(header.group(1));
                if (Integer.parseInt(header.group(2)) != pid || timestamp < since) continue;
                if (timestamp > until) { capped = false; break; }
                if (timestamp > last) { last = timestamp; boundary = out.length(); }
                out.append(line).append('\n');
            } catch (NumberFormatException ignored) { }
        }
        // Retry the entire boundary millisecond: several log entries may have the same timestamp.
        if (capped) return new Result(out.substring(0, boundary), last - 1, "byte limit");
        return new Result(out.toString(), until, null);
    }
}
