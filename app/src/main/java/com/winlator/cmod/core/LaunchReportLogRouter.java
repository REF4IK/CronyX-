package com.winlator.cmod.core;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Routes captured output by the emitting logger's format, never by DLL names in message text. */
public final class LaunchReportLogRouter {
    /** Stable ZIP paths and viewer sections. On-device names stay flat for older reports. */
    public enum Folder {
        ROOT(""), SYSTEM("System"), RUNTIME("Runtime"), GRAPHICS("Graphics"),
        PERFORMANCE("Performance"), LOGS("Logs"), EVENTS("Events"), DIAGNOSTICS("Diagnostics");

        public final String directory;
        Folder(String directory) { this.directory = directory; }

        public static Folder of(String name) {
            switch (name) {
                case "report.json": case "report.txt": case "DIAGNOSIS.txt": return ROOT;
                case "crash.txt": case "exit-trace.txt": return DIAGNOSTICS;
            }
            for (Source source : Source.values()) {
                if (name.equals(source.fileName()) || name.equals(source.startFileName()) || name.equals(source.previousFileName()))
                    return source.folder;
            }
            throw new IllegalArgumentException("Unknown launch report file");
        }

        public static String archivePath(String name) {
            Folder folder = of(name);
            return folder == ROOT ? name : folder.directory + "/" + name;
        }
    }

    public enum Source {
        WINE("wine", Folder.RUNTIME), DXVK("dxvk", Folder.GRAPHICS), BOX64("box64", Folder.RUNTIME),
        BOX86("box86", Folder.RUNTIME), FEX("fex", Folder.RUNTIME), VKD3D("vkd3d", Folder.GRAPHICS),
        MESA("mesa", Folder.GRAPHICS), AUDIO("audio", Folder.LOGS), GAME("game", Folder.LOGS),
        PROCESS("process", Folder.LOGS), APP("app", Folder.LOGS), CROSS86("cross86", Folder.RUNTIME),
        INPUT("input", Folder.LOGS), DISPLAY("display", Folder.GRAPHICS), UPSCALING("upscaling", Folder.GRAPHICS),
        ERRORS("errors", Folder.DIAGNOSTICS), PERFORMANCE("performance", Folder.PERFORMANCE),
        TIMELINE("timeline", Folder.EVENTS), PROCESSES("processes", Folder.EVENTS), WINDOWS("windows", Folder.EVENTS),
        MODULES("modules", Folder.EVENTS), SHUTDOWN("shutdown", Folder.EVENTS), CAPTURE("capture", Folder.DIAGNOSTICS),
        METRICS("performance", Folder.PERFORMANCE, "elapsedMs,metric,value"),
        FRAMETIME("frametime", Folder.PERFORMANCE, "elapsedMs,intervalMs"),
        DEVICE("device", Folder.SYSTEM), GRAPHICS("graphics", Folder.GRAPHICS), CONFIGURATION("configuration", Folder.RUNTIME);

        private final String stem;

        final String header;
        private final Folder folder;
        Source(String stem, Folder folder) { this(stem, folder, null); }
        Source(String stem, Folder folder, String header) { this.stem = stem; this.folder = folder; this.header = header; }
        public String fileName() { return stem + (header != null ? ".csv" : this == DEVICE || this == GRAPHICS || this == CONFIGURATION ? ".txt" : ".log"); }
        public String previousFileName() { return stem + (header != null ? "-previous.csv" : "-previous.log"); }
        public String startFileName() { return stem + (header != null ? "-start.csv" : "-start.log"); }
    }

