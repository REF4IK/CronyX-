package com.winlator.cmod.core;

import android.app.ActivityManager;
import android.content.Context;
import android.content.res.AssetManager;
import android.os.Environment;
import android.util.Log;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.contents.Downloader;
import com.winlator.cmod.xenvironment.ImageFs;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Launch-time setup and live control for the NeuralScale Vulkan layer and its Windows API bridges.
 * XeSS names are compatibility entry points; the xess backend aliases resolve to FSR 3.1.
 * Runtime libraries are loaded from nativeLibraryDir or an explicitly supplied runtime pack.
 * Live setters only atomically replace the control file: they never unload or delete layer resources.
 */
public final class Fsr4NpuManager {
    private static final String TAG = "Fsr4NpuManager";
    public static final String MODE_OFF = "off";
    public static final String MODE_XESS_FSR = "xess_fsr";
    public static final String MODE_AUTO = "auto";
    public static final String MODE_NATIVE = "native";
    public static final String MODE_DLSS = "dlss";
    public static final String MODE_ULTRAPERF = "ultraperf";
    public static final String POWER_TURBO = "turbo";
    public static final String POWER_BURST = "burst";
    public static final String POWER_BALANCED = "balanced";
    public static final String POWER_LOW = "low";
    public static final String BACKEND_AUTO = "auto";
    public static final String BACKEND_FSR3_GPU = "fsr3_gpu";
    public static final String BACKEND_SGSR2_GPU = "sgsr2_gpu";
    public static final boolean ENABLE_DEPRECATED_FSR411_FULL = false;
    public static final String BACKEND_FSR4_1_LITE_NPU = "fsr4_1_lite_npu";
    public static final String BACKEND_FSR4_1_LITE_GPU = "fsr4_1_lite_gpu";
    public static final String BACKEND_FSR4_1_FULL_NPU = "fsr4_1_full_npu";
    public static final String BACKEND_FSR4_1_FULL_GPU = "fsr4_1_full_gpu";
    public static final String ENGINE_FSR4_NPU = BACKEND_FSR4_1_LITE_NPU;
    public static final String ENGINE_FSR3_GPU = BACKEND_FSR3_GPU;
    public static final String SYNC_ASYNC = "async";
    public static final String SYNC_SYNC = "sync";
    public static final int DEFAULT_SHARPNESS_PCT = 55;
    public static final String LAYER_NAME = "VK_LAYER_WINLATOR_fsr4_npu";
    public static final String LAYER_SO = "libVkLayer_winlator_fsr4_npu.so";
    public static final String LAYER_JSON = "VK_LAYER_WINLATOR_fsr4_npu.json";

    private static final String SHADER_PACK_VERSION = "v11_neuralscale_411full_opt_cmod1";
    private static final String CTRL_FILE_NAME = "winlator_fsr4_ctrl";
    private static final String STATUS_FILE_NAME = "winlator_fsr4_status";
    private static final String PACER_HB_FILE_NAME = "winlator_pacer_hb";
    private static final String BRIDGE_MARKER = ".wl_fsr4_bridge_staged";
    private static final String REGISTRY_MARKER = ".wl_fsr4_ngx_state";
    private static final String ABSENT = "-";
    private static final String[] XESS_FSR_BRIDGE_DLLS = {
            "libxess.dll", "ffx_fsr3upscaler_x64.dll", "ffx_fsr2_api_x64.dll",
            "amd_fidelityfx_vk.dll", "amd_fidelityfx_dx12.dll", "amd_fidelityfx_upscaler_vk.dll",
            "amd_fidelityfx_upscaler_dx12.dll", "amd_fidelityfx_loader_dx12.dll"
    };
    private static final String[] ALL_BRIDGE_DLLS = {
            "libxess.dll", "ffx_fsr3upscaler_x64.dll", "ffx_fsr2_api_x64.dll",
            "amd_fidelityfx_vk.dll", "amd_fidelityfx_dx12.dll", "amd_fidelityfx_upscaler_vk.dll",
            "amd_fidelityfx_upscaler_dx12.dll", "amd_fidelityfx_loader_dx12.dll",
            "nvngx.dll", "_nvngx.dll", "nvngx_dlss.dll", "nvapi64.dll"
    };
    private static final byte[] WINE_BUILTIN_SIG = "Wine builtin DLL\0".getBytes(StandardCharsets.US_ASCII);
    private static final WeakHashMap<EnvVars, EnvOverlay> ENV_OVERLAYS = new WeakHashMap<>();

    private Fsr4NpuManager() {}

    /** All fields and the constructor match the upstream sidebar contract. */
    public static final class LiveStatus {
        public final String configuredMode;
        public final boolean configured;
        public final boolean npuPackPresent;
        public final boolean enabled;
        public final boolean active;
        public final boolean npuActive;
        public final String api;
        public final String quality;
        public final String renderRes;
        public final String outputRes;
        public final String preset;
        public final int gpuUs;
        public final int htpUs;
        public final long dispatches;
        public final String reason;
        public final boolean layerLoaded;
        public final String driverName;
        public final String ahbMode;
        public final String npuState;
        public final String rdr2Patch;
        public final String engine;
        public final String backendTag;
        public final String npuSync;
        public final int sharpnessPct;
        public final boolean antiThrottle;
        public final int fpsLimit;
        public final float thermalHeadroom;
        public final float battTempC;

        public LiveStatus(String configuredMode, boolean npuPackPresent, boolean enabled,
                          boolean active, boolean npuActive, String api, String quality,
                          String renderRes, String outputRes, String preset,
                          int gpuUs, int htpUs, long dispatches, String reason,
                          boolean layerLoaded, String driverName, String ahbMode,
                          String npuState, String rdr2Patch, String engine,
                          String backendTag, String npuSync, int sharpnessPct,
                          boolean antiThrottle, int fpsLimit, float thermalHeadroom, float battTempC) {
            this.configuredMode = normalizeMode(configuredMode);
            configured = !MODE_OFF.equals(this.configuredMode);
            this.npuPackPresent = npuPackPresent;
            this.enabled = enabled;
            this.active = active;
            this.npuActive = npuActive;
            this.api = nonNull(api);
            this.quality = nonNull(quality);
            this.renderRes = nonNull(renderRes);
            this.outputRes = nonNull(outputRes);
            this.preset = nonNull(preset);
            this.gpuUs = Math.max(0, gpuUs);
            this.htpUs = Math.max(0, htpUs);
            this.dispatches = Math.max(0L, dispatches);
            this.reason = nonNull(reason);
            this.layerLoaded = layerLoaded;
            this.driverName = nonNull(driverName);
            this.ahbMode = nonNull(ahbMode);
            this.npuState = nonNull(npuState);
            this.rdr2Patch = rdr2Patch == null ? "none" : rdr2Patch;
            this.engine = normalizeEngine(engine);
            this.backendTag = nonNull(backendTag).isEmpty() ? backendDefaultTag(this.engine) : backendTag;
            this.npuSync = normalizeNpuSync(npuSync);
            this.sharpnessPct = normalizeSharpnessPct(sharpnessPct);
            this.antiThrottle = antiThrottle;
            this.fpsLimit = clampFps(fpsLimit);
            this.thermalHeadroom = finite(thermalHeadroom, -1.0f);
            this.battTempC = finite(battTempC, 0.0f);
        }
    }

    /** A single consistent read of the native live-control file. */
    public static final class LiveCtrl {
        public final boolean enabled;
        public final String backend;
        public final String engine;
        public final String npuSync;
        public final int sharpnessPct;
        public final int fpsLimit;
        public final boolean antiThrottle;
        public final float thermalHeadroom;
        public final float battTempC;

        private LiveCtrl(Map<String, String> values, boolean enabled, String engine, String sync,
                         int sharpness, int fpsLimit, boolean antiThrottle) {
            this.enabled = bool(values.get("enabled"), enabled);
            this.backend = normalizeEngine(values.containsKey("backend") ? values.get("backend")
                    : values.containsKey("engine") ? values.get("engine") : engine);
            this.engine = this.backend;
            this.npuSync = normalizeNpuSync(values.containsKey("npu_sync") ? values.get("npu_sync") : sync);
            sharpnessPct = normalizeSharpnessPct(Math.round(number(values.get("sharpness"), sharpness / 100.0f) * 100.0f));
            this.fpsLimit = clampFps(integer(values.get("fps_limit"), fpsLimit));
            this.antiThrottle = bool(values.get("anti_throttle"), antiThrottle);
            thermalHeadroom = number(values.get("thermal_headroom"), -1.0f);
            battTempC = number(values.get("batt_temp_c"), 0.0f);
        }
    }

    public static String normalizeMode(String raw) {
        switch (lower(raw)) {
            case MODE_XESS_FSR: return MODE_XESS_FSR;
            case MODE_AUTO: return MODE_AUTO;
            case MODE_NATIVE: return MODE_NATIVE;
            case MODE_DLSS: return MODE_DLSS;
            case MODE_ULTRAPERF: return MODE_ULTRAPERF;
            default: return MODE_OFF;
        }
    }

    public static boolean usesNvidiaSpoof(String mode) {
        String m = normalizeMode(mode);
        return MODE_DLSS.equals(m) || MODE_AUTO.equals(m) || MODE_ULTRAPERF.equals(m);
    }

    public static String normalizePower(String raw) {
        switch (lower(raw)) {
            case POWER_BURST: return POWER_BURST;
            case POWER_TURBO: return POWER_TURBO;
            case POWER_LOW: return POWER_LOW;
            default: return POWER_BALANCED;
        }
    }

