package com.winlator.cmod.core;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Android's process exit evidence is attached only to the matching, unfinished debug session. */
final class LaunchReportExitReasons {
    static void recover(Context context, LaunchReportStore store, long before) throws java.io.IOException {
        JsonObject snapshot = store.snapshot();
        if (snapshot.has("endedAt") || snapshot.has("androidExit")) return;
        JsonObject fields = snapshot.getAsJsonObject("fields");
        if (!fields.has("app.pid") || !fields.has("app.processName")) return;
        int pid;
        try { pid = Integer.parseInt(fields.get("app.pid").getAsString()); }
        catch (NumberFormatException e) { return; }
        if (Build.VERSION.SDK_INT < 30) return;
        Api30.recover(context, store, snapshot, pid, before);
    }

    static boolean matches(int wantedPid, String wantedName, long started, long before,
                           int actualPid, String actualName, long timestamp) {
        return wantedPid > 0 && wantedPid == actualPid && wantedName.equals(actualName)
                && timestamp >= started && timestamp <= before;
    }

    private static final class Api30 {
        static void recover(Context context, LaunchReportStore store, JsonObject snapshot, int pid, long before) throws java.io.IOException {
            try {
                ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                if (manager == null) return;
                String name = snapshot.getAsJsonObject("fields").get("app.processName").getAsString();
                long started = snapshot.get("startedAt").getAsLong();
                List<ApplicationExitInfo> records = manager.getHistoricalProcessExitReasons(context.getPackageName(), pid, 16);
                if (records == null) return;
                for (ApplicationExitInfo record : records) {
                    if (!matches(pid, name, started, before, record.getPid(), record.getProcessName(), record.getTimestamp())) continue;
                    JsonObject info = new JsonObject();
                    info.addProperty("pid", record.getPid());
                    info.addProperty("processName", record.getProcessName());
                    info.addProperty("timestamp", record.getTimestamp());
                    info.addProperty("reason", reason(record.getReason()));
                    info.addProperty("reasonCode", record.getReason());
                    info.addProperty("status", record.getStatus());
                    info.addProperty("description", record.getDescription());
                    info.addProperty("pssKiB", record.getPss());
                    info.addProperty("rssKiB", record.getRss());
                    String trace = trace(record);
                    info.addProperty("trace", trace.startsWith("[") ? trace.trim() : "exit-trace.txt");
                    store.systemExit(info, trace);
                    long since = snapshot.has("logcatThrough") ? snapshot.get("logcatThrough").getAsLong() + 1 : started;
                    long until = record.getTimestamp();
                    for (int page = 0; page < 4 && since <= until; page++) {
                        LaunchReportLogcat.Result result = LaunchReportLogcat.capture(pid, since, until);
                        store.commitLogcat(result, until, page > 0);
                        if (result.through < since) break;
                        since = result.through + 1;
                    }
                    store.checkpoint();
                    return;
                }
            } catch (SecurityException | IllegalArgumentException e) {
                // The unconfirmed interruption remains unknown; never substitute another process's exit.
                store.update(java.util.Collections.singletonMap("androidExit.availability", e.getClass().getSimpleName()));
            }
        }

        private static String trace(ApplicationExitInfo record) {
            boolean nativeCrash = record.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE;
            if (!nativeCrash && record.getReason() != ApplicationExitInfo.REASON_ANR) return "[no trace requested for this exit reason]\n";
            if (nativeCrash && Build.VERSION.SDK_INT < 31) return "[native traces require Android 12 / API 31]\n";
            int limit = nativeCrash ? 2 * 1024 * 1024 : LaunchReportStore.TRACE_BYTES;
            try (InputStream input = record.getTraceInputStream()) {
                if (input == null) return "[Android no longer retains this trace]\n";
                java.util.concurrent.ScheduledFuture<?> timeout = LaunchReportLogcat.closeAfter(input);
                try {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] block = new byte[8192];
                    int count;
                    while (bytes.size() < limit && (count = input.read(block, 0, Math.min(block.length, limit - bytes.size()))) != -1)
                        bytes.write(block, 0, count);
                    if (nativeCrash) {
                        if (bytes.size() == limit) return "[native trace exceeds the 2 MiB decoding limit]\n";
                        return LaunchReportTombstone.decode(bytes.toByteArray());
                    }
                    String text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                    if (bytes.size() == limit) {
                        int boundary = text.lastIndexOf('\n');
                        text = (boundary >= 0 ? text.substring(0, boundary + 1) : "") + "\n[ANR trace truncated]\n";
                    }
                    return text;
                } finally { timeout.cancel(false); }
            } catch (Exception e) { return "[trace unavailable: " + e.getClass().getSimpleName() + "]\n"; }
        }
    }

    static String reason(int reason) {
        switch (reason) {
            case 1: return "EXIT_SELF";
            case 2: return "SIGNALED";
            case 3: return "LOW_MEMORY";
            case 4: return "JAVA_CRASH";
            case 5: return "NATIVE_CRASH";
            case 6: return "ANR";
            case 7: return "INITIALIZATION_FAILURE";
            case 8: return "PERMISSION_CHANGE";
            case 9: return "EXCESSIVE_RESOURCE_USAGE";
            case 10: return "USER_REQUESTED";
            case 11: return "USER_STOPPED";
            case 12: return "DEPENDENCY_DIED";
            case 13: return "OTHER";
            case 14: return "FREEZER";
            case 15: return "PACKAGE_STATE_CHANGE";
            case 16: return "PACKAGE_UPDATED";
            default: return "UNKNOWN";
        }
    }
}