    private static final Pattern ANSI = Pattern.compile("\u001b\\[[0-?]*[ -/]*[@-~]");
    private static final Pattern WINE = Pattern.compile(
            "^(?:[0-9]{1,12}\\.[0-9]{1,9}:)?(?:[0-9a-fA-F]{1,16}:){1,3}(?:trace|warn|err|fixme|info|debug):([\\w.-]+):",
            Pattern.CASE_INSENSITIVE);
    // DXVK Logger::emitMsg emits these prefixes through __wine_dbg_output, including generic
    // device/capability lines with no 'DXVK' in their body. No file-path substring guessing.
    private static final Pattern DXVK = Pattern.compile("^(?:trace: |debug: |info:  |warn:  |err:   )");
    // FEX Windows/Common/Logging.cpp: <level> <hex thread id> <message>.
    private static final Pattern FEX_WINDOWS = Pattern.compile("^[AEDI] [0-9a-fA-F]{1,8} ");
    private static final Pattern BOX64 = prefix("box64|box32|wowbox64");
    private static final Pattern BOX86 = prefix("box86");
    private static final Pattern CROSS86 = prefix("cross86");
    private static final Pattern INPUT = prefix("GameRumble|CmodInput|XInput|GameInput");
    private static final Pattern DISPLAY = prefix("Wayland|WaylandSession|WaylandCompositor|VulkanRenderer|GLRenderer|ASurfaceRenderer|XServerDisplayActivity");
    private static final Pattern UPSCALING = prefix("NeuralScale|Fsr4NpuManager|FSR4|LSFG|FrameGen");
    private static final Pattern FEX = prefix("fex(?:core|[- ]emu)?|(?:lib)?(?:wow64|arm64ec)fex");
    private static final Pattern VKD3D = prefix("vkd3d(?:-proton|-shader)?");
    private static final Pattern MESA = prefix("mesa(?:-vulkan)?|turnip|zink|libGL|libEGL|MESA-LOADER");
    private static final Pattern AUDIO = prefix("pulseaudio|pulse|alsa|ALSA lib|AAudio|OpenAL");
    private static final Pattern WINE_PLAIN = Pattern.compile("^(?:wine|wineserver)(?::|\\s|$)", Pattern.CASE_INSENSITIVE);
    private final Map<Long, Source> previous = new LinkedHashMap<Long, Source>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Source> entry) { return size() > 32; }
    };

    private static Pattern prefix(String names) {
        return Pattern.compile("^(?:\\[(?:" + names + ")\\]|(?:" + names + ")(?::|\\s|$))", Pattern.CASE_INSENSITIVE);
    }

    public Source source(long streamId, String line) {
        String text = line.indexOf('\u001b') < 0 ? line : ANSI.matcher(line).replaceAll("");
        int start = 0;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        Source source = explicitSource(text.substring(start));
        if (source == null) {
            Source last = previous.get(streamId);
            // Only a visibly indented/empty continuation inherits its pipe's previous source.
            // stdout, stderr and different processes must never share continuation state.
            if (last != null && (text.isEmpty() || Character.isWhitespace(text.charAt(0))
                    || (last == Source.FEX && text.startsWith("A ")))) source = last;
            else source = Source.PROCESS;
        }
        previous.put(streamId, source);
        return source;
    }

    private static Source explicitSource(String text) {
        Matcher wine = WINE.matcher(text);
        if (wine.find()) {
            String channel = wine.group(1).toLowerCase(Locale.ROOT);
            if (channel.startsWith("vkd3d") || channel.startsWith("d3d12_")) return Source.VKD3D;
            if (channel.equals("box64") || channel.equals("wowbox64") || channel.equals("box32")) return Source.BOX64;
            if (channel.equals("box86")) return Source.BOX86;
            if (channel.equals("cross86")) return Source.CROSS86;
            if (channel.equals("xinput") || channel.equals("dinput")) return Source.INPUT;
            if (channel.equals("waylanddrv") || channel.equals("x11drv")) return Source.DISPLAY;
            if (channel.equals("fex") || channel.equals("fexcore") || channel.endsWith("64fex")) return Source.FEX;
            if (channel.equals("dxvk")) return Source.DXVK;
            if (channel.equals("debugstr")) {
                // OutputDebugString is a game message unless it explicitly names a component.
                String message = text.substring(wine.end());
                if (message.startsWith("OutputDebugStringA ") || message.startsWith("OutputDebugStringW "))
                    message = message.substring(message.indexOf(' ') + 1);
                message = message.trim();
                if (message.startsWith("\"")) message = message.substring(1);
                Source nested = taggedSource(message);
                return nested != null ? nested : Source.GAME;
            }
            return Source.WINE;
        }
        Source source = taggedSource(text);
        if (source != null) return source;
        if (DXVK.matcher(text).find()) return Source.DXVK;
        if (FEX_WINDOWS.matcher(text).find()) return Source.FEX;
        if (WINE_PLAIN.matcher(text).find()) return Source.WINE;
        return null;
    }

    static Source taggedSource(String text) {
        if (CROSS86.matcher(text).find()) return Source.CROSS86;
        if (INPUT.matcher(text).find()) return Source.INPUT;
        if (DISPLAY.matcher(text).find()) return Source.DISPLAY;
        if (UPSCALING.matcher(text).find()) return Source.UPSCALING;
        if (BOX64.matcher(text).find()) return Source.BOX64;
        if (BOX86.matcher(text).find()) return Source.BOX86;
        if (FEX.matcher(text).find()) return Source.FEX;
        if (VKD3D.matcher(text).find()) return Source.VKD3D;
        if (MESA.matcher(text).find()) return Source.MESA;
        if (AUDIO.matcher(text).find()) return Source.AUDIO;
        if (text.startsWith("[DXVK]") || text.startsWith("DXVK:")) return Source.DXVK;
        return null;
    }
}
