package com.winlator.cmod.xenvironment.components;

import android.app.Service;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.winlator.cmod.box86_64.Box86_64Preset;
import com.winlator.cmod.box86_64.Box86_64PresetManager;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.contents.ContentProfile;
import com.winlator.cmod.contents.ContentsManager;
import com.winlator.cmod.core.Callback;
import com.winlator.cmod.core.Cross86WineRegistry;
import com.winlator.cmod.cross86.Cross86PresetManager;
import com.winlator.cmod.core.DefaultVersion;
import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.Fsr4NpuManager;
import com.winlator.cmod.core.GPUInformation;
import com.winlator.cmod.core.ProcessHelper;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.core.WineInfo;
import com.winlator.cmod.fexcore.FEXCorePresetManager;
import com.winlator.cmod.xconnector.UnixSocketConfig;
import com.winlator.cmod.xenvironment.ImageFs;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

public class BionicProgramLauncherComponent extends GuestProgramLauncherComponent {
    private String guestExecutable;
    private static int pid = -1;
    private WineProcessLaunchBarrier.Info launchIdentity;
    private String[] bindingPaths;
    private EnvVars envVars;
    private WineInfo wineInfo;
    private boolean waylandMode;
    private String box64Preset = Box86_64Preset.COMPATIBILITY;
    private Callback<Integer> terminationCallback;
    private static final Object lock = new Object();
    private boolean wow64Mode = true;
    private final ContentsManager contentsManager;
    private final ContentProfile wineProfile;
    private Container container;
    private final Shortcut shortcut;

    public void setWineInfo(WineInfo wineInfo) {
        this.wineInfo = wineInfo;
    }
    public WineInfo getWineInfo() {
        return this.wineInfo;
    }

    public void setWaylandMode(boolean waylandMode) {
        this.waylandMode = waylandMode;
    }

    public boolean isWaylandMode() {
        return waylandMode;
    }

    public static File getWaylandRuntimeDir(Context context) {
        return new File(context.getFilesDir(), ".wayland-rt");
    }

    private boolean prepareWaylandRuntime() {
        Context context = environment.getContext();
        File runtimeDir = getWaylandRuntimeDir(context);
        if (!runtimeDir.isDirectory() && !runtimeDir.mkdirs()) {
            Log.e("BionicProgramLauncherComponent", "wayland: cannot create " + runtimeDir);
            return false;
        }
        File keymap = new File(runtimeDir, "keymap.xkb");
        if (!keymap.isFile()) {
            File tmp = new File(runtimeDir, "keymap.xkb.part");
            try {
                com.winlator.cmod.core.FileUtils.copy(context, "wayland/keymap.xkb", tmp);
                if (!tmp.renameTo(keymap)) tmp.delete();
            } catch (Exception e) {
                Log.e("BionicProgramLauncherComponent", "wayland: keymap extract failed", e);
                tmp.delete();
            }
        }
        if (!keymap.isFile()) {
            Log.e("BionicProgramLauncherComponent", "wayland: keymap extraction failed");
            return false;
        }
        File wineRoot = new File(environment.getImageFs().getWinePath());
        if (!com.winlator.cmod.runtime.display.wayland.WineWaylandSupport.writeManifests(wineRoot)) {
            Log.e("BionicProgramLauncherComponent", "wayland: no Turnip manifests written under " + wineRoot);
            return false;
        }
        File socket = new File(runtimeDir, "wayland-0");
        long deadline = System.currentTimeMillis() + 8000;
        while (!socket.exists() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(25); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        if (!socket.exists()) {
            Log.e("BionicProgramLauncherComponent", "wayland: socket not present after 8 s; guest launch cancelled");
            return false;
        }
        return true;
    }

    private static void applyWaylandEnv(Context context, ImageFs imageFs, EnvVars envVars, String imageLibPath) {
        envVars.remove("DISPLAY");
        envVars.put("WAYLAND_DISPLAY", "wayland-0");
        envVars.put("XDG_RUNTIME_DIR", getWaylandRuntimeDir(context).getPath());
        String wineLibPath = imageFs.getWinePath() + "/lib";
        String currentLibPath = envVars.get("LD_LIBRARY_PATH");
        envVars.put("LD_LIBRARY_PATH", wineLibPath + ":" + (currentLibPath.isEmpty() ? imageLibPath : currentLibPath));

        File guestDeps = new File(wineLibPath, "wayland-x86_64");
        if (guestDeps.isDirectory()) {
            String current = envVars.get("BOX64_LD_LIBRARY_PATH");
            envVars.put("BOX64_LD_LIBRARY_PATH", current.isEmpty() ? guestDeps.getPath() : guestDeps.getPath() + ":" + current);
        }
    }

    public Container getContainer() { return this.container; }
    public void setContainer(Container container) { this.container = container; }

    @Override
    protected boolean isProotLaunch() {
        return false;
    }

    private void extractBox86_64Files() {
        ImageFs imageFs = environment.getImageFs();
        Context context = environment.getContext();

        // Fallback to default if the shared preference is not set or is empty
        String box64Version = container.getBox64Version();

        if (shortcut != null)
            box64Version = shortcut.getExtra("box64Version", shortcut.container.getBox64Version());

        Log.d("BionicProgramLauncherComponent", "box64Version: " + box64Version);

        File rootDir = imageFs.getRootDir();

        if (!box64Version.equals(container.getExtra("box64Version"))) {
            ContentProfile profile = contentsManager.getProfileByEntryName("box64-" + box64Version);
            if (profile != null)
                contentsManager.applyContent(profile);
            else
                TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, "box86_64/box64-" + box64Version + ".tzst", rootDir);
            container.putExtra("box64Version", box64Version);
            container.saveData();
        }

        // Set execute permissions for box64 just in case
        File box64File = new File(rootDir, "/usr/bin/box64");
        if (box64File.exists()) {
            FileUtils.chmod(box64File, 0755);
        }
    }


