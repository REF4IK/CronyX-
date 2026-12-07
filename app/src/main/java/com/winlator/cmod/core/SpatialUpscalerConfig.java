package com.winlator.cmod.core;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;

/** Independent X11 compositor upscaler; NeuralScale keeps its own configuration. */
public final class SpatialUpscalerConfig {
    public static final String EXTRA_MODE = "spatialUpscalerMode";
    public static final int MODE_OFF = 0;
    public static final int MODE_SGSR1 = 1;

    private SpatialUpscalerConfig() {}

    public static int normalizeMode(int mode) {
        return mode == MODE_SGSR1 ? MODE_SGSR1 : MODE_OFF;
    }

    public static int parseMode(String value) {
        return value != null && "sgsr1".equals(value.trim()) ? MODE_SGSR1 : MODE_OFF;
    }

    public static String serializeMode(int mode) {
        return normalizeMode(mode) == MODE_SGSR1 ? "sgsr1" : "off";
    }

    public static int resolveMode(Container container, Shortcut shortcut) {
        String value = shortcut != null ? shortcut.getExtra(EXTRA_MODE, null) : null;
        if (value == null || value.trim().isEmpty()) {
            value = container != null ? container.getExtra(EXTRA_MODE, "off") : "off";
        }
        return parseMode(value);
    }

    public static void saveMode(Container container, Shortcut shortcut, int mode) {
        String value = serializeMode(mode);
        if (shortcut != null) {
            shortcut.putExtra(EXTRA_MODE, value);
            shortcut.saveData();
        } else if (container != null) {
            container.putExtra(EXTRA_MODE, value);
            container.saveData();
        }
    }
}
