package com.winlator.cmod.cross86;

import com.winlator.cmod.core.EnvVars;
import androidx.annotation.NonNull;

/** Translation settings for the bundled Cross86 df58927d DLLs. */
public final class Cross86Preset {
    public static final String MAXIMUM = "maximum";
    public static final String PERFORMANCE = "performance";
    public static final String STABILITY = "stability";
    public static final String COMPATIBILITY = "compatibility";
    public static final String CUSTOM = "custom";

    public final String id;
    public final String name;

    public Cross86Preset(String id, String name) {
        this.id = id;
        this.name = name;
    }

    public boolean isCustom() { return id.startsWith(CUSTOM + "-"); }

    @NonNull
    @Override
    public String toString() { return name; }

    public static String normalize(String preset) {
        if (MAXIMUM.equals(preset) || PERFORMANCE.equals(preset) || COMPATIBILITY.equals(preset)) return preset;
        if (preset != null && preset.matches("custom-[1-9][0-9]*")) return preset;
        return STABILITY;
    }

    /** UI values use the names from the translation settings screen; 0 means the default budget. */
    public static EnvVars getSettings(String preset, String config) {
        preset = normalize(preset);
        boolean fast = MAXIMUM.equals(preset) || PERFORMANCE.equals(preset);
        boolean compatible = COMPATIBILITY.equals(preset);
        EnvVars settings = new EnvVars();
        settings.put("TSOMode", MAXIMUM.equals(preset) ? "Relaxed" : "AcqRel");
        settings.put("VectorTSO", fast ? "0" : "1");
        settings.put("X87ReducedPrecision", fast ? "1" : "0");
        settings.put("X87Exceptions", compatible ? "StatusOnly" : "Ignore");
        settings.put("ReproduceIMULParity", compatible ? "1" : "0");
        settings.put("PreciseFaults", compatible ? "1" : "0");
        settings.put("ScaleSmallTSC", "1");
        settings.put("SharedCodeCache", "0");
        settings.put("BlockInstLimit", "0");
        settings.put("BlockLimit", "0");
        if (config != null) {
            for (String entry : config.trim().split("\\s+")) {
                int separator = entry.indexOf('=');
                if (separator <= 0) continue;
                String name = entry.substring(0, separator);
                String value = entry.substring(separator + 1);
                if (settings.has(name) && isValid(name, value)) settings.put(name, value);
            }
        }
        return settings;
    }

    private static boolean isValid(String name, String value) {
        switch (name) {
            case "TSOMode":
                return "Relaxed".equals(value) || "AcqRel".equals(value) || "Barriered".equals(value);
            case "X87Exceptions":
                return "Ignore".equals(value) || "StatusOnly".equals(value) || "Precise".equals(value);
            case "BlockInstLimit":
            case "BlockLimit":
                try {
                    return value.matches("[0-9]{1,5}") && Integer.parseInt(value) <= 65535;
                } catch (NumberFormatException ignored) { return false; }
            default:
                return "0".equals(value) || "1".equals(value);
        }
    }

    public static EnvVars getEnvVars(String preset, String config) {
        EnvVars settings = getSettings(preset, config);
        EnvVars env = new EnvVars();
        env.put("CROSS86_TSO_MODE", settings.get("TSOMode"));
        env.put("CROSS86_VECTOR_TSO_MODE", "1".equals(settings.get("VectorTSO")) ? "MatchTso" : "Relaxed");
        env.put("CROSS86_X87_PRECISION", "1".equals(settings.get("X87ReducedPrecision")) ? "Double" : "Extended");
        env.put("CROSS86_X87_EXCEPTIONS", settings.get("X87Exceptions"));
        env.put("CROSS86_REPRODUCE_IMUL_PARITY", settings.get("ReproduceIMULParity"));
        env.put("CROSS86_PRECISE_FAULTS", settings.get("PreciseFaults"));
        env.put("CROSS86_SCALE_SMALL_TSC", settings.get("ScaleSmallTSC"));
        env.put("CROSS86_SHARED_CODE_CACHE", settings.get("SharedCodeCache"));
        // The upstream u16 parser accepts zero, but ProcessConfig::validate rejects it.
        env.put("CROSS86_BLOCK_INSTRUCTION_LIMIT", budget(settings.get("BlockInstLimit"), 640));
        env.put("CROSS86_BLOCK_LIMIT", budget(settings.get("BlockLimit"), 96));
        if ("Barriered".equals(settings.get("TSOMode"))) env.put("CROSS86_USE_HARDWARE_TSO", "0");
        return env;
    }

    private static int budget(String value, int fallback) {
        int limit = Integer.parseInt(value);
        return limit == 0 ? fallback : limit;
    }

}
