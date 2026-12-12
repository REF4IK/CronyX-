package com.winlator.cmod.cross86;

import android.content.Context;
import android.os.Environment;

import com.winlator.cmod.R;
import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.core.MmkvPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import org.json.JSONObject;
import org.json.JSONException;

/** Uses the same named-preset storage and editor contract as Box64 and FEXCore. */
public final class Cross86PresetManager {
    private static final String KEY_CUSTOM_PRESETS = "cross86_custom_presets";
    public static final String FILE_EXTENSION = ".cross86";

    private Cross86PresetManager() {}

    private static ArrayList<String[]> customPresets() {
        String stored = new MmkvPreferences().getString(KEY_CUSTOM_PRESETS, "");
        ArrayList<String[]> result = new ArrayList<>();
        if (stored != null && !stored.isEmpty()) {
            for (String entry : stored.split(",")) {
                String[] fields = entry.split("\\|", 3);
                if (fields.length == 3 && fields[0].matches("custom-[1-9][0-9]*")) result.add(fields);
            }
        }
        return result;
    }

    public static ArrayList<Cross86Preset> getPresets(Context context) {
        ArrayList<Cross86Preset> result = new ArrayList<>();
        result.add(new Cross86Preset(Cross86Preset.STABILITY, context.getString(R.string.stability)));
        result.add(new Cross86Preset(Cross86Preset.COMPATIBILITY, context.getString(R.string.compatibility)));
        result.add(new Cross86Preset(Cross86Preset.PERFORMANCE, context.getString(R.string.performance)));
        result.add(new Cross86Preset(Cross86Preset.MAXIMUM, context.getString(R.string.cross86_maximum)));
        for (String[] fields : customPresets()) result.add(new Cross86Preset(fields[0], fields[1]));
        return result;
    }

    public static Cross86Preset getPreset(Context context, String id) {
        for (Cross86Preset preset : getPresets(context)) if (preset.id.equals(id)) return preset;
        return null;
    }

    public static int getNextPresetId(Context context) {
        int maximum = 0;
        for (String[] fields : customPresets()) {
            try { maximum = Math.max(maximum, Integer.parseInt(fields[0].substring(7))); }
            catch (NumberFormatException ignored) {}
        }
        return maximum + 1;
    }

    /** Convert editor values to a complete, valid set accepted by the bundled DLLs. */
    public static EnvVars normalizeEnvVars(EnvVars source) {
        return Cross86Preset.getEnvVars(Cross86Preset.STABILITY, settingsFromEnvVars(source).toString());
    }

    private static EnvVars settingsFromEnvVars(EnvVars source) {
        EnvVars settings = Cross86Preset.getSettings(Cross86Preset.STABILITY, "");
        copy(source, settings, "CROSS86_TSO_MODE", "TSOMode");
        if ("Relaxed".equals(source.get("CROSS86_VECTOR_TSO_MODE"))) settings.put("VectorTSO", "0");
        if ("Double".equals(source.get("CROSS86_X87_PRECISION"))) settings.put("X87ReducedPrecision", "1");
        copy(source, settings, "CROSS86_X87_EXCEPTIONS", "X87Exceptions");
        copy(source, settings, "CROSS86_REPRODUCE_IMUL_PARITY", "ReproduceIMULParity");
        copy(source, settings, "CROSS86_PRECISE_FAULTS", "PreciseFaults");
        copy(source, settings, "CROSS86_SCALE_SMALL_TSC", "ScaleSmallTSC");
        copy(source, settings, "CROSS86_SHARED_CODE_CACHE", "SharedCodeCache");
        copy(source, settings, "CROSS86_BLOCK_INSTRUCTION_LIMIT", "BlockInstLimit");
        copy(source, settings, "CROSS86_BLOCK_LIMIT", "BlockLimit");
        return Cross86Preset.getSettings(Cross86Preset.STABILITY, settings.toString());
    }

    private static void copy(EnvVars source, EnvVars target, String envName, String settingName) {
        if (source.has(envName)) target.put(settingName, source.get(envName));
    }

    public static EnvVars getEnvVars(Context context, String id) {
        for (String[] fields : customPresets()) {
            if (fields[0].equals(id)) return normalizeEnvVars(parseEnvVars(fields[2]));
        }
        return Cross86Preset.getEnvVars(id, "");
    }

    /** Compatibility with the short-lived per-container translation editor. */
    public static EnvVars getEnvVars(Context context, String id, String legacyConfig) {
        EnvVars result = getEnvVars(context, id);
        if (legacyConfig != null && !legacyConfig.isEmpty()) {
            return Cross86Preset.getEnvVars(Cross86Preset.STABILITY,
                    settingsFromEnvVars(result) + " " + legacyConfig);
        }
        return result;
    }

    public static void applyTo(Context context, EnvVars env, boolean arm64ec, String emulator, String id, String legacyConfig) {
        if (arm64ec && "cross86".equalsIgnoreCase(emulator)) env.putAll(getEnvVars(context, id, legacyConfig));
    }

