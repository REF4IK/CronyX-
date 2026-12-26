package com.winlator.cmod.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Facts from a component's own diagnostic output, kept separately from requested settings. */
final class LaunchReportObservations {
    private static final Pattern ANSI = Pattern.compile("\u001b\\[[0-?]*[ -/]*[@-~]");
    private static final Pattern GAME = Pattern.compile("^Game:\\s*(.{1,160}\\.exe)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DXVK_VERSION = Pattern.compile("^(?:\\[DXVK\\]\\s*)?DXVK:\\s*(v?[0-9][^\\r\\n]{0,120})$");
    private static final Pattern DEVICE = Pattern.compile("^(?:Device(?: name)?|GPU(?: name)?)\\s*:\\s*(.{1,160})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DRIVER = Pattern.compile("^Driver(?: name| version|Version)?\\s*:\\s*(.{1,160})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern VKD3D_VERSION = Pattern.compile("\\bvkd3d-proton(?:\\s*-?\\s*applicationVersion\\s*:|\\s+version\\s*[:=]?|\\s*[:=]|\\s+-|\\s)\\s*(v?[0-9][a-zA-Z0-9._+()-]{0,100})", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOX_VERSION = Pattern.compile("^(?:\\[BOX(?:64|86)\\]\\s*)?(?:Box64|Box86|WowBox64)\\b.{0,60}?\\bv([0-9][a-zA-Z0-9._+-]{0,80})", Pattern.CASE_INSENSITIVE);
    private static final Pattern MESA_VERSION = Pattern.compile("\\bMesa\\s+([0-9]+\\.[0-9]+[^\\s]{0,80})");

    static void record(JsonObject data, LaunchReportLogRouter.Source source, long stream, long elapsed, String line) {
        if (!data.has("observed")) data.add("observed", new JsonArray());
        if (data.getAsJsonArray("observed").size() >= 48) return;
        if (source == LaunchReportLogRouter.Source.WINE || source == LaunchReportLogRouter.Source.PROCESS) return;
        String text = ANSI.matcher(line).replaceAll("").trim();
        if (source == LaunchReportLogRouter.Source.DXVK) {
            text = text.replaceFirst("^(?:trace|debug|info|warn|err):\\s*", "");
            match(data, source, stream, elapsed, line, text, DXVK_VERSION, "version");
            match(data, source, stream, elapsed, line, text, GAME, "executable");
            match(data, source, stream, elapsed, line, text, DEVICE, "gpu");
            match(data, source, stream, elapsed, line, text, DRIVER, "driver");
        } else if (source == LaunchReportLogRouter.Source.VKD3D) {
            match(data, source, stream, elapsed, line, text, VKD3D_VERSION, "version");
            int end = text.lastIndexOf(": ");
            String detail = end >= 0 ? text.substring(end + 2).trim() : text;
            match(data, source, stream, elapsed, line, detail, DEVICE, "gpu");
            match(data, source, stream, elapsed, line, detail, DRIVER, "driver");
        } else if (source == LaunchReportLogRouter.Source.BOX64 || source == LaunchReportLogRouter.Source.BOX86) {
            match(data, source, stream, elapsed, line, text, BOX_VERSION, "version");
        } else if (source == LaunchReportLogRouter.Source.MESA) {
            match(data, source, stream, elapsed, line, text, MESA_VERSION, "version");
        }
    }

    private static void match(JsonObject data, LaunchReportLogRouter.Source source, long stream, long elapsed,
                              String line, String text, Pattern pattern, String key) {
        Matcher match = pattern.matcher(text);
        if (!match.find()) return;
        String value = match.group(1);
        if (key.equals("version") && value.endsWith(".")) value = value.substring(0, value.length() - 1);
        JsonArray observations = data.getAsJsonArray("observed");
        for (JsonElement item : observations) {
            JsonObject old = item.getAsJsonObject();
            if (old.get("file").getAsString().equals(source.fileName()) && old.get("key").getAsString().equals(key)
                    && old.get("value").getAsString().equals(value) && old.get("streamId").getAsLong() == stream) return;
        }
        JsonObject item = new JsonObject();
        item.addProperty("file", source.fileName());
        item.addProperty("key", key);
        item.addProperty("value", value);
        item.addProperty("streamId", stream);
        item.addProperty("elapsedMs", elapsed);
        item.addProperty("evidence", line.substring(0, Math.min(320, line.length())));
        if (observations.size() < 48) observations.add(item);
    }
}