    public static String normalizeEngine(String raw) {
        switch (lower(raw)) {
            case BACKEND_FSR3_GPU: case "fsr3": case "gpu": case "xess3_gpu": case "xess3": case "xess":
                return BACKEND_FSR3_GPU;
            case BACKEND_SGSR2_GPU: case "sgsr2": case "snapdragon": case "gsr2":
                return BACKEND_SGSR2_GPU;
            case BACKEND_FSR4_1_FULL_NPU: case "fsr411_full_npu": case "411_full_npu":
                return ENABLE_DEPRECATED_FSR411_FULL ? BACKEND_FSR4_1_FULL_NPU : BACKEND_FSR4_1_LITE_NPU;
            case BACKEND_FSR4_1_FULL_GPU: case "fsr411_full_gpu": case "411_full_gpu":
                return ENABLE_DEPRECATED_FSR411_FULL ? BACKEND_FSR4_1_FULL_GPU : BACKEND_FSR4_1_LITE_GPU;
            case BACKEND_FSR4_1_LITE_NPU: case "fsr412_lite_npu": case "fsr4_0_npu":
            case "fsr4": case "fsr4_npu": case "npu":
                return BACKEND_FSR4_1_LITE_NPU;
            case BACKEND_FSR4_1_LITE_GPU: case "fsr412_lite_gpu":
                return BACKEND_FSR4_1_LITE_GPU;
            default: return BACKEND_AUTO;
        }
    }

    public static boolean isAutoBackend(String backend) { return BACKEND_AUTO.equals(normalizeEngine(backend)); }
    public static boolean isNpuBackend(String backend) {
        String b = normalizeEngine(backend);
        return BACKEND_FSR4_1_LITE_NPU.equals(b) || BACKEND_FSR4_1_FULL_NPU.equals(b);
    }
    public static boolean isFsr4Backend(String backend) {
        String b = normalizeEngine(backend);
        return isNpuBackend(b) || BACKEND_FSR4_1_LITE_GPU.equals(b) || BACKEND_FSR4_1_FULL_GPU.equals(b);
    }

    public static boolean hasSupportedHexagonNpu() {
        String soc = nonNull(android.os.Build.HARDWARE) + " " + nonNull(android.os.Build.BOARD);
        if (android.os.Build.VERSION.SDK_INT >= 31) soc += " " + nonNull(android.os.Build.SOC_MODEL);
        soc = lower(soc);
        return soc.contains("sm8850") || soc.contains("sm8750")
                || soc.matches(".*\\b(canoe|sun|adreno[ _-]?(830|840))\\b.*");
    }

    public static String backendDefaultTag(String backend) {
        switch (normalizeEngine(backend)) {
            case BACKEND_FSR3_GPU: return "FSR3.1-GPU";
            case BACKEND_SGSR2_GPU: return "SGSR2-Adreno";
            case BACKEND_FSR4_1_LITE_NPU: return "FSR4.1-Lite-NPU";
            case BACKEND_FSR4_1_LITE_GPU: return "FSR4.1-Lite-GPU";
            case BACKEND_FSR4_1_FULL_NPU: return "FSR4.1-Full-NPU";
            case BACKEND_FSR4_1_FULL_GPU: return "FSR4.1-Full-GPU";
            default: return "Auto";
        }
    }

    public static String backendDisplayName(String backend) {
        switch (normalizeEngine(backend)) {
            case BACKEND_FSR3_GPU: return "FSR 3.1 (GPU)";
            case BACKEND_SGSR2_GPU: return "Snapdragon GSR 2 (GPU)";
            case BACKEND_FSR4_1_LITE_NPU: return "FSR 4.1.2 Lite (NPU)";
            case BACKEND_FSR4_1_LITE_GPU: return "FSR 4.1.2 Lite (GPU)";
            case BACKEND_FSR4_1_FULL_NPU: return "FSR 4.1.1 Full (NPU)";
            case BACKEND_FSR4_1_FULL_GPU: return "FSR 4.1.1 Full (GPU)";
            default: return "Automatic (Smart)";
        }
    }

    public static String normalizeNpuSync(String raw) {
        String s = lower(raw);
        return "sync".equals(s) || "1".equals(s) || "true".equals(s) ? SYNC_SYNC : SYNC_ASYNC;
    }
    public static int normalizeSharpnessPct(int pct) { return Math.max(0, Math.min(100, pct)); }

    public static String resolveMode(Container container, Shortcut shortcut) {
        return normalizeMode(extra(shortcut, "fsr4NpuMode", container != null ? container.getFsr4NpuMode() : MODE_OFF));
    }
    public static String resolvePower(Container container, Shortcut shortcut) {
        return normalizePower(extra(shortcut, "fsr4NpuPower", container != null ? container.getFsr4NpuPower() : POWER_BALANCED));
    }
    public static String resolveEngine(Container container, Shortcut shortcut) {
        return normalizeEngine(extra(shortcut, "fsr4NpuEngine", container != null ? container.getFsr4NpuEngine() : BACKEND_FSR4_1_LITE_GPU));
    }
    public static String resolveNpuSync(Container container, Shortcut shortcut) {
        return normalizeNpuSync(extra(shortcut, "fsr4NpuSync", container != null ? container.getFsr4NpuSync() : SYNC_ASYNC));
    }
    public static int resolveSharpnessPct(Container container, Shortcut shortcut) {
        int fallback = container != null ? container.getFsr4Sharpness() : DEFAULT_SHARPNESS_PCT;
        return normalizeSharpnessPct(integer(extra(shortcut, "fsr4Sharpness", ""), fallback));
    }
    public static boolean resolveAntiThrottle(Container container, Shortcut shortcut) {
        return bool(extra(shortcut, "fsr4AntiThrottle", ""), container != null && container.isFsr4AntiThrottle());
    }

