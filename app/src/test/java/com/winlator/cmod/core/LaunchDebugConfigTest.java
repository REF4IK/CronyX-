package com.winlator.cmod.core;

import org.junit.Test;

import static org.junit.Assert.*;

public class LaunchDebugConfigTest {
    @Test public void debugLaunchOverridesDisabledLogsAfterCustomEnvironmentMerge() {
        EnvVars env = new EnvVars("WINEDEBUG=-all BOX64_LOG=0 BOX86_LOG=0 BOX64_NOBANNER=1 FEX_SILENTLOG=1 DXVK_LOG_LEVEL=none VKD3D_DEBUG=none MESA_DEBUG=silent");
        LaunchDebugConfig.apply(env);
        assertTrue(env.get("WINEDEBUG").contains("err+all"));
        assertTrue(env.get("WINEDEBUG").contains("+seh"));
        assertTrue(env.get("WINEDEBUG").contains("+loaddll"));
        assertTrue(env.get("WINEDEBUG").contains("+debugstr"));
        assertFalse(env.get("WINEDEBUG").contains("+relay"));
        assertEquals("2", env.get("BOX64_LOG"));
        assertEquals("2", env.get("BOX86_LOG"));
        assertEquals("0", env.get("BOX64_NOBANNER"));
        assertEquals("1", env.get("BOX64_DYNAREC_MISSING"));
        assertEquals("0", env.get("FEX_SILENTLOG"));
        assertEquals("stderr", env.get("FEX_OUTPUTLOG"));
        assertEquals("debug", env.get("DXVK_LOG_LEVEL"));
        assertEquals("info", env.get("VKD3D_DEBUG"));
        assertEquals("1", env.get("MESA_DEBUG"));
    }

    @Test public void debugOutputUsesCapturedStreamsAndPreservesGameConfiguration() {
        EnvVars env = new EnvVars("BOX64_TRACE_FILE=box.log BOX86_TRACE_FILE=box86.log FEX_OUTPUTLOG=fex.log DXVK_LOG_PATH=logs VKD3D_LOG_FILE=vkd3d.log MESA_LOG_FILE=mesa.log BOX64_DYNAREC=0 WINEESYNC=0 DXVK_HUD=fps FEX_DISKCACHE=0");
        LaunchDebugConfig.apply(env);
        assertFalse(env.has("BOX64_TRACE_FILE"));
        assertFalse(env.has("BOX86_TRACE_FILE"));
        assertFalse(env.has("VKD3D_LOG_FILE"));
        assertFalse(env.has("MESA_LOG_FILE"));
        assertEquals("stderr", env.get("FEX_OUTPUTLOG"));
        assertEquals("none", env.get("DXVK_LOG_PATH"));
        assertEquals("0", env.get("BOX64_DYNAREC"));
        assertEquals("0", env.get("WINEESYNC"));
        assertEquals("fps", env.get("DXVK_HUD"));
        assertEquals("0", env.get("FEX_DISKCACHE"));
    }
}
