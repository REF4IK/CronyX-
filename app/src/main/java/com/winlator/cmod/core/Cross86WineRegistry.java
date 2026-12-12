package com.winlator.cmod.core;

import java.io.File;

/** Selects Wine's x64 CPU module while preserving the prefix's previous choice. */
public final class Cross86WineRegistry {
    private static final String KEY = "Software\\Microsoft\\Wow64\\amd64";
    private static final String MODULE = "cross86-arm64ec.dll";
    private static final String OVERRIDE = "CronyXCross86Override";
    private static final String PREVIOUS = "CronyXCross86PreviousEmulator";

    private Cross86WineRegistry() {}

    public static void reconcile(File prefixDir, boolean cross86Selected) {
        File systemReg = new File(prefixDir, "system.reg");
        if (!systemReg.isFile()) {
            if (cross86Selected) throw new IllegalStateException("Cross86 requires an initialized Wine registry");
            return;
        }
        // The bundled ntdll reads this key's default value, not HODLL64.
        // Keep the backup in the same registry so it follows prefix copies.
        try (WineRegistryEditor registry = new WineRegistryEditor(systemReg)) {
            String current = registry.getStringValue(KEY, null);
            boolean owned = Integer.valueOf(1).equals(registry.getDwordValue(KEY, OVERRIDE));
            if (cross86Selected) {
                if (!owned) {
                    if (current != null && !MODULE.equalsIgnoreCase(current)) {
                        registry.setStringValue(KEY, PREVIOUS, current);
                    } else {
                        registry.removeValue(KEY, PREVIOUS);
                    }
                    registry.setDwordValue(KEY, OVERRIDE, 1);
                }
                if (!MODULE.equalsIgnoreCase(current)) registry.setStringValue(KEY, null, MODULE);
            } else if (owned || MODULE.equalsIgnoreCase(current)) {
                if (MODULE.equalsIgnoreCase(current)) {
                    String previous = registry.getStringValue(KEY, PREVIOUS);
                    if (previous == null) registry.removeValue(KEY, null);
                    else registry.setStringValue(KEY, null, previous);
                }
                registry.removeValue(KEY, PREVIOUS);
                registry.removeValue(KEY, OVERRIDE);
            }
        }
        if (cross86Selected) {
            try (WineRegistryEditor registry = new WineRegistryEditor(systemReg)) {
                if (!MODULE.equalsIgnoreCase(registry.getStringValue(KEY, null))) {
                    throw new IllegalStateException("Failed to select Cross86 in the Wine registry");
                }
            }
        }
    }
}