    public static float sampleThermalHeadroom(Context context) {
        if (context == null || android.os.Build.VERSION.SDK_INT < 30) return -1.0f;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm == null ? -1.0f : Math.max(-1.0f, finite(pm.getThermalHeadroom(10), -1.0f));
        } catch (RuntimeException ignored) { return -1.0f; }
    }
    public static float sampleBatteryTempC(Context context) {
        if (context == null) return 0.0f;
        try {
            android.content.Intent intent = context.registerReceiver(null,
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            int tenths = intent == null ? 0 : intent.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0);
            return tenths > 0 ? tenths / 10.0f : 0.0f;
        } catch (RuntimeException ignored) { return 0.0f; }
    }

    public static File getCtrlFile(ImageFs imageFs) { return new File(imageFs.getTmpDir(), CTRL_FILE_NAME); }
    public static File getStatusFile(ImageFs imageFs) { return new File(imageFs.getTmpDir(), STATUS_FILE_NAME); }
    public static File getPacerHeartbeatFile(ImageFs imageFs) { return new File(imageFs.getTmpDir(), PACER_HB_FILE_NAME); }
    public static boolean isVulkanPacerActive(ImageFs imageFs) {
        return imageFs != null && recent(getPacerHeartbeatFile(imageFs), 2500L);
    }

    public static int resolveFpsLimit(Container container, Shortcut shortcut) {
        // Same store/key as FpsCounterConfig.getFpsLimit(), without constructing a UI config
        // (its constructor also migrates HUD appearance preferences). Explicit zero means Off.
        try {
            MmkvPreferences preferences = new MmkvPreferences("fps_counter_config");
            if (preferences.contains("fps_counter_fps_limit")) {
                return clampFps(preferences.getInt("fps_counter_fps_limit", 0));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read shared FPS cap; checking legacy settings");
        }
        String limit = shortcut != null ? nonNull(shortcut.getExtra("nativeFpsLimit", "")) : "";
        String preset = shortcut != null ? nonNull(shortcut.getExtra("graphicsFpsPreset", "")) : "";
        String enabled = shortcut != null ? nonNull(shortcut.getExtra("nativeFpsLimiterEnabled", "")) : "";
        if (container != null && limit.isEmpty() && preset.isEmpty() && enabled.isEmpty()) {
            limit = nonNull(container.getExtra("nativeFpsLimit", ""));
            preset = nonNull(container.getExtra("graphicsFpsPreset", ""));
            enabled = nonNull(container.getExtra("nativeFpsLimiterEnabled", ""));
        }
        int fps = integer(limit, 0);
        if (limit.isEmpty() && !preset.isEmpty()) {
            int index = integer(preset, -1);
            int[] oldValues = {0, 30, 60, 90, 120};
            fps = index >= 0 && index < oldValues.length ? oldValues[index] : 0;
        }
        return "0".equals(enabled) ? 0 : clampFps(fps);
    }

    public static boolean hasNpuPackInstalled(Context context) {
        if (context == null) return false;
        File root = new File(context.getFilesDir(), "fsr4");
        for (int i = 0; i <= 10; i++) {
            if (!nonEmpty(new File(root, String.format(Locale.ENGLISH, "fsr412_lite/%04d.spv", i)))) return false;
        }
        if (!nonEmpty(new File(root, "fsr412_lite/0013.spv"))
                || !nonEmpty(new File(root, "fsr412_lite/weights.bin"))
                || !(nonEmpty(new File(root, "fsr412_lite/fsr412_lite_zc_s8.wpack"))
                || nonEmpty(new File(root, "fsr412_lite/fsr412_lite_zc_i8.wpack")))) return false;
        String nativeDir = nonNull(context.getApplicationInfo().nativeLibraryDir);
        File privateJni = new File(root, "jni/arm64-v8a");
        if (!runtimePresent(nativeDir, privateJni, "libQnnHtp.so")
                || !runtimePresent(nativeDir, privateJni, "libQnnSystem.so")) return false;
        for (String version : new String[]{"81", "79"}) {
            if ((runtimePresent(nativeDir, privateJni, "libQnnHtpV" + version + "Stub.so")
                    || runtimePresent(nativeDir, privateJni, "libQairtHtpV" + version + "Stub.so"))
                    && (nonEmpty(new File(root, "adsp/libQnnHtpV" + version + "Skel.so"))
                    || nonEmpty(new File(root, "adsp/libQairtHtpV" + version + "Skel.so"))
                    || (!nativeDir.isEmpty() && nonEmpty(new File(nativeDir, "libQnnHtpV" + version + "Skel.so"))))) return true;
        }
        return false;
    }

    public static synchronized LiveCtrl readLiveCtrl(ImageFs imageFs) {
        return readLiveCtrl(imageFs, true, BACKEND_AUTO, SYNC_ASYNC, DEFAULT_SHARPNESS_PCT, 0, false);
    }
    private static LiveCtrl readLiveCtrl(ImageFs imageFs, boolean enabled, String engine, String sync,
                                         int sharpness, int fps, boolean antiThrottle) {
        return new LiveCtrl(readValues(imageFs == null ? null : getCtrlFile(imageFs)),
                enabled, engine, sync, sharpness, fps, antiThrottle);
    }
    public static boolean isLiveEnabled(ImageFs imageFs) { return readLiveCtrl(imageFs).enabled; }
    public static String readLiveEngine(ImageFs imageFs, String fallbackEngine) {
        return readLiveCtrl(imageFs, true, fallbackEngine, SYNC_ASYNC, DEFAULT_SHARPNESS_PCT, 0, false).engine;
    }
    public static String readLiveNpuSync(ImageFs imageFs, String fallbackSync) {
        return readLiveCtrl(imageFs, true, BACKEND_AUTO, fallbackSync, DEFAULT_SHARPNESS_PCT, 0, false).npuSync;
    }
    public static int readLiveSharpnessPct(ImageFs imageFs, int fallbackPct) {
        return readLiveCtrl(imageFs, true, BACKEND_AUTO, SYNC_ASYNC, fallbackPct, 0, false).sharpnessPct;
    }
    public static int readLiveFpsLimit(ImageFs imageFs, int fallbackFps) {
        return readLiveCtrl(imageFs, true, BACKEND_AUTO, SYNC_ASYNC, DEFAULT_SHARPNESS_PCT, fallbackFps, false).fpsLimit;
    }
    public static boolean readLiveAntiThrottle(ImageFs imageFs, boolean fallback) {
        return readLiveCtrl(imageFs, true, BACKEND_AUTO, SYNC_ASYNC, DEFAULT_SHARPNESS_PCT, 0, fallback).antiThrottle;
    }
    public static float readLiveThermalHeadroom(ImageFs imageFs) { return readLiveCtrl(imageFs).thermalHeadroom; }
    public static float readLiveBattTempC(ImageFs imageFs) { return readLiveCtrl(imageFs).battTempC; }

    public static synchronized void writeLiveCtrl(ImageFs imageFs, boolean enabled, String backend, String npuSync,
                                                   int sharpnessPct, int fpsLimit, boolean antiThrottle,
                                                   float thermalHeadroom, float battTempC) {
        if (imageFs == null) return;
        String b = normalizeEngine(backend);
        String content = String.format(Locale.ENGLISH,
                "enabled=%d\nbackend=%s\nengine=%s\nnpu_sync=%s\nsharpness=%.2f\nfps_limit=%d\nanti_throttle=%d\nthermal_headroom=%.3f\nbatt_temp_c=%.1f\n",
                enabled ? 1 : 0, b, b, normalizeNpuSync(npuSync), normalizeSharpnessPct(sharpnessPct) / 100.0f,
                clampFps(fpsLimit), antiThrottle ? 1 : 0, finite(thermalHeadroom, -1.0f), finite(battTempC, 0.0f));
        if (!writeBytesAtomic(content.getBytes(StandardCharsets.UTF_8), getCtrlFile(imageFs))) {
            Log.w(TAG, "Could not update live control file");
        }
    }
    public static synchronized void writeLiveCtrl(ImageFs imageFs, boolean enabled, String backend,
                                                   String npuSync, int sharpnessPct, int fpsLimit) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, enabled, backend, npuSync, sharpnessPct, fpsLimit,
                c.antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void writeLiveCtrl(ImageFs imageFs, boolean enabled, String backend,
                                                   String npuSync, int sharpnessPct) {
        writeLiveCtrl(imageFs, enabled, backend, npuSync, sharpnessPct, readLiveCtrl(imageFs).fpsLimit);
    }
    public static synchronized void writeLiveCtrl(ImageFs imageFs, boolean enabled, String engine) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, enabled, engine, c.npuSync, c.sharpnessPct, c.fpsLimit,
                c.antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void setLiveEnabled(ImageFs imageFs, boolean enabled) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, enabled, c.engine, c.npuSync, c.sharpnessPct, c.fpsLimit,
                c.antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void setLiveEngine(ImageFs imageFs, String engine) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, c.enabled, engine, c.npuSync, c.sharpnessPct, c.fpsLimit,
                c.antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void setLiveNpuSync(ImageFs imageFs, String npuSync) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, c.enabled, c.engine, npuSync, c.sharpnessPct, c.fpsLimit,
                c.antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void setLiveSharpnessPct(ImageFs imageFs, int sharpnessPct) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, c.enabled, c.engine, c.npuSync, sharpnessPct, c.fpsLimit,
                c.antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void setLiveFpsLimit(ImageFs imageFs, int fpsLimit) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, c.enabled, c.engine, c.npuSync, c.sharpnessPct, fpsLimit,
                c.antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void setLiveAntiThrottle(ImageFs imageFs, boolean antiThrottle) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, c.enabled, c.engine, c.npuSync, c.sharpnessPct, c.fpsLimit,
                antiThrottle, c.thermalHeadroom, c.battTempC);
    }
    public static synchronized void setLiveThermalSample(ImageFs imageFs, float thermalHeadroom, float battTempC) {
        LiveCtrl c = readLiveCtrl(imageFs);
        writeLiveCtrl(imageFs, c.enabled, c.engine, c.npuSync, c.sharpnessPct, c.fpsLimit,
                c.antiThrottle, thermalHeadroom, battTempC);
    }

    public static synchronized LiveStatus readLiveStatus(Context context, ImageFs imageFs,
                                                         Container container, Shortcut shortcut) {
        String mode = resolveMode(container, shortcut);
        boolean configured = !MODE_OFF.equals(mode);
        LiveCtrl c = readLiveCtrl(imageFs, configured, resolveEngine(container, shortcut),
                resolveNpuSync(container, shortcut), resolveSharpnessPct(container, shortcut),
                resolveFpsLimit(container, shortcut), resolveAntiThrottle(container, shortcut));
        boolean packReady = hasNpuPackInstalled(context);
        File statusFile = imageFs == null ? null : getStatusFile(imageFs);
        Map<String, String> status = readValues(statusFile);
        long timestamp = longNumber(status.get("ts_ms"), statusFile != null ? statusFile.lastModified() : 0L);
        long age = System.currentTimeMillis() - timestamp;
        boolean fresh = timestamp > 0L && age >= -2000L && age <= 3000L;
        boolean layerLoaded = fresh && bool(status.get("layer"), false);
        boolean enabled = configured && c.enabled;
        boolean active = enabled && fresh && bool(status.get("active"), false);
        String engine = normalizeEngine(status.containsKey("backend") ? status.get("backend") : c.engine);
        String tag = status.get("backend_tag");
        // Automatic selection reports the backend actually chosen by the native layer.
        if (!isAutoBackend(c.engine) && !c.engine.equals(engine)) {
            engine = c.engine;
            tag = backendDefaultTag(engine);
            active = false;
        }
        String reason = status.get("reason");
        String quality = status.get("quality");
        if (fresh && "unsupported_runtime".equals(reason)) {
            enabled = false; active = false; quality = "Unsupported"; tag = "Off";
        }
        else if (fresh && "layer_unavailable".equals(reason) && !c.enabled) {
            enabled = false; active = false; quality = "Unavailable"; tag = "Off";
        }
        else if (!configured) { reason = "disabled_in_container"; quality = "Off"; tag = "Off"; }
        else if (!enabled) { reason = "disabled_by_user"; quality = "Off"; tag = "Off"; }
        else if (!fresh) {
            reason = status.isEmpty() ? ((isNpuBackend(c.engine) && !packReady) ? "missing_npu_pack" : "waiting_for_game") : "idle";
            quality = "Standby";
        }
        return new LiveStatus(mode, packReady, enabled, active,
                active && bool(status.get("npu"), false) && (isNpuBackend(engine) || isAutoBackend(engine)),
                value(status, "api", "None"), quality == null ? "Standby" : quality,
                value(status, "render", ""), value(status, "output", ""), value(status, "preset", "perf"),
                integer(status.get("gpu_us"), 0), integer(status.get("htp_us"), 0),
                longNumber(status.get("dispatches"), 0L), reason == null ? "waiting_for_game" : reason,
                layerLoaded, value(status, "driver", ""), value(status, "ahb", ""),
                value(status, "npu_state", ""), value(status, "rdr2_patch", "none"), engine,
                tag, c.npuSync, c.sharpnessPct, c.antiThrottle, c.fpsLimit, c.thermalHeadroom, c.battTempC);
    }

    /**
     * Launch-only hook: call after the previous guest has stopped and the effective environment
     * is merged, before exec() of the next guest. Reusing an EnvVars instance is supported.
     * Off always restores journaled files/registry values; heartbeat mtime is not a process lock.
     * In-game toggles must use setLiveEnabled/writeLiveCtrl instead of either launch hook.
     */
    public static synchronized void prepareAndApply(Context context, ImageFs imageFs, Container container,
                                                     Shortcut shortcut, EnvVars envVars) {
        if (context == null || imageFs == null || envVars == null) return;
        restoreEnvOverlay(envVars);
        Map<String, String> before = snapshot(envVars);
        try {
            String mode = resolveMode(container, shortcut);
            boolean configured = !MODE_OFF.equals(mode);
            boolean wantDlss = configured && usesNvidiaSpoof(mode);
            boolean wantRdna4 = configured && MODE_NATIVE.equals(mode);
            String engine = resolveEngine(container, shortcut);
            String sync = resolveNpuSync(container, shortcut);
            int sharpness = resolveSharpnessPct(container, shortcut);
            int fps = resolveFpsLimit(container, shortcut);
            boolean antiThrottle = configured && resolveAntiThrottle(container, shortcut);
            File prefix = resolveWinePrefixDir(imageFs, container, envVars);
            File privateDir = new File(context.getFilesDir(), "fsr4");
            if (!privateDir.isDirectory() && !privateDir.mkdirs()) Log.w(TAG, "Could not create " + privateDir);
            envVars.put("WINLATOR_FSR4_DIR", privateDir.getAbsolutePath());
            envVars.put("DM_FSR4_DIR", privateDir.getAbsolutePath());

            // VRAM is independent of the upscaler mode and never requires a fake GPU identity.
            boolean explicitVram = applyVram(context, container, shortcut, envVars, configured);
            removeLayerFromEnv(envVars, LAYER_NAME);
            boolean layerReady = installVulkanLayer(context, imageFs);
            envVars.put("WINLATOR_FSR4_ENABLE_LAYER", layerReady ? "1" : "0");
            envVars.put("WINLATOR_FSR4_DISABLE_LAYER", layerReady ? "0" : "1");
            envVars.put("WINLATOR_FSR4_PACER_ONLY", configured && layerReady ? "0" : "1");
            envVars.put("WINLATOR_FSR4_SPOOF_DLSS", "0");
            envVars.put("WINLATOR_FSR4_GPU_SPOOF", "off");
            envVars.put("WINLATOR_FPS_LIMIT", fps);
            envVars.put("WINLATOR_FSR4_CTRL_FILE", getCtrlFile(imageFs).getAbsolutePath());
            envVars.put("WINLATOR_FSR4_STATUS_FILE", getStatusFile(imageFs).getAbsolutePath());
            envVars.put("WINLATOR_PACER_HB_FILE", getPacerHeartbeatFile(imageFs).getAbsolutePath());
            resetLaunchTelemetry(imageFs, !layerReady ? "layer_unavailable"
                    : configured ? "waiting_for_game" : "disabled_in_container", engine,
                    !layerReady ? "Unavailable" : configured ? "Standby" : "Off");
            writeLiveCtrl(imageFs, configured && layerReady, engine, sync, sharpness, fps,
                    antiThrottle, sampleThermalHeadroom(context), sampleBatteryTempC(context));
            if (layerReady) wireLayerPaths(context, imageFs, envVars);
            if (fps > 0) mergeAssignments(envVars, "DXVK_CONFIG", "dxgi.maxFrameLatency = 1", false, false);

            if (!configured || !layerReady) {
                restoreNormalDevicePrefix(context, prefix);
                updateNgxRegistry(prefix, false);
                return;
            }

            int stagedAssets = syncNpuAssets(context, privateDir);
            Set<String> installed = installBridgeDlls(context, prefix, wantDlss);
            Set<String> builtins = installBuiltinOverrideDlls(context, imageFs);
            if (!builtins.isEmpty()) prependPath(envVars, "WINEDLLPATH", getBuiltinDir(imageFs).getAbsolutePath(), ":");
            for (String dll : ALL_BRIDGE_DLLS) {
                if (!installed.contains(dll)) continue;
                String name = dll.substring(0, dll.length() - 4);
                String loadOrder = builtins.contains(dll) ? "b,n" : "n,b";
                mergeAssignments(envVars, "WINEDLLOVERRIDES", name + "=" + loadOrder, true, true);
            }
            // Native FSR does not need NGX. Never remove another component's NGX keys.
            updateNgxRegistry(prefix, !wantRdna4
                    && (installed.contains("nvngx.dll") || installed.contains("_nvngx.dll")));

            envVars.put("WINLATOR_FSR4_POWER", resolvePower(container, shortcut));
            envVars.put("WINLATOR_FSR4_BACKEND", engine);
            envVars.put("WINLATOR_FSR4_ENGINE", engine);
            envVars.put("WINLATOR_FSR4_NPU_SYNC", sync);
            envVars.put("WINLATOR_FSR4_SHARPNESS", String.format(Locale.ENGLISH, "%.2f", sharpness / 100.0f));
            envVars.put("WINLATOR_FSR4_PRESET", MODE_ULTRAPERF.equals(mode) ? "ultraperf" : "auto");
            envVars.put("WINLATOR_FSR4_ANTI_THROTTLE", antiThrottle ? "1" : "0");
            File privateJni = new File(privateDir, "jni/arm64-v8a");
            if (privateJni.isDirectory()) appendPath(envVars, "LD_LIBRARY_PATH", privateJni.getAbsolutePath(), ":");
            appendPath(envVars, "ADSP_LIBRARY_PATH", new File(privateDir, "adsp").getAbsolutePath(), ";");
            for (String path : new String[]{"/vendor/dsp/cdsp", "/vendor/lib/rfsa/adsp", "/system/lib/rfsa/adsp"}) {
                appendPath(envVars, "ADSP_LIBRARY_PATH", path, ";");
            }
            String nativeDir = nonNull(context.getApplicationInfo().nativeLibraryDir);
            if (!nativeDir.isEmpty()) appendPath(envVars, "ADSP_LIBRARY_PATH", nativeDir, ";");

            if (wantRdna4) {
                envVars.put("VKD3D_SHADER_MODEL", "6_8");
                envVars.put("WINLATOR_FSR4_GPU_SPOOF", "rdna4");
                applyGpuIdentity(envVars, "AMD Radeon RX 9070 XT", "4098", "30032", "1002", "7550");
            } else if (wantDlss) {
                envVars.put("WINLATOR_FSR4_SPOOF_DLSS", "1");
                envVars.put("WINLATOR_FSR4_GPU_SPOOF", "rtx");
                envVars.put("PROTON_ENABLE_NVAPI", "1");
                envVars.put("PROTON_FORCE_NVAPI", "1");
                envVars.put("DXVK_ENABLE_NVAPI", "1");
                envVars.put("WINE_HIDE_NVIDIA_GPU", "0");
                applyGpuIdentity(envVars, "NVIDIA GeForce RTX 2060", "4318", "7944", "10de", "1f08");
                mergeAssignments(envVars, "DXVK_CONFIG", "dxgi.hideNvidiaGpu = False", true, false);
            }
            Log.i(TAG, "NeuralScale mode=" + mode + " backend=" + engine + " assets=" + stagedAssets
                    + " bridges=" + installed.size() + " explicitVram=" + explicitVram);
        } finally {
            ENV_OVERLAYS.put(envVars, new EnvOverlay(before, snapshot(envVars)));
        }
    }

    /**
     * Glibc/PRoot launch-only hook, after the previous guest has stopped and before the next exec().
     * Never stages Android libraries, manifests, assets, or bridge DLLs.
     * Prefix changes require our recovery journals; modified foreign files/values are preserved.
     */
    public static synchronized void disableForUnsupportedRuntime(Context context, ImageFs imageFs,
                                                                  Container container, Shortcut shortcut,
                                                                  EnvVars envVars) {
        if (context == null || imageFs == null || envVars == null) return;
        restoreEnvOverlay(envVars);
        File prefix = resolveWinePrefixDir(imageFs, container, envVars);
        // PRoot may expose WINEPREFIX as a guest-absolute path rather than an Android path.
        String specified = envVars.get("WINEPREFIX");
        if (specified.startsWith("/") && !specified.startsWith(imageFs.getRootDir().getAbsolutePath() + "/")) {
            File mapped = new File(imageFs.getRootDir(), specified.substring(1));
            if (!prefix.isDirectory() && mapped.isDirectory()) prefix = mapped;
        }
        File bridgeMarker = new File(prefix, "drive_c/windows/system32/" + BRIDGE_MARKER);
        if (bridgeMarker.isFile()) restoreNormalDevicePrefix(context, prefix);
        if (new File(prefix, REGISTRY_MARKER).isFile()) updateNgxRegistry(prefix, false);
        removeLayerFromEnv(envVars, LAYER_NAME);
        Set<String> dllPaths = pathItems(envVars.get("WINEDLLPATH"), ":");
        File builtinDir = getBuiltinDir(imageFs);
        dllPaths.remove(builtinDir.getAbsolutePath());
        dllPaths.remove(new File(builtinDir, "x86_64-windows").getAbsolutePath());
        dllPaths.remove(new File(builtinDir, "aarch64-windows").getAbsolutePath());
        if (envVars.has("WINEDLLPATH")) putOrRemove(envVars, "WINEDLLPATH", String.join(":", dllPaths));
        for (String key : new ArrayList<>(snapshot(envVars).keySet())) {
            if (key.startsWith("WINLATOR_FSR4_") || "DM_FSR4_DIR".equals(key)
                    || "WINLATOR_PACER_HB_FILE".equals(key)) envVars.remove(key);
        }
        envVars.put("WINLATOR_FSR4_ENABLE_LAYER", "0");
        envVars.put("WINLATOR_FSR4_DISABLE_LAYER", "1");
        envVars.put("WINLATOR_FSR4_PACER_ONLY", "1");
        String engine = resolveEngine(container, shortcut);
        String sync = resolveNpuSync(container, shortcut);
        int sharpness = resolveSharpnessPct(container, shortcut);
        int fps = resolveFpsLimit(container, shortcut);
        writeLiveCtrl(imageFs, false, engine, sync, sharpness, fps, false, -1.0f, 0.0f);
        resetLaunchTelemetry(imageFs, "unsupported_runtime", engine, "Unsupported");
    }

    private static void resetLaunchTelemetry(ImageFs imageFs, String reason, String engine, String quality) {
        // The launch hooks run only with the previous guest stopped. A stale heartbeat must not
        // disable the normal limiter or prevent Off cleanup during an immediate restart.
        File heartbeat = getPacerHeartbeatFile(imageFs);
        try { Files.deleteIfExists(heartbeat.toPath()); }
        catch (IOException | RuntimeException e) { Log.w(TAG, "Could not clear previous pacer heartbeat"); }
        String status = "layer=0\nenabled=0\nactive=0\nnpu=0\napi=None\nquality=" + quality
                + "\nbackend=" + normalizeEngine(engine) + "\nbackend_tag="
                + ("Standby".equals(quality) ? backendDefaultTag(engine) : "Off") + "\nreason=" + reason
                + "\nts_ms=" + System.currentTimeMillis() + "\n";
        writeBytesAtomic(status.getBytes(StandardCharsets.UTF_8), getStatusFile(imageFs));
    }

    private static void wireLayerPaths(Context context, ImageFs imageFs, EnvVars env) {
        File implicit = new File(imageFs.getShareDir(), "vulkan/implicit_layer.d");
        File explicit = new File(imageFs.getShareDir(), "vulkan/explicit_layer.d");
        appendPath(env, "VK_ADD_IMPLICIT_LAYER_PATH", implicit.getAbsolutePath(), ":");
        appendPath(env, "VK_LAYER_PATH", implicit.getAbsolutePath(), ":");
        appendPath(env, "VK_LAYER_PATH", explicit.getAbsolutePath(), ":");
        // The launchers overlay this EnvVars on their defaults. Include the existing base paths.
        String openGl = env.get("OPENGL_DRIVER_DIR");
        if (!openGl.isEmpty()) appendPath(env, "LD_LIBRARY_PATH", openGl, ":");
        appendPath(env, "LD_LIBRARY_PATH", imageFs.getLibDir().getAbsolutePath(), ":");
        appendPath(env, "LD_LIBRARY_PATH", "/system/lib64", ":");
        String nativeDir = nonNull(context.getApplicationInfo().nativeLibraryDir);
        if (!nativeDir.isEmpty()) {
            appendPath(env, "LD_LIBRARY_PATH", nativeDir, ":");
            env.put("WINLATOR_FSR4_NATIVELIB_DIR", nativeDir);
        }
    }

    private static boolean applyVram(Context context, Container container, Shortcut shortcut, EnvVars env, boolean configured) {
        String driver = extra(shortcut, "graphicsDriverConfig", container == null ? "" : container.getGraphicsDriverConfig());
        String wrapper = extra(shortcut, "dxwrapperConfig", container == null ? "" : container.getDXWrapperConfig());
        int max = positive(readDelimitedConfigValue(driver, "maxDeviceMemory", ';'));
        if (max == 0) max = positive(env.get("WRAPPER_VMEM_MAX_SIZE"));
        String wrapperMemory = readDelimitedConfigValue(wrapper, "maxDeviceMemory", ',');
        // Current zero means Auto; consult the legacy key only when the current value is absent.
        int video = positive(wrapperMemory.isEmpty()
                ? readDelimitedConfigValue(wrapper, "videoMemorySize", ',') : wrapperMemory);
        boolean explicit = max > 0 || video > 0;
        int mb = max > 0 ? max : video > 0 ? video : queryDeviceAutoVramMb(context);
        if (explicit) mb = Math.max(512, Math.min(65536, mb));
        if (explicit || configured) {
            env.put("WINLATOR_FSR4_VRAM_MB", mb);
            env.put("WINLATOR_FSR4_VRAM_OVERRIDE", explicit ? "1" : "0");
        }
        if (explicit) {
            env.put("WRAPPER_VMEM_MAX_SIZE", mb);
            mergeAssignments(env, "DXVK_CONFIG", "dxgi.maxDeviceMemory = " + mb, true, false);
            mergeAssignments(env, "DXVK_CONFIG", "d3d9.maxAvailableMemory = " + mb, false, false);
        }
        return explicit;
    }

    private static void applyGpuIdentity(EnvVars env, String name, String vendor, String device, String hexVendor, String hexDevice) {
        env.put("WRAPPER_DEVICE_NAME", name);
        env.put("WRAPPER_VENDOR_ID", vendor);
        env.put("WRAPPER_DEVICE_ID", device);
        mergeAssignments(env, "DXVK_CONFIG", "dxgi.customVendorId = " + hexVendor
                + ";dxgi.customDeviceId = " + hexDevice + ";dxgi.customDeviceDesc = \"" + name + "\"", true, false);
    }

    private static int queryDeviceAutoVramMb(Context context) {
        try {
            ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager != null) {
                ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                manager.getMemoryInfo(info);
                long totalMb = info.totalMem / (1024L * 1024L);
                if (totalMb >= 4096L) return (int) Math.max(4096L, Math.min(totalMb * 3L / 4L, 32768L));
            }
        } catch (RuntimeException ignored) {}
        return 12288;
    }

    private static File resolveWinePrefixDir(ImageFs imageFs, Container container, EnvVars env) {
        String effectivePrefix = env.get("WINEPREFIX");
        if (!effectivePrefix.isEmpty()) {
            File directory = new File(effectivePrefix);
            // Bionic starts in imagefs; relative user overrides have the same base as exec().
            return directory.isAbsolute() ? directory : new File(imageFs.getRootDir(), effectivePrefix);
        }
        if (container != null && container.getRootDir() != null) return new File(container.getRootDir(), ".wine");
        String prefix = imageFs.wineprefix;
        return prefix == null || prefix.isEmpty() ? new File(imageFs.getRootDir(), "home/" + ImageFs.USER + "/.wine") : new File(prefix);
    }
    private static File getBuiltinDir(ImageFs imageFs) { return new File(imageFs.getLibDir(), "fsr4_builtin"); }

    private static boolean installVulkanLayer(Context context, ImageFs imageFs) {
        String nativeDir = nonNull(context.getApplicationInfo().nativeLibraryDir);
        if (nativeDir.isEmpty()) return false;
        File source = new File(nativeDir, LAYER_SO);
        if (!nonEmpty(source)) {
            Log.w(TAG, "Native layer missing: " + source);
            return false;
        }
        File target = new File(imageFs.getLibDir(), LAYER_SO);
        if (!sameContent(source, target) && !copyFileAtomic(source, target)) return false;
        if (!target.setReadable(true, false) || !target.setExecutable(true, false)) {
            Log.w(TAG, "Could not set Vulkan layer permissions: " + target);
        }
        String json = "{\n  \"file_format_version\": \"1.0.0\",\n  \"layer\": {\n"
                + "    \"name\": \"" + LAYER_NAME + "\",\n    \"type\": \"GLOBAL\",\n"
                + "    \"library_path\": \"" + jsonEscape(target.getAbsolutePath()) + "\",\n"
                + "    \"api_version\": \"1.3.275\",\n    \"implementation_version\": \"1\",\n"
                + "    \"description\": \"Winlator NeuralScale API bridge and upscaler layer\",\n"
                + "    \"enable_environment\": {\"WINLATOR_FSR4_ENABLE_LAYER\": \"1\"},\n"
                + "    \"disable_environment\": {\"WINLATOR_FSR4_DISABLE_LAYER\": \"1\"}\n  }\n}\n";
        File manifest = new File(imageFs.getShareDir(), "vulkan/implicit_layer.d/" + LAYER_JSON);
        if (!writeBytesAtomic(json.getBytes(StandardCharsets.UTF_8), manifest)) return false;
        // This exact filename belongs to this layer. Leave all other layer manifests intact.
        File stale = new File(imageFs.getShareDir(), "vulkan/explicit_layer.d/" + LAYER_JSON);
        if (stale.isFile() && !stale.delete()) Log.w(TAG, "Could not retire duplicate layer manifest");
        return true;
    }

    /** A per-DLL write-ahead journal replaces the unsafe all-or-nothing upstream marker. */
    private static Set<String> installBridgeDlls(Context context, File prefix, boolean includeNvapi) {
        Set<String> installed = new LinkedHashSet<>();
        File sys32 = new File(prefix, "drive_c/windows/system32");
        if (!sys32.isDirectory()) return installed;
        File marker = new File(sys32, BRIDGE_MARKER);
        Properties state = bridgeState(context.getAssets(), sys32);
        if (state == null) return installed;
        for (String dll : ALL_BRIDGE_DLLS) {
            if (!includeNvapi && "nvapi64.dll".equals(dll)) {
                restoreDll(sys32, dll, state, marker);
                continue;
            }
            byte[] bytes = readAssetBytes(context.getAssets(), "fsr4_bridge/" + dll);
            // Missing/invalid optional bridges never cause a backup, deletion, or DLL override.
            if (!isX64Pe(bytes)) continue;
            File target = new File(sys32, dll);
            File backup = new File(sys32, dll + ".wl_fsr4_orig");
            String current = fingerprint(target);
            if (current == null) continue;
            String original = state.getProperty(dll + ".original");
            String managed = state.getProperty(dll + ".installed");
            if (original != null && !current.equals(managed)
                    && !current.equals(state.getProperty(dll + ".pending")) && !current.equals(original)) {
                Log.w(TAG, "Preserving externally replaced DLL: " + target);
                continue;
            }
            if (original == null) {
                // An orphaned backup is never overwritten or guessed to be ours.
                if (Files.exists(backup.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    Log.w(TAG, "Unowned DLL backup, skipping " + dll);
                    continue;
                }
                if (!ABSENT.equals(current) && !backupFile(target, backup, current)) continue;
                original = current;
                state.setProperty(dll + ".original", original);
            }
            if (!ABSENT.equals(original) && !original.equals(fingerprint(backup))) {
                Log.w(TAG, "Missing or altered original backup, skipping " + dll);
                continue;
            }
            String desired = "file:" + digest(bytes);
            state.setProperty(dll + ".pending", desired);
            // Journal must be durable before the first replacement, including a newly introduced nvapi64.
            if (!writeProperties(state, marker)) continue;
            if (current.equals(desired) || writeBytesAtomic(bytes, target)) {
                state.setProperty(dll + ".installed", desired);
                state.remove(dll + ".pending");
                writeProperties(state, marker); // A failed final commit is recoverable via pending.
                installed.add(dll);
            }
        }
        return installed;
    }

    private static Properties bridgeState(AssetManager assets, File sys32) {
        File marker = new File(sys32, BRIDGE_MARKER);
        Properties state = readProperties(marker);
        if (state == null) return null;
        if ("2".equals(state.getProperty("version"))) return state;
        if (!state.isEmpty() && !(state.size() == 1 && state.containsKey("1"))) {
            Log.w(TAG, "Unknown bridge journal format: " + marker);
            return null;
        }
        state.clear();
        state.setProperty("version", "2");
        if (!marker.isFile()) return state;
        // Legacy migration requires BOTH the old marker and an exact packaged bridge fingerprint.
        for (String dll : ALL_BRIDGE_DLLS) {
            byte[] bytes = readAssetBytes(assets, "fsr4_bridge/" + dll);
            if (!isX64Pe(bytes)) continue;
            String desired = "file:" + digest(bytes);
            if (!desired.equals(fingerprint(new File(sys32, dll)))) continue;
            String original = fingerprint(new File(sys32, dll + ".wl_fsr4_orig"));
            if (original == null) continue;
            state.setProperty(dll + ".original", original);
            state.setProperty(dll + ".installed", desired);
        }
        return writeProperties(state, marker) ? state : null;
    }

    private static void restoreNormalDevicePrefix(Context context, File prefix) {
        File sys32 = new File(prefix, "drive_c/windows/system32");
        if (!new File(sys32, BRIDGE_MARKER).isFile()) return;
        Properties state = bridgeState(context.getAssets(), sys32);
        if (state == null) return;
        File marker = new File(sys32, BRIDGE_MARKER);
        for (String dll : ALL_BRIDGE_DLLS) restoreDll(sys32, dll, state, marker);
        if (state.size() == 1 && state.containsKey("version") && !marker.delete()) {
            Log.w(TAG, "Could not remove empty bridge journal");
        }
    }

    private static void restoreDll(File sys32, String dll, Properties state, File marker) {
        String original = state.getProperty(dll + ".original");
        if (original == null) return;
        File target = new File(sys32, dll);
        File backup = new File(sys32, dll + ".wl_fsr4_orig");
        String current = fingerprint(target);
        if (current == null) return;
        if (!current.equals(original)) {
            if (!ABSENT.equals(current) && !current.equals(state.getProperty(dll + ".installed"))
                    && !current.equals(state.getProperty(dll + ".pending"))) {
                Log.w(TAG, "DLL changed outside NeuralScale, leaving it and backup intact: " + dll);
                return;
            }
            if (ABSENT.equals(original)) {
                if (!target.delete()) return;
            } else {
                if (!original.equals(fingerprint(backup)) || !replaceFromBackup(backup, target)) {
                    Log.w(TAG, "DLL restore failed; keeping backup and journal: " + dll);
                    return;
                }
            }
        }
        state.remove(dll + ".original");
        state.remove(dll + ".installed");
        state.remove(dll + ".pending");
        if (writeProperties(state, marker) && !ABSENT.equals(original)
                && original.equals(fingerprint(backup)) && !backup.delete()) {
            Log.w(TAG, "Could not retire restored DLL backup: " + backup);
        }
    }

    private static Set<String> installBuiltinOverrideDlls(Context context, ImageFs imageFs) {
        Set<String> staged = new LinkedHashSet<>();
        File root = getBuiltinDir(imageFs);
        // The supplied bridges are AMD64 PE images, not ARM64 Windows binaries.
        File[] dirs = {root, new File(root, "x86_64-windows")};
        for (String dll : XESS_FSR_BRIDGE_DLLS) {
            byte[] bytes = readAssetBytes(context.getAssets(), "fsr4_bridge/" + dll);
            if (!isX64Pe(bytes)) continue;
            int pe = leInt(bytes, 0x3c);
            if (pe < 0x40 + WINE_BUILTIN_SIG.length) continue;
            System.arraycopy(WINE_BUILTIN_SIG, 0, bytes, 0x40, WINE_BUILTIN_SIG.length);
            boolean complete = true;
            for (File dir : dirs) complete &= writeBytesAtomic(bytes, new File(dir, dll));
            if (complete) staged.add(dll);
        }
        return staged;
    }

    private static boolean isX64Pe(byte[] bytes) {
        if (bytes == null || bytes.length < 0x80 || bytes[0] != 'M' || bytes[1] != 'Z') return false;
        int pe = leInt(bytes, 0x3c);
        return pe >= 0x40 && pe <= bytes.length - 24 && bytes[pe] == 'P' && bytes[pe + 1] == 'E'
                && bytes[pe + 2] == 0 && bytes[pe + 3] == 0
                && (bytes[pe + 4] & 255) == 0x64 && (bytes[pe + 5] & 255) == 0x86;
    }
    private static int leInt(byte[] data, int offset) {
        return (data[offset] & 255) | ((data[offset + 1] & 255) << 8)
                | ((data[offset + 2] & 255) << 16) | ((data[offset + 3] & 255) << 24);
    }

    private static final String NV_SIG_OVERRIDE_GUID = "{41FCC608-8496-4DEF-B43E-7D9BD675A6FF}";
    private static final String[][] NGX_VALUES;
    static {
        List<String[]> values = new ArrayList<>();
        for (String parent : new String[]{"Software\\NVIDIA Corporation\\Global",
                "System\\ControlSet001\\Services\\nvlddmkm", "System\\CurrentControlSet\\Services\\nvlddmkm"}) {
            values.add(new String[]{parent, NV_SIG_OVERRIDE_GUID, "hex:01"});
            values.add(new String[]{parent + "\\NGXCore", "FullPath", "\"C:\\\\windows\\\\system32\""});
            values.add(new String[]{parent + "\\NGXCore", "NGXPath", "\"C:\\\\windows\\\\system32\""});
            values.add(new String[]{parent + "\\NGXCore", "Enable", "dword:00000001"});
        }
        NGX_VALUES = values.toArray(new String[0][]);
    }

    /** Preserve original raw value lines; never remove whole NVIDIA registry trees. */
    private static void updateNgxRegistry(File prefix, boolean enable) {
        File registry = new File(prefix, "system.reg");
        File marker = new File(prefix, REGISTRY_MARKER);
        if (!registry.isFile() || Files.isSymbolicLink(registry.toPath()) || (!enable && !marker.isFile())) return;
        Properties state = readProperties(marker);
        if (state == null || (!state.isEmpty() && !"1".equals(state.getProperty("version")))) return;
        state.setProperty("version", "1");
        try {
            String text = new String(Files.readAllBytes(registry.toPath()), StandardCharsets.UTF_8);
            String oldText = text;
            Set<String> createdKeys = new LinkedHashSet<>();
            for (int i = 0; i < NGX_VALUES.length; i++) {
                String[] entry = NGX_VALUES[i];
                String id = "r" + i;
                RegLocation location = findRegistryValue(text, entry[0], entry[1]);
                String current = location.line;
                String installed = "\"" + entry[1] + "\"=" + entry[2] + "\n";
                if (enable) {
                    String before = state.getProperty(id + ".before");
                    if (before != null && !current.equals(before) && !current.equals(installed)) continue;
                    if (before == null) state.setProperty(id + ".before", current);
                    if (location.sectionStart < 0) {
                        state.setProperty(id + ".created", "1");
                        createdKeys.add(entry[0]);
                    }
                    text = replaceRegistryLine(text, entry[0], location, installed);
                } else if (state.containsKey(id + ".before")) {
                    String before = state.getProperty(id + ".before");
                    if (current.equals(installed)) text = replaceRegistryLine(text, entry[0], location, before);
                    else if (!current.equals(before)) continue; // Another component owns the current value.
                    if ("1".equals(state.getProperty(id + ".created"))) createdKeys.add(entry[0]);
                    state.remove(id + ".before");
                    state.remove(id + ".created");
                }
            }
            if (!enable) for (String key : createdKeys) text = removeEmptyRegistrySection(text, key);
            // Write-ahead for enable; for restore commit the registry before dropping its recovery data.
            if (enable && !writeProperties(state, marker)) return;
            if (!text.equals(oldText) && !writeBytesAtomic(text.getBytes(StandardCharsets.UTF_8), registry)) return;
            if (!enable && writeProperties(state, marker) && state.size() == 1 && !marker.delete()) {
                Log.w(TAG, "Could not retire NGX registry journal");
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "NGX registry update failed: " + e.getMessage());
        }
    }

    private static final class RegLocation {
        int sectionStart = -1;
        int sectionBody = -1;
        int sectionEnd = -1;
        int start = -1;
        int end = -1;
        String line = "";
    }
    private static RegLocation findRegistryValue(String text, String key, String name) {
        RegLocation result = new RegLocation();
        String header = "[" + key.replace("\\", "\\\\") + "]";
        String valueName = "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        int offset = 0;
        while (offset < text.length()) {
            int end = text.indexOf('\n', offset);
            end = end < 0 ? text.length() : end + 1;
            String line = text.substring(offset, end);
            String trimmed = line.trim();
            if (trimmed.startsWith("[")) {
                if (result.sectionStart >= 0) { result.sectionEnd = offset; break; }
                int close = trimmed.indexOf(']');
                if (close >= 0 && header.equalsIgnoreCase(trimmed.substring(0, close + 1))) {
                    result.sectionStart = offset;
                    result.sectionBody = end;
                    result.sectionEnd = text.length();
                }
            } else if (result.sectionStart >= 0 && trimmed.regionMatches(true, 0, valueName, 0, valueName.length())
                    && trimmed.indexOf('=', valueName.length()) >= 0
                    && trimmed.substring(valueName.length(), trimmed.indexOf('=', valueName.length())).trim().isEmpty()) {
                result.start = offset;
                while (line.trim().endsWith("\\") && end < text.length()) {
                    int next = text.indexOf('\n', end);
                    next = next < 0 ? text.length() : next + 1;
                    line = text.substring(end, next);
                    end = next;
                }
                result.end = end;
                result.line = text.substring(offset, end);
                if (!result.line.endsWith("\n")) result.line += "\n";
            }
            offset = end;
        }
        return result;
    }
    private static String replaceRegistryLine(String text, String key, RegLocation at, String line) {
        if (at.start >= 0) return text.substring(0, at.start) + line + text.substring(at.end);
        if (line.isEmpty()) return text;
        if (at.sectionStart >= 0) return text.substring(0, at.sectionEnd) + "\n" + line + text.substring(at.sectionEnd);
        return text + (text.endsWith("\n") ? "\n" : "\n\n") + "[" + key.replace("\\", "\\\\") + "]\n" + line;
    }
    private static String removeEmptyRegistrySection(String text, String key) {
        RegLocation at = findRegistryValue(text, key, "");
        if (at.sectionStart >= 0 && text.substring(at.sectionBody, at.sectionEnd).trim().isEmpty()) {
            return text.substring(0, at.sectionStart) + text.substring(at.sectionEnd);
        }
        return text;
    }

    private static int syncNpuAssets(Context context, File root) {
        if (!root.isDirectory() && !root.mkdirs()) return 0;
        File marker = new File(root, ".wl_fsr_pack_ver");
        String version = SHADER_PACK_VERSION;
        try { version += ":" + context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime; }
        catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        String installed = readText(marker, 4096);
        boolean refresh = installed == null || !version.equals(installed.trim());
        int[] count = {0};
        List<String> importFiles = runtimeFiles();
        boolean complete = syncAssetTree(context.getAssets(), "fsr4", root, refresh, count, importFiles);
        if (complete && refresh) writeBytesAtomic((version + "\n").getBytes(StandardCharsets.UTF_8), marker);

        File appExternal = context.getExternalFilesDir(null);
        File[] candidates = {
                new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "fsr4_npu"),
                new File(Environment.getExternalStorageDirectory(), "Winlator/fsr4_npu"),
                appExternal == null ? null : new File(appExternal, "fsr4_npu")
        };
        // Preserve upstream runtime/shader/weight overrides, limited to known packaged file paths.
        for (File candidate : candidates) {
            if (candidate == null || !candidate.isDirectory()) continue;
            for (String relative : importFiles) {
                File source = new File(candidate, relative);
                File target = new File(root, relative);
                if (nonEmpty(source) && !sameContent(source, target) && copyFileAtomic(source, target)) {
                    if (relative.endsWith(".so")) setRuntimePermissions(target);
                    count[0]++;
                }
            }
        }
        if (ensureQnnPrepareDownloaded(context, root)) count[0]++;
        return count[0];
    }

    private static final String QNN_PREPARE_URL =
            "https://github.com/REF4IK/Components-Adrenotools-/releases/download/components/libQnnHtpPrepare.so";
    private static final long QNN_PREPARE_SIZE = 87913152L;

    /** libQnnHtpPrepare.so is no longer packaged in the APK; fetch it lazily on first NeuralScale use. */
    private static boolean ensureQnnPrepareDownloaded(Context context, File root) {
        String nativeDir = nonNull(context.getApplicationInfo().nativeLibraryDir);
        if (!nativeDir.isEmpty() && nonEmpty(new File(nativeDir, "libQnnHtpPrepare.so"))) return false;

        File dir = new File(root, "jni/arm64-v8a");
        File target = new File(dir, "libQnnHtpPrepare.so");
        if (target.isFile() && target.length() == QNN_PREPARE_SIZE) return false;
        if (!dir.isDirectory() && !dir.mkdirs()) return false;

        File bundleCached = new File(context.getFilesDir(), "downloaded-assets/libQnnHtpPrepare.so");
        if (bundleCached.isFile() && bundleCached.length() == QNN_PREPARE_SIZE
                && copyFileAtomic(bundleCached, target)) {
            setRuntimePermissions(target);
            return true;
        }

        File part = new File(dir, "libQnnHtpPrepare.so.part");
        if (part.isFile() && part.length() > QNN_PREPARE_SIZE) part.delete();
        boolean ok = false;
        for (int attempt = 0; attempt < 2 && !ok; attempt++) {
            ok = Downloader.downloadFile(QNN_PREPARE_URL, part, true, (Downloader.DownloadProgressListener) null);
            if (ok && part.length() != QNN_PREPARE_SIZE) {
                Log.e(TAG, "libQnnHtpPrepare.so size mismatch: " + part.length());
                ok = false;
                if (part.length() > QNN_PREPARE_SIZE) part.delete();
            }
        }
        if (!ok) {
            Log.e(TAG, "Failed to download libQnnHtpPrepare.so");
            return false;
        }
        if (target.exists()) target.delete();
        if (!part.renameTo(target)) {
            Log.e(TAG, "Failed to install libQnnHtpPrepare.so");
            return false;
        }
        setRuntimePermissions(target);
        return true;
    }
    private static List<String> runtimeFiles() {
        List<String> names = new ArrayList<>();
        names.add("jni/arm64-v8a/libQnnHtp.so");
        names.add("jni/arm64-v8a/libQnnSystem.so");
        names.add("jni/arm64-v8a/libQnnHtpPrepare.so");
        for (String version : new String[]{"81", "79"}) {
            for (String vendor : new String[]{"Qnn", "Qairt"}) {
                names.add("jni/arm64-v8a/lib" + vendor + "HtpV" + version + "Stub.so");
                names.add("adsp/lib" + vendor + "HtpV" + version + "Skel.so");
                names.add("adsp/lib" + vendor + "HtpV" + version + ".so");
                names.add("adsp/lib" + vendor.toLowerCase(Locale.ENGLISH) + "htpv" + version + ".cat");
            }
        }
        return names;
    }
    private static boolean syncAssetTree(AssetManager assets, String assetPath, File target,
                                         boolean refresh, int[] count, List<String> importFiles) {
        try {
            String[] children = assets.list(assetPath);
            if (children != null && children.length > 0) {
                boolean complete = true;
                for (String child : children) {
                    if (!child.equals(".") && !child.equals("..") && child.indexOf('/') < 0) {
                        complete &= syncAssetTree(assets, assetPath + "/" + child, new File(target, child), refresh, count, importFiles);
                    }
                }
                return complete;
            }
            if (!assetPath.startsWith("fsr4/")) return false;
            String relative = assetPath.substring("fsr4/".length());
            if (!importFiles.contains(relative)) importFiles.add(relative);
            if (!refresh && nonEmpty(target)) return true;
            try (InputStream input = assets.open(assetPath)) {
                if (!copyStreamAtomic(input, target)) return false;
                if (target.getName().endsWith(".so")) setRuntimePermissions(target);
                count[0]++;
                return true;
            }
        } catch (IOException e) {
            Log.w(TAG, "Could not stage asset " + assetPath);
            return false;
        }
    }
    private static boolean runtimePresent(String nativeDir, File privateJni, String name) {
        return (!nativeDir.isEmpty() && nonEmpty(new File(nativeDir, name))) || nonEmpty(new File(privateJni, name));
    }
    private static void setRuntimePermissions(File file) {
        if (!file.setReadable(true, false) || !file.setExecutable(true, false)) {
            Log.w(TAG, "Could not set runtime permissions: " + file);
        }
    }

    private static final class EnvOverlay {
        final Map<String, String> before;
        final Map<String, String> after;
        EnvOverlay(Map<String, String> before, Map<String, String> after) { this.before = before; this.after = after; }
    }
    private static Map<String, String> snapshot(EnvVars env) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String key : env) result.put(key, env.get(key));
        return result;
    }
    private static void restoreEnvOverlay(EnvVars env) {
        EnvOverlay overlay = ENV_OVERLAYS.remove(env);
        if (overlay == null) return;
        Set<String> keys = new LinkedHashSet<>(overlay.before.keySet());
        keys.addAll(overlay.after.keySet());
        for (String key : keys) {
            String before = overlay.before.get(key);
            String after = overlay.after.get(key);
            if (equal(before, after)) continue;
            String current = env.has(key) ? env.get(key) : null;
            if (equal(current, after)) {
                if (before == null) env.remove(key); else env.put(key, before);
            } else if (current != null && ("DXVK_CONFIG".equals(key) || "WINEDLLOVERRIDES".equals(key))) {
                boolean dll = "WINEDLLOVERRIDES".equals(key);
                Map<String, String> oldValues = assignments(before, dll);
                Map<String, String> applied = assignments(after, dll);
                Map<String, String> now = assignments(current, dll);
                Set<String> names = new LinkedHashSet<>(oldValues.keySet());
                names.addAll(applied.keySet());
                for (String name : names) {
                    if (!equal(oldValues.get(name), applied.get(name)) && equal(now.get(name), applied.get(name))) {
                        if (oldValues.containsKey(name)) now.put(name, oldValues.get(name)); else now.remove(name);
                    }
                }
                putOrRemove(env, key, joinAssignments(now, dll));
            } else if (current != null && isPathVariable(key)) {
                String separator = "ADSP_LIBRARY_PATH".equals(key) ? ";" : ":";
                Set<String> oldPaths = pathItems(before, separator);
                Set<String> additions = pathItems(after, separator);
                additions.removeAll(oldPaths);
                Set<String> paths = pathItems(current, separator);
                paths.removeAll(additions);
                paths.addAll(oldPaths);
                putOrRemove(env, key, String.join(separator, paths));
            }
        }
    }
    private static boolean isPathVariable(String key) {
        return "LD_LIBRARY_PATH".equals(key) || "VK_LAYER_PATH".equals(key)
                || "VK_ADD_IMPLICIT_LAYER_PATH".equals(key) || "VK_INSTANCE_LAYERS".equals(key)
                || "WINEDLLPATH".equals(key) || "ADSP_LIBRARY_PATH".equals(key);
    }
    private static void mergeAssignments(EnvVars env, String key, String extra, boolean replace, boolean dll) {
        Map<String, String> values = assignments(env.get(key), dll);
        for (Map.Entry<String, String> entry : assignments(extra, dll).entrySet()) {
            if (replace || !values.containsKey(entry.getKey())) values.put(entry.getKey(), entry.getValue());
        }
        env.put(key, joinAssignments(values, dll));
    }
    private static Map<String, String> assignments(String text, boolean dll) {
        Map<String, String> result = new LinkedHashMap<>();
        // A semicolon inside a quoted DXVK device description is not a separator.
        for (String part : splitAssignments(nonNull(text))) {
            int equals = part.indexOf('=');
            if (equals <= 0) {
                if (!part.trim().isEmpty()) result.put("\u0000" + result.size(), part.trim());
                continue;
            }
            String rhs = part.substring(equals + 1).trim();
            String[] names = dll ? part.substring(0, equals).split(",") : new String[]{part.substring(0, equals)};
            for (String name : names) {
                name = name.trim();
                if (dll) {
                    name = lower(name);
                    if (name.endsWith(".dll")) name = name.substring(0, name.length() - 4);
                }
                if (!name.isEmpty()) result.put(name, rhs);
            }
        }
        return result;
    }
    private static List<String> splitAssignments(String text) {
        List<String> result = new ArrayList<>();
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' && (i == 0 || text.charAt(i - 1) != '\\')) quoted = !quoted;
            if (c == ';' && !quoted) { result.add(text.substring(start, i)); start = i + 1; }
        }
        result.add(text.substring(start));
        return result;
    }
    private static String joinAssignments(Map<String, String> values, boolean dll) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> e : values.entrySet()) {
            parts.add(e.getKey().startsWith("\u0000") ? e.getValue() : e.getKey() + (dll ? "=" : " = ") + e.getValue());
        }
        return String.join(dll ? ";" : "; ", parts);
    }
    private static void appendPath(EnvVars env, String key, String path, String separator) {
        Set<String> paths = pathItems(env.get(key), separator);
        paths.addAll(pathItems(path, separator));
        env.put(key, String.join(separator, paths));
    }
    private static void prependPath(EnvVars env, String key, String path, String separator) {
        Set<String> paths = pathItems(path, separator);
        paths.addAll(pathItems(env.get(key), separator));
        env.put(key, String.join(separator, paths));
    }
    private static Set<String> pathItems(String text, String separator) {
        Set<String> paths = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) return paths;
        // Empty components in an existing loader path mean the working directory; preserve them.
        for (String path : text.split(separator, -1)) paths.add(path);
        return paths;
    }
    private static void removeLayerFromEnv(EnvVars env, String layer) {
        if (!env.has("VK_INSTANCE_LAYERS")) return;
        Set<String> names = pathItems(env.get("VK_INSTANCE_LAYERS"), ":");
        names.remove(layer);
        putOrRemove(env, "VK_INSTANCE_LAYERS", String.join(":", names));
    }
    private static void putOrRemove(EnvVars env, String key, String value) {
        if (value.isEmpty()) env.remove(key); else env.put(key, value);
    }

    private static Properties readProperties(File file) {
        Properties properties = new Properties();
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return properties;
        if (!file.isFile() || Files.isSymbolicLink(file.toPath()) || file.length() > 1024 * 1024) return null;
        try (InputStream input = new FileInputStream(file)) {
            properties.load(input);
            return properties;
        } catch (IOException | IllegalArgumentException e) {
            Log.w(TAG, "Could not read recovery journal: " + file);
            return null;
        }
    }
    private static boolean writeProperties(Properties properties, File file) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            properties.store(bytes, "NeuralScale recovery journal; do not delete before restoring");
            return writeBytesAtomic(bytes.toByteArray(), file);
        } catch (IOException e) { return false; }
    }
    private static byte[] readAssetBytes(AssetManager assets, String path) {
        try (InputStream input = assets.open(path); ByteArrayOutputStream bytes = new ByteArrayOutputStream(131072)) {
            byte[] buffer = new byte[65536];
            int size;
            while ((size = input.read(buffer)) != -1) bytes.write(buffer, 0, size);
            return bytes.toByteArray();
        } catch (IOException e) { return null; }
    }
    private static boolean writeBytesAtomic(byte[] bytes, File target) {
        return copyStreamAtomic(new java.io.ByteArrayInputStream(bytes), target);
    }
    private static boolean copyFileAtomic(File source, File target) {
        try (InputStream input = new FileInputStream(source)) { return copyStreamAtomic(input, target); }
        catch (IOException e) { Log.w(TAG, "Could not read " + source + ": " + e.getMessage()); return false; }
    }
    private static boolean copyStreamAtomic(InputStream input, File target) {
        File temporary = null;
        try {
            File parent = target.getParentFile();
            if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) return false;
            temporary = File.createTempFile(".wl_fsr4_", ".tmp", parent);
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[65536];
                int size;
                while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
                output.getFD().sync();
            }
            replaceFile(temporary, target);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Atomic write failed for " + target + ": " + e.getMessage());
            return false;
        } finally {
            if (temporary != null && temporary.exists() && !temporary.delete()) Log.w(TAG, "Temporary file retained: " + temporary);
        }
    }
    private static void replaceFile(File source, File target) throws IOException {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
    private static boolean backupFile(File source, File backup, String expected) {
        try {
            // NOFOLLOW_LINKS preserves Wine builtin symlinks instead of overwriting their targets.
            Files.copy(source.toPath(), backup.toPath(), LinkOption.NOFOLLOW_LINKS);
            if (!Files.isSymbolicLink(backup.toPath())) {
                try (FileOutputStream output = new FileOutputStream(backup, true)) { output.getFD().sync(); }
            }
            return expected.equals(fingerprint(backup));
        } catch (IOException e) { Log.w(TAG, "Could not back up " + source + ": " + e.getMessage()); return false; }
    }
    private static boolean replaceFromBackup(File backup, File target) {
        if (!Files.isSymbolicLink(backup.toPath())) return copyFileAtomic(backup, target);
        File temporary = null;
        try {
            temporary = new File(target.getParentFile(), ".wl_fsr4_link_" + java.util.UUID.randomUUID());
            Files.createSymbolicLink(temporary.toPath(), Files.readSymbolicLink(backup.toPath()));
            replaceFile(temporary, target);
            return true;
        } catch (IOException | RuntimeException e) { return false; }
        finally { if (temporary != null) try { Files.deleteIfExists(temporary.toPath()); } catch (IOException ignored) {} }
    }
    private static String fingerprint(File file) {
        try {
            if (Files.isSymbolicLink(file.toPath())) return "link:" + Files.readSymbolicLink(file.toPath());
            if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return ABSENT;
            if (!file.isFile()) return null;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new FileInputStream(file)) {
                byte[] buffer = new byte[65536];
                int size;
                while ((size = input.read(buffer)) != -1) digest.update(buffer, 0, size);
            }
            return "file:" + hex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException | RuntimeException e) { return null; }
    }
    private static boolean sameContent(File first, File second) {
        if (!nonEmpty(first) || !nonEmpty(second) || first.length() != second.length()) return false;
        String fingerprint = fingerprint(first);
        return fingerprint != null && fingerprint.equals(fingerprint(second));
    }
    private static String digest(byte[] bytes) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }
    private static String hex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) text.append(hex[(b & 255) >>> 4]).append(hex[b & 15]);
        return text.toString();
    }
    private static String readText(File file, long maxBytes) {
        if (file == null || !file.isFile() || file.length() > maxBytes) return null;
        try { return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8); }
        catch (IOException | RuntimeException e) { return null; }
    }
    private static Map<String, String> readValues(File file) {
        Map<String, String> result = new LinkedHashMap<>();
        String text = readText(file, 65536L);
        if (text == null) return result;
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            int equals = trimmed.indexOf('=');
            if (equals > 0) result.put(lower(trimmed.substring(0, equals)), trimmed.substring(equals + 1).trim());
            else if (result.isEmpty()) result.put("enabled", trimmed);
        }
        return result;
    }
    private static String readDelimitedConfigValue(String config, String key, char separator) {
        for (String part : nonNull(config).split(java.util.regex.Pattern.quote(String.valueOf(separator)))) {
            int equals = part.indexOf('=');
            if (equals > 0 && key.equals(part.substring(0, equals).trim())) return part.substring(equals + 1).trim();
        }
        return "";
    }
    private static String extra(Shortcut shortcut, String key, String fallback) {
        String value = shortcut == null ? null : shortcut.getExtra(key, null);
        return value == null || value.trim().isEmpty() ? nonNull(fallback) : value;
    }
    private static String value(Map<String, String> values, String key, String fallback) {
        String value = values.get(key);
        return value == null ? fallback : value;
    }
    private static int integer(String value, int fallback) {
        try { return Integer.parseInt(nonNull(value).trim()); } catch (NumberFormatException e) { return fallback; }
    }
    private static long longNumber(String value, long fallback) {
        try { return Long.parseLong(nonNull(value).trim()); } catch (NumberFormatException e) { return fallback; }
    }
    private static float number(String value, float fallback) {
        try { return finite(Float.parseFloat(nonNull(value).trim()), fallback); } catch (NumberFormatException e) { return fallback; }
    }
    private static boolean bool(String value, boolean fallback) {
        switch (lower(value)) {
            case "1": case "on": case "true": return true;
            case "0": case "off": case "false": return false;
            default: return fallback;
        }
    }
    private static boolean recent(File file, long maxAgeMs) {
        if (!file.isFile()) return false;
        long age = System.currentTimeMillis() - file.lastModified();
        return age >= -2000L && age <= maxAgeMs;
    }
    private static int positive(String value) { return Math.max(0, integer(value, 0)); }
    private static int clampFps(int fps) { return Math.max(0, Math.min(1000, fps)); }
    private static boolean nonEmpty(File file) { return file.isFile() && file.length() > 0L; }
    private static float finite(float value, float fallback) { return Float.isNaN(value) || Float.isInfinite(value) ? fallback : value; }
    private static String nonNull(String text) { return text == null ? "" : text; }
    private static String lower(String text) { return nonNull(text).trim().toLowerCase(Locale.ENGLISH); }
    private static boolean equal(Object first, Object second) { return first == null ? second == null : first.equals(second); }
    private static String jsonEscape(String text) { return text.replace("\\", "\\\\").replace("\"", "\\\""); }
}
