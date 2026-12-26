package com.winlator.cmod.core;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.system.Os;
import android.system.OsConstants;
import android.view.Display;

import com.winlator.cmod.BuildConfig;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** Confined to the sampler thread except for the frame counter. Never requires a visible HUD. */
final class LaunchDiagnostics {
    private static final long MIB = 1024L * 1024;
    private final Context app;
    private final SensorReader sensors = new SensorReader();
    private final AtomicLong frames = new AtomicLong();
    private long previousFrames, previousTime, previousCpu;
    private String guestPid, guestTicks;
    private final Map<String, String> tracked = new HashMap<>(), sources = new HashMap<>();
    private final List<String> processes = new ArrayList<>();
    void guest(int pid, String ticks) {
        guestPid = String.valueOf(pid); guestTicks = ticks;
        if (!ticks.isEmpty()) tracked.put(guestPid, ticks);
    }

    List<String> takeProcesses() {
        List<String> result = new ArrayList<>(processes);
        processes.clear();
        return result;
    }

    Map<String, String> sensorChanges() {
        Map<String, String> changed = new LinkedHashMap<>();
        sensors.reportSources().forEach((key, value) -> {
            if (!value.equals(sources.put(key, value))) changed.put(key, value);
        });
        return changed;
    }

    private static Long kib(String file, String name) {
        return optional(() -> Long.parseLong(field(file, name).split("\\s+")[0]));
    }

    // Restrict procfs sampling to visible descendants of a known launcher, retaining start
    // ticks across reparenting. Never read command lines or another application's environment.
    private void sampleTree(Map<String, Number> values) {
        if (tracked.isEmpty()) return;
        String[] visible = new File("/proc").list();
        if (visible == null) return;
        Map<String, List<String>> children = new HashMap<>();
        for (String pid : visible) {
            if (pid.isEmpty() || !Character.isDigit(pid.charAt(0))) continue;
            String parent = field("/proc/" + pid + "/status", "PPid");
            if (parent != null) children.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(pid);
        }
        List<String> pending = new ArrayList<>(tracked.keySet());
        Map<String, String> found = new HashMap<>();
        long total = 0, readable = 0;
        for (int i = 0; i < pending.size() && found.size() < 128; i++) {
            String pid = pending.get(i);
            if (found.containsKey(pid)) continue;
            String ticks = LaunchReportManager.processStartTicks(pid);
            if (ticks.isEmpty() || tracked.containsKey(pid) && !ticks.equals(tracked.get(pid))) continue;
            String path = "/proc/" + pid + "/status";
            Long rss = kib(path, "VmRSS");
            String row = "Linux pid=" + pid + " name=" + field(path, "Name") + " state=" + field(path, "State")
                    + " threads=" + field(path, "Threads") + " rssKiB=" + rss;
            if (!ticks.equals(LaunchReportManager.processStartTicks(pid))) continue;
            processes.add(row);
            found.put(pid, ticks);
            if (rss != null) { total += rss; readable++; }
            if (children.containsKey(pid)) pending.addAll(children.get(pid));
        }
        for (String pid : tracked.keySet()) if (!found.containsKey(pid)) processes.add("Linux no longer observed pid=" + pid);
        tracked.clear(); tracked.putAll(found);
        values.put("guestTreeProcesses", found.size());
        values.put("guestTreeRssReadable", readable);
        values.put("guestTreeRssKiB", readable == 0 ? null : total);
    }
    private final int cores = Math.min(32, Runtime.getRuntime().availableProcessors());

    LaunchDiagnostics(Context app) { this.app = app; }
    void frame() { frames.incrementAndGet(); }
    void close() { sensors.closeCounters(); }

    private static <T> T optional(Supplier<T> read) {
        try { return read.get(); }
        catch (RuntimeException | LinkageError unavailable) { return null; }
    }