    public static String editPreset(Context context, String id, String name, EnvVars envVars) {
        if (id != null && !id.startsWith(Cross86Preset.CUSTOM + "-")) return id;
        name = name == null ? "" : name.trim().replaceAll("[,|\\r\\n]+", "");
        if (name.isEmpty()) throw new IllegalArgumentException("Preset name is empty");
        if (id == null) id = Cross86Preset.CUSTOM + "-" + getNextPresetId(context);
        ArrayList<String[]> presets = customPresets();
        boolean replaced = false;
        String[] updated = {id, name, normalizeEnvVars(envVars).toString()};
        for (int i = 0; i < presets.size(); i++) {
            if (presets.get(i)[0].equals(id)) { presets.set(i, updated); replaced = true; break; }
        }
        if (!replaced) presets.add(updated);
        save(presets);
        return id;
    }

    private static void save(ArrayList<String[]> presets) {
        ArrayList<String> entries = new ArrayList<>();
        for (String[] fields : presets) entries.add(String.join("|", fields));
        new MmkvPreferences().edit().putString(KEY_CUSTOM_PRESETS, String.join(",", entries)).apply();
    }

    public static String duplicatePreset(Context context, String id) {
        Cross86Preset preset = getPreset(context, id);
        if (preset == null) return Cross86Preset.STABILITY;
        String name;
        int number = 1;
        do { name = preset.name + " (" + number++ + ")"; } while (hasName(context, name));
        return editPreset(context, null, name, getEnvVars(context, id));
    }

    private static boolean hasName(Context context, String name) {
        for (Cross86Preset preset : getPresets(context)) if (preset.name.equals(name)) return true;
        return false;
    }

    public static void removePreset(Context context, String id) {
        ArrayList<String[]> presets = customPresets();
        presets.removeIf(fields -> fields[0].equals(id));
        save(presets);
    }

    /** Preserve old inline edits as an ordinary user preset when opening the shared editor. */
    public static String migratePreset(Context context, String id, String config) {
        if (config == null || config.isEmpty()) return Cross86Preset.normalize(id);
        EnvVars env = getEnvVars(context, id, config);
        for (String[] fields : customPresets()) {
            if (normalizeEnvVars(parseEnvVars(fields[2])).toString().equals(env.toString())) return fields[0];
        }
        Cross86Preset base = getPreset(context, id);
        String name = base != null ? base.name : context.getString(R.string.preset);
        int number = 1;
        String candidate;
        do { candidate = name + " (" + number++ + ")"; } while (hasName(context, candidate));
        return editPreset(context, null, candidate, env);
    }

    private static EnvVars parseEnvVars(String text) {
        EnvVars env = new EnvVars();
        for (String entry : text.trim().split("\\s+")) {
            int separator = entry.indexOf('=');
            if (separator > 0) env.put(entry.substring(0, separator), entry.substring(separator + 1));
        }
        return env;
    }

    public static void writePreset(Context context, String id, OutputStream output) throws IOException {
        Cross86Preset preset = getPreset(context, id);
        if (preset == null) throw new IOException("Preset not found");
        String text = "ID:" + id + "\nName:" + preset.name + "\nEnvVars:" + getEnvVars(context, id) + "\n";
        output.write(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Embed custom values so profiles remain portable between installations and custom-ID sequences. */
    public static JSONObject exportProfile(Context context, String id) {
        Cross86Preset preset = getPreset(context, id);
        if (preset == null || !preset.isCustom()) return null;
        try {
            return new JSONObject().put("name", preset.name).put("envVars", getEnvVars(context, id).toString());
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    public static String importProfile(Context context, String originalId, JSONObject profile) {
        if (profile == null) return Cross86Preset.normalize(originalId);
        EnvVars env = normalizeEnvVars(parseEnvVars(profile.optString("envVars", "")));
        String name = profile.optString("name", context.getString(R.string.preset));
        for (String[] fields : customPresets()) {
            if (fields[1].equals(name) && normalizeEnvVars(parseEnvVars(fields[2])).toString().equals(env.toString())) return fields[0];
        }
        return editPreset(context, null, name, env);
    }

    public static void exportPreset(Context context, String id) {
        Cross86Preset preset = getPreset(context, id);
        if (preset == null) return;
        File directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (directory == null || (!directory.isDirectory() && !directory.mkdirs())) {
            AppUtils.showToast(context, R.string.cross86_preset_export_failed);
            return;
        }
        String filename = preset.name.replaceAll("[\\\\/:*?\"<>|]", "_") + FILE_EXTENSION;
        File file = new File(directory, filename);
        try (OutputStream output = Files.newOutputStream(file.toPath())) {
            writePreset(context, id, output);
            AppUtils.showToast(context, context.getString(R.string.cross86_preset_exported, file.getPath()));
        } catch (IOException e) {
            AppUtils.showToast(context, R.string.cross86_preset_export_failed);
        }
    }

    public static String importPreset(Context context, InputStream stream) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        String name = null, values = null, line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("Name:")) name = line.substring(5);
            else if (line.startsWith("EnvVars:")) values = line.substring(8);
        }
        if (name == null || name.trim().isEmpty() || values == null || !values.contains("CROSS86_")) {
            throw new IOException("Invalid Cross86 preset");
        }
        return editPreset(context, null, name, parseEnvVars(values));
    }
}
