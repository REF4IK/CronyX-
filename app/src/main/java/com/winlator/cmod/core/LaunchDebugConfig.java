package com.winlator.cmod.core;

/** Logging overrides for one explicitly requested debug launch; never saved to preferences. */
public final class LaunchDebugConfig {
    public static final String EXTRA_DEBUG_MODE = "debug_launch";
    public static final String WINE_DEBUG_CHANNELS = "-all,+timestamp,+pid,+tid,err+all,warn+all,+seh,+unwind,+loaddll,+module,+debugstr";

    private LaunchDebugConfig() {}

    /** Apply after presets and custom environment so disabled logging cannot hide this session. */
    public static void apply(EnvVars env) {
        env.put("WINEDEBUG", WINE_DEBUG_CHANNELS);
        for (String box : new String[]{"BOX86", "BOX64"}) {
            env.put(box + "_LOG", "2");
            env.put(box + "_NOBANNER", "0");
            env.put(box + "_DYNAREC_MISSING", "1");
            env.remove(box + "_TRACE_FILE");
        }
        env.put("FEX_SILENTLOG", "0");
        env.put("FEX_OUTPUTLOG", "stderr");
        env.put("DXVK_LOG_LEVEL", "debug");
        // Capture __wine_dbg_output and route its logger format into bounded dxvk.log.
        env.put("DXVK_LOG_PATH", "none");
        env.put("VKD3D_DEBUG", "info");
        env.remove("VKD3D_LOG_FILE");
        env.put("MESA_DEBUG", "1");
        env.remove("MESA_LOG_FILE");
    }
}