    private static String field(String path, String key) {
        try (BufferedReader in = new BufferedReader(new FileReader(path))) {
            for (int i = 0; i < 128; i++) {
                String line = in.readLine();
                if (line == null) break;
                if (key == null) return line.trim();
                int colon = line.indexOf(':');
                if (colon > 0 && key.equals(line.substring(0, colon).trim())) return line.substring(colon + 1).trim();
            }
        } catch (Exception ignored) { }
        return null;
    }

    private ActivityManager.MemoryInfo memory() {
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        app.getSystemService(ActivityManager.class).getMemoryInfo(info);
        return info;
    }

    Map<String, String> device() {
        Map<String, String> d = new LinkedHashMap<>();
        d.put("app.build", BuildConfig.BUILD_TYPE);
        d.put("app.64bit", String.valueOf(android.os.Process.is64Bit()));
        d.put("device.soc", Build.VERSION.SDK_INT >= 31 ? Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL : Build.HARDWARE);
        d.put("board", Build.BOARD);
        d.put("build", Build.DISPLAY);
        d.put("securityPatch", Build.VERSION.SECURITY_PATCH);
        d.put("kernel", optional(() -> Os.uname().release + " " + Os.uname().machine));
        d.put("pageBytes", optional(() -> String.valueOf(Os.sysconf(OsConstants._SC_PAGESIZE))));
        d.put("cpu.available", String.valueOf(cores));
        d.put("cpu.allowed", field("/proc/self/status", "Cpus_allowed_list"));
        d.put("cpu.features", field("/proc/cpuinfo", "Features"));
        for (int i = 0; i < cores; i++) {
            d.put("cpu." + i + ".maxKHz", field(SystemSensorPaths.cpuMaxFreqPath(i), null));
            d.put("cpu." + i + ".cluster", field("/sys/devices/system/cpu/cpu" + i + "/topology/cluster_id", null));
        }
        ActivityManager.MemoryInfo mem = optional(this::memory);
        if (mem != null) {
            d.put("ram.totalMiB", String.valueOf(mem.totalMem / MIB));
            d.put("ram.availableMiB", String.valueOf(mem.availMem / MIB));
            d.put("ram.lowThresholdMiB", String.valueOf(mem.threshold / MIB));
        }
        d.put("heap.limitMiB", String.valueOf(Runtime.getRuntime().maxMemory() / MIB));
        d.put("swap.totalKiB", field("/proc/meminfo", "SwapTotal"));
        d.put("memory.zram", field("/sys/block/zram0/mm_stat", null));
        d.put("storage.totalMiB", optional(() -> String.valueOf(app.getFilesDir().getTotalSpace() / MIB)));
        d.put("storage.availableMiB", optional(() -> String.valueOf(app.getFilesDir().getUsableSpace() / MIB)));
        d.put("power.save", optional(() -> String.valueOf(app.getSystemService(PowerManager.class).isPowerSaveMode())));
        if (Build.VERSION.SDK_INT >= 28) d.put("background.restricted", optional(() -> String.valueOf(app.getSystemService(ActivityManager.class).isBackgroundRestricted())));
        d.put("display.dpi", String.valueOf(app.getResources().getDisplayMetrics().densityDpi));
        Display screen = optional(() -> app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY));
        d.put("display.active", optional(() -> screen.getMode().toString()));
        d.put("display.modes", optional(() -> java.util.Arrays.toString(screen.getSupportedModes())));
        return d;
    }

    Map<String, String> graphics() {
        Map<String, String> g = new LinkedHashMap<>();
        g.put("host.gles", optional(() -> app.getSystemService(ActivityManager.class).getDeviceConfigurationInfo().getGlEsVersion()));
        FeatureInfo[] features = optional(() -> app.getPackageManager().getSystemAvailableFeatures());
        if (features != null) for (FeatureInfo f : features) if (PackageManager.FEATURE_VULKAN_HARDWARE_VERSION.equals(f.name))
            g.put("host.vulkan", (f.version >>> 22) + "." + ((f.version >>> 12) & 1023) + "." + (f.version & 4095));
        g.put("host.gpu", optional(GPUInformation::getRenderer));
        g.put("host.driver", optional(GPUInformation::getVersion));
        g.put("host.vendor", optional(() -> "0x" + Integer.toHexString(GPUInformation.getVendorID())));
        g.put("host.heap0MiB", optional(() -> String.valueOf(GPUInformation.getMemorySize())));
        String[] extensions = optional(GPUInformation::enumerateExtensions);
        if (extensions != null) for (int i = 0; i < Math.min(extensions.length, 512); i++) g.put("extension." + i, extensions[i]);
        return g;
    }

    Map<String, Number> sample() {
        Map<String, Number> m = new LinkedHashMap<>();
        long now = SystemClock.elapsedRealtime(), cpu = android.os.Process.getElapsedCpuTime(), count = frames.get();
        long interval = now - previousTime;
        if (previousTime > 0 && interval > 0) {
            m.put("appCpuPctOneCore", (cpu - previousCpu) * 100f / interval);
            if (previousFrames > 0) {
                long delta = count - previousFrames;
                m.put("windowUpdatesPerSec", delta * 1000f / interval);
                m.put("meanUpdateMs", delta > 0 ? (float) interval / delta : null);
            }
        }
        previousFrames = count; previousTime = now; previousCpu = cpu;
        ActivityManager.MemoryInfo mem = optional(this::memory);
        if (mem != null) {
            m.put("freeRamMiB", mem.availMem / MIB);
            m.put("usedRamMiB", (mem.totalMem - mem.availMem) / MIB);
            m.put("lowMemory", mem.lowMemory ? 1 : 0);
        }
        m.put("appRssKiB", optional(() -> Long.parseLong(field("/proc/self/status", "VmRSS").split("\\s+")[0])));
        m.put("appSwapKiB", kib("/proc/self/status", "VmSwap"));
        m.put("appPeakRssKiB", kib("/proc/self/status", "VmHWM"));
        m.put("appThreads", kib("/proc/self/status", "Threads"));
        m.put("swapFreeKiB", kib("/proc/meminfo", "SwapFree"));
        m.put("cachedKiB", kib("/proc/meminfo", "Cached"));
        sampleTree(m);
        if (guestTicks != null && !guestTicks.isEmpty()) {
            Long rss = optional(() -> Long.parseLong(field("/proc/" + guestPid + "/status", "VmRSS").split("\\s+")[0]));
            if (guestTicks.equals(LaunchReportManager.processStartTicks(guestPid))) m.put("guestLauncherRssKiB", rss);
            else guestTicks = null;
        }
        m.put("nativeHeapMiB", Debug.getNativeHeapAllocatedSize() / MIB);
        Runtime rt = Runtime.getRuntime();
        m.put("javaHeapMiB", (rt.totalMemory() - rt.freeMemory()) / MIB);
        if (Build.VERSION.SDK_INT >= 29) m.put("thermalStatus", optional(() -> app.getSystemService(PowerManager.class).getCurrentThermalStatus()));
        Intent b = optional(() -> app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
        if (b != null) {
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level >= 0 && scale > 0) m.put("batteryPct", 100f * level / scale);
            if (b.hasExtra(BatteryManager.EXTRA_TEMPERATURE)) m.put("batteryC", b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f);
            m.put("plugged", b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0));
            Integer current = optional(() -> app.getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW));
            int mv = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
            if (current != null && current != Integer.MIN_VALUE && current != 0 && mv > 0) m.put("batteryNetW", current * (double) mv / 1e9);
        }
        for (int i = 0; i < cores; i++) {
            String khz = field(SystemSensorPaths.cpuCurFreqPath(i), null);
            m.put("cpu" + i + "MHz", optional(() -> Integer.parseInt(khz) / 1000));
        }
        m.put("cpuSensorC", optional(() -> sensors.reportTemperature(false)));
        m.put("gpuSensorC", optional(() -> sensors.reportTemperature(true)));
        m.put("gpuPct", optional(() -> SensorReader.parsePercent(sensors.getGpuLoad())));
        m.put("gpuMHz", optional(sensors::reportGpuMHz));
        return m;
    }
}