    private void extractEmulatorsDlls() {
        Context context = environment.getContext();
        File rootDir = environment.getImageFs().getRootDir();
        File system32dir = new File(rootDir + "/home/xuser/.wine/drive_c/windows/system32");
        boolean containerDataChanged = false;

        String wowbox64Version = container.getBox64Version();
        String fexcoreVersion = container.getFEXCoreVersion();
        String cross86Version = container.getCross86Version();
        String effectiveEmulator = container.getEmulator();
        boolean unixLibsEnabled = container.isUseUnixLibs();

        if (shortcut != null) {
            wowbox64Version = shortcut.getExtra("box64Version", shortcut.container.getBox64Version());
            fexcoreVersion = shortcut.getExtra("fexcoreVersion", shortcut.container.getFEXCoreVersion());
            cross86Version = shortcut.getExtra("cross86Version", shortcut.container.getCross86Version());
            effectiveEmulator = shortcut.getExtra("emulator", shortcut.container.getEmulator());
            unixLibsEnabled = "1".equals(shortcut.getExtra("useUnixLibs", unixLibsEnabled ? "1" : "0"));
        }

        Log.d("BionicProgramLauncherComponent", "box64Version in use: " + wowbox64Version);
        Log.d("BionicProgramLauncherComponent", "fexcoreVersion in use: " + fexcoreVersion);
        Log.d("BionicProgramLauncherComponent", "useUnixLibs=" + unixLibsEnabled);

        if (!wowbox64Version.equals(container.getExtra("box64Version"))) {
            ContentProfile profile = contentsManager.getProfileByEntryName("wowbox64-" + wowbox64Version);
            if (profile != null)
                contentsManager.applyContent(profile);
            else
                TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, environment.getContext(), "wowbox64/wowbox64-" + wowbox64Version + ".tzst", system32dir);
            container.putExtra("box64Version", wowbox64Version);
            containerDataChanged = true;
        }

