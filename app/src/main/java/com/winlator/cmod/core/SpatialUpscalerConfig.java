package com.winlator.cmod.core;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;

/** Independent X11 compositor upscaler; NeuralScale keeps its own configuration. */
public final class SpatialUpscalerConfig {
    public static final String EXTRA_MODE = "spatialUpscalerMode";
    public static final int MODE_OFF = 0;
    public static final int MODE_SGSR1 = 1;
    public static final int MODE_SGSR_HQ = 2;
    public static final int MODE_FSR = 3;
    public static final int MODE_NIS = 4;
    public static final int MODE_RCAS = 5;
    public static final int MODE_CAS = 6;
    private static final String[] KEYS = {"off", "sgsr1", "sgsr_hq", "fsr1", "nis", "rcas", "cas"};
    private static final String SHARPNESS = "spatialSharpness";

    private SpatialUpscalerConfig() {}

    public static int normalizeMode(int mode) {
        return mode >= 0 && mode < KEYS.length ? mode : MODE_OFF;
    }

    public static int parseMode(String value) {
        if (value != null) for (int i=1; i<KEYS.length; i++) if (KEYS[i].equals(value.trim())) return i;
        return MODE_OFF;
    }

    public static String serializeMode(int mode) {
        return KEYS[normalizeMode(mode)];
    }

    public static int resolveMode(Container container, Shortcut shortcut) {
        String value = shortcut != null ? shortcut.getExtra(EXTRA_MODE, null) : null;
        if (value == null || value.trim().isEmpty()) {
            value = container != null ? container.getExtra(EXTRA_MODE, "off") : "off";
        }
        return parseMode(value);
    }

    public static int resolveSharpness(Container container, Shortcut shortcut) {
        String value = shortcut == null ? null : shortcut.getExtra(SHARPNESS, null);
        if (value == null || value.trim().isEmpty()) value = container == null ? "50" : container.getExtra(SHARPNESS, "50");
        try { return Math.max(0, Math.min(100, Integer.parseInt(value))); }
        catch (NumberFormatException ignored) { return 50; }
    }

    public static void saveMode(Container container, Shortcut shortcut, int mode, int sharpness) {
        String value = serializeMode(mode);
        if (shortcut != null) {
            shortcut.putExtra(EXTRA_MODE, value);
            shortcut.putExtra(SHARPNESS, String.valueOf(sharpness));
            shortcut.saveData();
        } else if (container != null) {
            container.putExtra(EXTRA_MODE, value);
            container.putExtra(SHARPNESS, String.valueOf(sharpness));
            container.saveData();
        }
    }
}