        if (!fexcoreVersion.equals(container.getExtra("fexcoreVersion"))) {
            Log.d("BionicProgramLauncherComponent", "Loading FEXCore: version=" + fexcoreVersion);
            ContentProfile profile = contentsManager.getProfileByEntryName("fexcore-" + fexcoreVersion);
            if (profile != null) {
                contentsManager.applyContent(profile);
            } else {
                // 2611 ships as a rootfs archive (DLLs + unixlib .so); older builds are flat DLLs for system32.
                File fexDest = "2611".equals(fexcoreVersion) ? rootDir : system32dir;
                TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, environment.getContext(), "fexcore/fexcore-" + fexcoreVersion + ".tzst", fexDest);
            }
            container.putExtra("fexcoreVersion", fexcoreVersion);
            containerDataChanged = true;
        } else {
            Log.d("BionicProgramLauncherComponent", "FEXCore already loaded for launch: version=" + fexcoreVersion);
        }

        // Cross86 uses Wine's ARM64EC and WoW64 host-DLL interfaces.
        File cross86Wow64 = new File(system32dir, "cross86-wow64.dll");
        File cross86Arm64ec = new File(system32dir, "cross86-arm64ec.dll");
        if ("cross86".equalsIgnoreCase(effectiveEmulator)
                && (!cross86Version.equals(container.getExtra("cross86Version"))
                || cross86Wow64.length() == 0 || cross86Arm64ec.length() == 0)) {
            Log.d("BionicProgramLauncherComponent", "Loading Cross86: version=" + cross86Version);
            ContentProfile profile = contentsManager.getProfileByEntryName("cross86-" + cross86Version);
            if (profile != null) {
                if (!contentsManager.applyContent(profile)) {
                    throw new IllegalStateException("Failed to apply Cross86 " + cross86Version);
                }
            } else {
                if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context,
                        "cross86/cross86-" + cross86Version + ".tzst", system32dir)) {
                    throw new IllegalStateException("Failed to extract Cross86 " + cross86Version);
                }
            }
            if (cross86Wow64.length() == 0 || cross86Arm64ec.length() == 0) {
                throw new IllegalStateException("Cross86 " + cross86Version + " is missing translator DLLs");
            }
            container.putExtra("cross86Version", cross86Version);
            containerDataChanged = true;
        }

        Cross86WineRegistry.reconcile(new File(rootDir, "home/xuser/.wine"),
                "cross86".equalsIgnoreCase(effectiveEmulator));

        // Re-stamp the shared FEX unixlib .so slot to match the DLLs above.
        // Done UNCONDITIONALLY so the shared slot always agrees with the effective
        // FEXCore version and the user's toggle choice.
        reconcileFexUnixlib(fexcoreVersion, unixLibsEnabled);

        if (containerDataChanged) container.saveData();
    }

    // The FEX unixlib .so names we own.
    private static final String[] FEX_UNIXLIB_SO_NAMES = {
            "libarm64ecfex.so", "libwow64fex.so"
    };

    /**
     * Materialize the effective FEXCore version's native unixlib completely:
     * the shared {@code <rootfs>/usr/lib/wine/aarch64-unix/} slot must equal
     * that version's {@code .so}, or be EMPTY when the version is DLL-only
     * or the user has disabled UnixLibs via the toggle.
     *
     * Done fresh each launch so the .dll (system32) and .so (shared slot) stay
     * matched to a single FEXCore version and the user's preference.
     */
    private void reconcileFexUnixlib(String fexcoreVersion, boolean unixLibsEnabled) {
        Context context = environment.getContext();
        File rootDir = environment.getImageFs().getRootDir();
        File soDir = new File(rootDir, "usr/lib/wine/aarch64-unix");
        try {
            if (!soDir.exists()) soDir.mkdirs();

            ContentProfile profile = contentsManager.getProfileByEntryName("fexcore-" + fexcoreVersion);
            boolean bundled2611 = profile == null && "2611".equals(fexcoreVersion);
            boolean copied = false;

            if (unixLibsEnabled && bundled2611) {
                // The bundled 2611 archive carries its unixlibs and is extracted to the rootfs.
                File soA = new File(soDir, FEX_UNIXLIB_SO_NAMES[0]);
                File soB = new File(soDir, FEX_UNIXLIB_SO_NAMES[1]);
                if (!soA.isFile() || !soB.isFile()) {
                    TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, "fexcore/fexcore-2611.tzst", rootDir);
                }
                copied = soA.isFile() && soB.isFile();
                if (copied) {
                    FileUtils.chmod(soA, 0755);
                    FileUtils.chmod(soB, 0755);
                }
            } else {
                // DLL-only versions (or UnixLibs disabled): the shared slot must be empty.
                for (String name : FEX_UNIXLIB_SO_NAMES) {
                    File stale = new File(soDir, name);
                    if (stale.exists()) stale.delete();
                }
                if (unixLibsEnabled && profile != null && profile.fileList != null) {
                    File installDir = ContentsManager.getInstallDir(context, profile);
                    for (ContentProfile.ContentFile cf : profile.fileList) {
                        String base = new File(cf.target).getName();
                        if (base.equals("libarm64ecfex.so") || base.equals("libwow64fex.so")) {
                            File src = new File(installDir, cf.source);
                            if (src.exists()) {
                                File dst = new File(soDir, base);
                                FileUtils.copy(src, dst);
                                FileUtils.chmod(dst, 0755);
                                copied = true;
                            }
                        }
                    }
                }
            }

            Log.d("BionicProgramLauncherComponent", "FEX unixlib reconcile: " + fexcoreVersion
                    + " enabled=" + unixLibsEnabled
                    + " -> " + (copied ? "copied .so" : "DLL-only, cleared"));
        } catch (Exception e) {
            Log.e("BionicProgramLauncherComponent", "FEX unixlib reconcile failed: " + e.getMessage());
        }
    }

    public BionicProgramLauncherComponent(ContentsManager contentsManager, ContentProfile wineProfile, Shortcut shortcut) {
        this.contentsManager = contentsManager;
        this.wineProfile = wineProfile;
        this.shortcut = shortcut;
    }

    @Override
    public void start() {
        requireGuestLaunchWorker();
        synchronized (GUEST_LAUNCH_LOCK) {
            awaitPreviousGuestExit();
            synchronized (lock) {
                checkGuestLaunchInterrupted();
                pid = -1;
                if (wineInfo.isArm64EC())
                    extractEmulatorsDlls();
                else
                    extractBox86_64Files();
                checkDependencies();
                if (waylandMode && !prepareWaylandRuntime()) return;
                checkGuestLaunchInterrupted();
                pid = execGuestProgram();
                launchIdentity = GuestProgramLauncherComponent.setActivePid(pid);
            }
        }
    }


    private String checkDependencies() {
        String curlPath = environment.getImageFs().getRootDir().getPath() + "/usr/lib/libXau.so";
        String lddCommand = "ldd " + curlPath;

        StringBuilder output = new StringBuilder("Checking Curl dependencies...\n");

        try {
            checkGuestLaunchInterrupted();
            java.lang.Process process = Runtime.getRuntime().exec(lddCommand);
            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            BufferedReader errorReader = new BufferedReader(new InputStreamReader(process.getErrorStream()));

            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append("\n");
            }
            while ((line = errorReader.readLine()) != null) {
                output.append(line).append("\n");
            }

            process.waitFor();
        } catch (Exception e) {
            output.append("Error running ldd: ").append(e.getMessage());
        }

        Log.d("CurlDeps", output.toString()); // Log the full dependency output
        return output.toString();
    }


    @Override
    public void stop() {
        stopGameInput();
        synchronized (lock) {
            if (pid != -1) {
                captureGuestBeforeStop();
                signalPreviousGuest(launchIdentity, WineProcessLaunchBarrier.TERM);
                try { Thread.sleep(200); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                signalPreviousGuest(launchIdentity, WineProcessLaunchBarrier.KILL);
                pid = -1;
                GuestProgramLauncherComponent.setActivePid(-1);
            }
        }
    }

    public Callback<Integer> getTerminationCallback() {
        return terminationCallback;
    }

    public void setTerminationCallback(Callback<Integer> terminationCallback) {
        this.terminationCallback = terminationCallback;
    }

    public String getGuestExecutable() {
        return guestExecutable;
    }

    public void setGuestExecutable(String guestExecutable) {
        this.guestExecutable = guestExecutable;
    }

    public boolean isWoW64Mode() {
        return wow64Mode;
    }

    public void setWoW64Mode(boolean wow64Mode) {
        this.wow64Mode = wow64Mode;
    }

    public String[] getBindingPaths() {
        return bindingPaths;
    }

    public void setBindingPaths(String[] bindingPaths) {
        this.bindingPaths = bindingPaths;
    }

    public EnvVars getEnvVars() {
        return envVars;
    }

    public void setEnvVars(EnvVars envVars) {
        this.envVars = envVars;
    }

    public String getBox64Preset() {
        return box64Preset;
    }

    public void setBox64Preset(String box64Preset) {
        this.box64Preset = box64Preset;
    }

    private int execGuestProgram() {
        Context context = environment.getContext();
        ImageFs imageFs = environment.getImageFs();
        File rootDir = imageFs.getRootDir();

        SharedPreferences preferences = new com.winlator.cmod.core.MmkvPreferences();
        boolean enableBox86_64Logs = preferences.getBoolean("enable_box86_64_logs", false);
        boolean openWithAndroidBrowser = preferences.getBoolean("open_with_android_browser", false);
        boolean shareAndroidClipboard = preferences.getBoolean("share_android_clipboard", false);

        if (openWithAndroidBrowser)
            envVars.put("WINE_OPEN_WITH_ANDROID_BROWSER", "1");
        if (shareAndroidClipboard) {
            envVars.put("WINE_FROM_ANDROID_CLIPBOARD", "1");
            envVars.put("WINE_TO_ANDROID_CLIPBOARD", "1");
        }

        EnvVars envVars = new EnvVars();

        addBox64EnvVars(envVars, enableBox86_64Logs);

        envVars.putAll(FEXCorePresetManager.getEnvVars(context, fexcorePreset));

        String effectiveEmulator = shortcut != null
                ? shortcut.getExtra("emulator", container.getEmulator()) : container.getEmulator();
        String cross86Preset = shortcut != null
                ? shortcut.getExtra("cross86Preset", container.getCross86Preset()) : container.getCross86Preset();
        String cross86Config = shortcut != null
                ? shortcut.getExtra("cross86Config", cross86Preset.equals(container.getCross86Preset())
                    ? container.getCross86Config() : "") : container.getCross86Config();
        Cross86PresetManager.applyTo(context, envVars, wineInfo.isArm64EC(), effectiveEmulator, cross86Preset, cross86Config);

        // Mali profile: Adreno/Mesa defaults are pointless there; kbase also needs MMAP32 off and
        // the wrapper's opconst-comp patch disabled (driver bug on several Mali builds).
        boolean isMaliGpu = GPUInformation.getRenderer().toLowerCase(java.util.Locale.ENGLISH).contains("mali");
        if (isMaliGpu) {
            envVars.put("BOX64_MMAP32", "0");
            envVars.put("WRAPPER_NO_PATCH_OPCONSTCOMP", "1");
            for (String key : new String[]{"ZINK_DESCRIPTORS", "ZINK_DEBUG", "MESA_SHADER_CACHE_DISABLE",
                    "MESA_SHADER_CACHE_MAX_SIZE", "mesa_glthread", "TU_DEBUG"}) envVars.remove(key);
        }

        if (envVars.get("BOX64_MMAP32").equals("1") && !wineInfo.isArm64EC())
            envVars.put("WRAPPER_DISABLE_PLACED", "1");

        // Setting up essential environment variables for Wine
        envVars.put("HOME", imageFs.home_path);
        envVars.put("USER", ImageFs.USER);
        envVars.put("TMPDIR", rootDir.getPath() + "/usr/tmp");
        if (!envVars.has("WRAPPER_MAX_IMAGE_COUNT")) envVars.put("WRAPPER_MAX_IMAGE_COUNT", "0");
        envVars.put("XDG_DATA_DIRS", rootDir.getPath() + "/usr/share");
        String glDriverDir = envVars.get("OPENGL_DRIVER_DIR");
        envVars.put("LD_LIBRARY_PATH", (glDriverDir != null && !glDriverDir.isEmpty() ? glDriverDir + ":" : "")
                + rootDir.getPath() + "/usr/lib" + ":" + "/system/lib64");
        envVars.put("XDG_CONFIG_DIRS", rootDir.getPath() + "/usr/etc/xdg");
        envVars.put("GST_PLUGIN_PATH", rootDir.getPath() + "/usr/lib/gstreamer-1.0");
        envVars.put("FONTCONFIG_PATH", rootDir.getPath() + "/usr/etc/fonts");
        envVars.put("VK_LAYER_PATH", rootDir.getPath() + "/usr/share/vulkan/implicit_layer.d" + ":" + rootDir.getPath() + "/usr/share/vulkan/explicit_layer.d");
        envVars.put("WRAPPER_LAYER_PATH", rootDir.getPath() + "/usr/lib");
        envVars.put("WRAPPER_CACHE_PATH", rootDir.getPath() + "/usr/var/cache");
        envVars.put("WINE_NO_DUPLICATE_EXPLORER", "1");
        envVars.put("PREFIX", rootDir.getPath() + "/usr");
        envVars.put("DISPLAY", ":0");
        envVars.put("WINE_DISABLE_FULLSCREEN_HACK", "1");
        envVars.put("ENABLE_UTIL_LAYER", "1");
        envVars.put("GST_PLUGIN_FEATURE_RANK", "ximagesink:3000");
        envVars.put("ALSA_CONFIG_PATH", rootDir.getPath() + "/usr/share/alsa/alsa.conf" + ":" + rootDir.getPath() + "/usr/etc/alsa/conf.d/android_aserver.conf");
        envVars.put("ALSA_PLUGIN_DIR", rootDir.getPath() + "/usr/lib/alsa-lib");
        envVars.put("OPENSSL_CONF", rootDir.getPath() + "/usr/etc/tls/openssl.cnf");
        envVars.put("SSL_CERT_FILE", rootDir.getPath() + "/usr/etc/tls/cert.pem");
        envVars.put("SSL_CERT_DIR", rootDir.getPath() + "/usr/etc/tls/certs");
        envVars.put("WINE_X11FORCEGLX", "1");
        envVars.put("WINE_GST_NO_GL", "1");
        envVars.put("SteamGameId", "0");

        String winePath = imageFs.getWinePath() + "/bin";

        Log.d("BionicProgramLauncherComponent", "WinePath is " + winePath);

        envVars.put("PATH", winePath + ":" +
                rootDir.getPath() + "/usr/bin");

 
        envVars.put("ANDROID_SYSVSHM_SERVER", rootDir.getPath() + UnixSocketConfig.SYSVSHM_SERVER_PATH);

        String primaryDNS = "8.8.4.4";
        try {
            ConnectivityManager connectivityManager = (ConnectivityManager) context.getSystemService(Service.CONNECTIVITY_SERVICE);
            if (connectivityManager != null && connectivityManager.getActiveNetwork() != null
                    && connectivityManager.getLinkProperties(connectivityManager.getActiveNetwork()) != null) {
                for (InetAddress dns : connectivityManager.getLinkProperties(connectivityManager.getActiveNetwork()).getDnsServers()) {
                    // Только IPv4, без %wlan0 скоупа — IPv6 fe80 первым кладет резолв в госте
                    String s = dns != null ? dns.getHostAddress() : null;
                    if (s != null && s.contains(".") && !s.contains("%")) { primaryDNS = s; break; }
                }
            }
        } catch (Exception ignored) {}
        envVars.put("ANDROID_RESOLV_DNS", primaryDNS);
        envVars.put("WINE_NEW_NDIS", "1");

        String ld_preload = "";

        // Check for specific shared memory libraries
        if ((new File(imageFs.getLibDir(), "libandroid-sysvshm.so")).exists()){
            ld_preload = imageFs.getLibDir() + "/libandroid-sysvshm.so";
        }
        // fakeinput как в Bannerlator — иначе нет ввода в части игр
        try {
            File fakeinputSrc = new File(context.getApplicationInfo().nativeLibraryDir, "libfakeinput.so");
            File fakeinputDest = new File(imageFs.getLibDir(), "libfakeinput.so");
            if (fakeinputSrc.exists()) {
                try { com.winlator.cmod.core.FileUtils.copy(fakeinputSrc, fakeinputDest); } catch (Exception ignored) {}
            }
            if (fakeinputDest.exists()) {
                if (!ld_preload.isEmpty()) ld_preload += ":";
                ld_preload += fakeinputDest.getAbsolutePath();
                File devInputDir = new File(rootDir, "dev/input");
                try { devInputDir.mkdirs(); } catch (Exception ignored) {}
                envVars.put("FAKE_EVDEV_DIR", devInputDir.getAbsolutePath());
                envVars.put("FAKE_EVDEV_VIBRATION", "1");
            }
        } catch (Exception ignored) {}

        envVars.put("LD_PRELOAD", ld_preload);
        
        // Merge any additional environment variables from external sources
        if (this.envVars != null) {
            envVars.putAll(this.envVars);
        }
        if (waylandMode) {
            applyWaylandEnv(context, imageFs, envVars, rootDir.getPath() + "/usr/lib:/system/lib64");
        }

        // Native LSFG runs host-side: no guest Vulkan layer needed. Remove any
        // stale lsfg-vk layer files from older versions so no zombie implicit
        // layer can load inside Wine.
        cleanupStaleLsfgVkLayer(container.getRootDir());

        String emulator = container.getEmulator();
        if (shortcut != null)
            emulator = shortcut.getExtra("emulator", container.getEmulator());

// ...
        String command = "";
        String overriddenCommand = envVars.get("GUEST_PROGRAM_LAUNCHER_COMMAND");
        if (!overriddenCommand.isEmpty()) {
            String[] parts = overriddenCommand.split(";");
            for (String part : parts)
                command += part + " ";
            command = command.trim();
        }
        else {
            if (wineInfo.isArm64EC()) {
                command = winePath + "/" + guestExecutable;
                if ("cross86".equalsIgnoreCase(emulator)) {
                    envVars.put("HODLL", "cross86-wow64.dll");
                    envVars.put("HODLL64", "cross86-arm64ec.dll");
                } else if (emulator.toLowerCase().equals("fexcore"))
                    envVars.put("HODLL", "libwow64fex.dll");
                else
                    envVars.put("HODLL", "wowbox64.dll");
            }
            else
                command = imageFs.getBinDir() + "/box64 " + guestExecutable;
        }

        // **Maybe remove this: Set execute permissions for box64 if necessary (Glibc/Proot artifact)
        File box64File = new File(rootDir, "/usr/bin/box64");
        if (box64File.exists()) {
            FileUtils.chmod(box64File, 0755);
        }

        // Apply to the final Bionic environment, after custom env, Wayland and HODLL.
        // Off mode must also restore bridge/spoof state, apply VRAM and prepare the FPS pacer.
        EnvVars fsr4EnvVars = new EnvVars();
        fsr4EnvVars.putAll(envVars);
        checkGuestLaunchInterrupted();
        synchronized (Fsr4NpuManager.class) {
            // Its hook is synchronized too: cancellation while waiting for that monitor must win.
            checkGuestLaunchInterrupted();
            try {
                Fsr4NpuManager.prepareAndApply(context, imageFs, container, shortcut, fsr4EnvVars);
                envVars = fsr4EnvVars;
            } catch (Exception | LinkageError e) {
                Log.e("BionicProgramLauncherComponent", "FSR4/NPU preparation failed", e);
                disableBionicFsr4Layer(envVars, "Bionic preparation failed; continuing guest launch");
            }
        }

        prepareGameInput(envVars, wineInfo.isArm64EC(), container, shortcut);
        checkGameInputLaunch();
        com.winlator.cmod.core.LaunchReportManager.guestEnvironment(container, envVars, "bionic");
        int launchedPid = ProcessHelper.exec(command, envVars.toStringArray(), rootDir, (status) -> {
            synchronized (lock) {
                pid = -1;
            }
            if (!environment.isWinetricksRunning()) {
                if (terminationCallback != null)
                    terminationCallback.call(status);
            }
        });
        com.winlator.cmod.core.LaunchReportManager.guestPid(container, launchedPid);
        return launchedPid;
    }

    private void addBox64EnvVars(EnvVars envVars, boolean enableLogs) {
        envVars.put("BOX64_NOBANNER", ProcessHelper.PRINT_DEBUG && enableLogs ? "0" : "1");
        // Mali + 32бит mmap: как в Bannerlator, иначе часть игр не стартует
        try {
            String gpu = com.winlator.cmod.core.GPUInformation.getRenderer();
            if (gpu != null && gpu.toLowerCase().contains("mali")) envVars.put("BOX64_MMAP32", "0");
        } catch (Exception ignored) {}
        envVars.put("BOX64_DYNAREC", "1");

        if (enableLogs) {
            envVars.put("BOX64_LOG", "1");
            envVars.put("BOX64_DYNAREC_MISSING", "1");
        }

        envVars.putAll(Box86_64PresetManager.getEnvVars("box64", environment.getContext(), box64Preset));
        envVars.put("BOX64_X11GLX", "1");
    }

    public void suspendProcess() {
        synchronized (lock) {
            if (pid != -1) ProcessHelper.suspendProcess(pid);
        }
    }

    public void resumeProcess() {
        synchronized (lock) {
            if (pid != -1) ProcessHelper.resumeProcess(pid);
        }
    }

    public String execShellCommand(String command) {
        StringBuilder output = new StringBuilder();
        EnvVars envVars = new EnvVars();
        ImageFs imageFs = environment.getImageFs();

        envVars.put("PATH", imageFs.getRootDir().getPath() + "/usr/bin:/usr/local/bin:" + imageFs.getWinePath() + "/bin");
        if (waylandMode) applyWaylandEnv(environment.getContext(), imageFs, envVars, imageFs.getRootDir().getPath() + "/usr/lib");

        // Execute the command and capture its output
        checkGuestLaunchInterrupted();
        try {
            java.lang.Process process = Runtime.getRuntime().exec(command, envVars.toStringArray(), imageFs.getRootDir());
            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            BufferedReader errorReader = new BufferedReader(new InputStreamReader(process.getErrorStream()));

            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append("\n");
            }
            while ((line = errorReader.readLine()) != null) {
                output.append(line).append("\n");
            }

            process.waitFor();
        } catch (Exception e) {
            output.append("Error: ").append(e.getMessage());
        }

        return output.toString();
    }

    public void restartWineServer() {
        requireGuestLaunchWorker();
        synchronized (GUEST_LAUNCH_LOCK) {
            awaitPreviousGuestExit();
            synchronized (lock) {
                checkGuestLaunchInterrupted();
                pid = -1;
                pid = execGuestProgram();
                launchIdentity = GuestProgramLauncherComponent.setActivePid(pid);
                if (pid <= 0) throw new IllegalStateException("Wine restart failed: guest exec did not return a PID");
                Log.d("BionicProgramLauncherComponent", "Wine restarted successfully");
            }
        }
    }

    /**
     * Delete lsfg-vk guest-layer leftovers (manifest, lib, config, version)
     * from containers created by older versions. The native engine needs none
     * of them; a stale implicit-layer manifest would still load the old .so.
     */
    private static void cleanupStaleLsfgVkLayer(File rootDir) {
        if (rootDir == null) return;
        try {
            String[] stale = {
                ".local/share/vulkan/implicit_layer.d/VkLayer_LS_frame_generation.json",
                ".local/share/vulkan/implicit_layer.d/.lsfg_vk_runtime_version",
                ".local/lib/liblsfg-vk-layer.so",
                ".config/lsfg-vk/conf.toml"
            };
            for (String rel : stale) {
                File f = new File(rootDir, rel);
                if (f.isFile() && !f.delete()) {
                    android.util.Log.w("BionicLauncher", "Could not remove stale LSFG file: " + f);
                }
            }
        } catch (Throwable ignored) {}
    }
}
