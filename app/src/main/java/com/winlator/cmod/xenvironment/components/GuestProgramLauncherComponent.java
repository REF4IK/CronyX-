package com.winlator.cmod.xenvironment.components;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.winlator.cmod.box86_64.Box86_64Preset;
import com.winlator.cmod.box86_64.Box86_64PresetManager;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.core.Callback;
import com.winlator.cmod.core.DefaultVersion;
import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.core.Fsr4NpuManager;
import com.winlator.cmod.core.GameInputBridgeInstaller;
import com.winlator.cmod.core.GameLocalInputBridge;
import com.winlator.cmod.core.ProcessHelper;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.fexcore.FEXCorePreset;
import com.winlator.cmod.fexcore.FEXCorePresetManager;
import com.winlator.cmod.inputcontrols.GameRumbleSession;
import com.winlator.cmod.xconnector.UnixSocketConfig;
import com.winlator.cmod.xenvironment.EnvironmentComponent;
import com.winlator.cmod.xenvironment.ImageFs;

import java.io.File;
import java.io.IOException;

public class GuestProgramLauncherComponent extends EnvironmentComponent {
    private String guestExecutable;
    private static int pid = -1;
    private WineProcessLaunchBarrier.Info launchIdentity;
    private String[] bindingPaths;
    private EnvVars envVars;
    private String box86Preset = Box86_64Preset.COMPATIBILITY;
    private String box64Preset = Box86_64Preset.COMPATIBILITY;
    protected String fexcorePreset = FEXCorePreset.INTERMEDIATE;
    private Callback<Integer> terminationCallback;
    private static final Object lock = new Object();
    protected static final Object GUEST_LAUNCH_LOCK = new Object();
    private final GameRumbleSession gameRumbleSession = GameRumbleSession.getActive();
    private static final WineProcessLaunchBarrier launchBarrier = new WineProcessLaunchBarrier(
            new WineProcessLaunchBarrier.ProcFs(new File("/proc"), Process.myUid(), Process.myPid(), directory -> {
                try { return android.system.Os.stat(directory.getPath()).st_uid; }
                catch (android.system.ErrnoException error) { throw new IOException(error); }
            }), new WineProcessLaunchBarrier.Clock() {
                @Override public long now() { return android.os.SystemClock.elapsedRealtime(); }
                @Override public void sleep(long millis) throws InterruptedException { Thread.sleep(millis); }
            }, (target, signal) -> {
                try { android.system.Os.kill(target, signal); }
                catch (android.system.ErrnoException error) {
                    if (error.errno != android.system.OsConstants.ESRCH) throw new IOException(error);
                }
            });
    private boolean wow64Mode = true;

    protected static void checkGuestLaunchInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Wine launch cancelled: worker interrupted");
    }

    protected static void requireGuestLaunchWorker() {
        checkGuestLaunchInterrupted();
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            throw new IllegalStateException("Wine launch/restart must run on a worker thread; no prefix cleanup or exec performed");
        }
    }

    // Caller holds GUEST_LAUNCH_LOCK through the following manager hook and exec.
    protected static void awaitPreviousGuestExit() {
        requireGuestLaunchWorker();
        try { launchBarrier.awaitStopped(); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Wine launch cancelled while waiting for the previous guest", interrupted);
        } catch (IOException unverified) {
            Log.e("GuestProgramLauncher", "Previous Wine guest exit is unverified; launch aborted", unverified);
            throw new IllegalStateException(unverified.getMessage(), unverified);
        }
        checkGuestLaunchInterrupted();
        setActivePid(-1);
    }

    protected static void captureGuestBeforeStop() {
        try { launchBarrier.capture(); }
        catch (IOException unverified) {
            launchBarrier.captureFailed(unverified);
            Log.e("GuestProgramLauncher", "Could not record previous guest processes", unverified);
        }
    }

    protected static void signalPreviousGuest(WineProcessLaunchBarrier.Info target, int signal) {
        try { launchBarrier.signalRoot(target, signal); }
        catch (IOException unverified) { Log.e("GuestProgramLauncher", "Guest signal skipped: identity unverified", unverified); }
    }

    private static String appendFirstExistingPreload(String ldPreload, File[] candidates) {
        for (File candidate : candidates) {
            if (candidate.exists()) {
                if (!ldPreload.isEmpty()) ldPreload += ":";
                ldPreload += candidate.getAbsolutePath();
                return ldPreload;
            }
        }
        return ldPreload;
    }

    protected boolean isProotLaunch() {
        return true;
    }

    /** Runs under the launch barrier, after the final user environment has been merged. */
    protected final void prepareGameInput(EnvVars envVars, boolean arm64ec, Container container, Shortcut shortcut) {
        checkGameInputLaunch();
        ImageFs imageFs = environment.getImageFs();
        boolean enabled = gameRumbleSession != null && gameRumbleSession.isEnabled();
        for (String key : new String[]{"CMOD_INPUT_FILE", "CMOD_INPUT_TOKEN", "CMOD_INPUT_PORT"}) envVars.remove(key);
        EnvVars preparedEnv = new EnvVars();
        preparedEnv.putAll(envVars);
        final File prefix;
        try {
            prefix = resolveGameInputPrefix(imageFs.getRootDir(), envVars.get("WINEPREFIX"), isProotLaunch());
        } catch (IOException error) {
            throw new IllegalStateException("Cannot resolve the game Wine prefix", error);
        }
        try {
            GameInputBridgeInstaller.prepare(environment.getContext(),
                    prefix, arm64ec,
                    new File(imageFs.getWinePath()), preparedEnv, enabled);
            GameLocalInputBridge.prepare(environment.getContext(), container, shortcut, enabled);
            checkGameInputLaunch();
            if (gameRumbleSession != null) {
                if (enabled && isProotLaunch()) {
                    gameRumbleSession.prepare(preparedEnv, new File(imageFs.getTmpDir(), "cmod-input-sessions"),
                            "/usr/tmp/cmod-input-sessions");
                } else if (enabled) {
                    gameRumbleSession.prepare(preparedEnv);
                } else {
                    gameRumbleSession.stopGuest();
                }
            }
            checkGameInputLaunch();
            envVars.clear();
            envVars.putAll(preparedEnv);
        } catch (IOException error) {
            if (gameRumbleSession != null) gameRumbleSession.setPreparationError(error.getMessage());
            recoverGameInput(prefix, arm64ec, container, shortcut, preparedEnv, error);
            if (com.winlator.cmod.BuildConfig.DEBUG) Log.w("GameRumble", "Bridge unavailable; original input restored", error);
        } catch (RuntimeException | LinkageError error) {
            if (gameRumbleSession != null) gameRumbleSession.stopGuest();
            recoverGameInput(prefix, arm64ec, container, shortcut, preparedEnv, error);
            throw error;
        }
        checkGameInputLaunch();
    }

    protected final void checkGameInputLaunch() {
        checkGuestLaunchInterrupted();
        if (gameRumbleSession != null && gameRumbleSession.isClosed()) {
            throw new IllegalStateException("Wine launch cancelled: game activity closed");
        }
    }

    static File resolveGameInputPrefix(File root, String configured, boolean proot) throws IOException {
        if (configured == null || configured.isEmpty()) return new File(root, "home/xuser/.wine").getCanonicalFile();
        File prefix = new File(configured);
        if (proot && (configured.startsWith("/") || prefix.isAbsolute())) {
            String rootPath = root.getCanonicalPath();
            String candidate = prefix.getCanonicalPath();
            // Accept an already translated host path, otherwise resolve inside the guest root.
            if (candidate.equals(rootPath) || candidate.startsWith(rootPath + File.separator)) return prefix.getCanonicalFile();
            return new File(root, configured.substring(1)).getCanonicalFile();
        }
        File workingDirectory = proot ? new File(root, "home/xuser") : root;
        return (prefix.isAbsolute() ? prefix : new File(workingDirectory, configured)).getCanonicalFile();
    }

    private void recoverGameInput(File prefix, boolean arm64ec, Container container, Shortcut shortcut,
                                  EnvVars envVars, Throwable original) {
        // Recovery must finish even when cancellation set the interrupt flag. Restore it before returning.
        boolean interrupted = Thread.interrupted();
        try {
            ImageFs imageFs = environment.getImageFs();
            Throwable failure = null;
            try {
                GameInputBridgeInstaller.prepare(environment.getContext(), prefix, arm64ec,
                        new File(imageFs.getWinePath()), envVars, false);
            } catch (IOException | RuntimeException | LinkageError error) {
                failure = error;
            }
            try {
                GameLocalInputBridge.prepare(environment.getContext(), container, shortcut, false);
            } catch (IOException | RuntimeException | LinkageError error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
            if (failure != null) {
                if (failure != original) failure.addSuppressed(original);
                throw new IllegalStateException("Game input bridge recovery failed", failure);
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    protected final void stopGameInput() {
        if (gameRumbleSession != null) gameRumbleSession.stopGuest();
    }

    /** Block the Android/Bionic layer even if its manifest survives in the shared imagefs. */
    protected static void disableBionicFsr4Layer(EnvVars envVars, String reason) {
        envVars.put("WINLATOR_FSR4_DISABLE_LAYER", "1");
        String disabledLayers = envVars.get("VK_LOADER_LAYERS_DISABLE");
        envVars.put("VK_LOADER_LAYERS_DISABLE", disabledLayers.isEmpty()
                ? Fsr4NpuManager.LAYER_NAME : disabledLayers + "," + Fsr4NpuManager.LAYER_NAME);

        // An explicit request or LD_PRELOAD must not bypass the implicit-layer opt-out.
        for (String key : new String[]{"VK_INSTANCE_LAYERS", "VK_LOADER_LAYERS_ENABLE",
                "LD_PRELOAD", "BOX64_LD_PRELOAD", "BOX86_LD_PRELOAD"}) {
            String value = envVars.get(key);
            if (value.isEmpty()) continue;
            StringBuilder filtered = new StringBuilder();
            boolean removed = false;
            boolean preload = key.endsWith("LD_PRELOAD");
            String separator = "VK_LOADER_LAYERS_ENABLE".equals(key) ? "," : ":";
            for (String entry : value.split(preload ? "[:\\s]+" : "[,:]")) {
                String name = entry.trim();
                if (Fsr4NpuManager.LAYER_NAME.equals(name)
                        || (preload && Fsr4NpuManager.LAYER_SO.equals(new File(name).getName()))) {
                    removed = true;
                    continue;
                }
                if (name.isEmpty()) continue;
                if (filtered.length() > 0) filtered.append(separator);
                filtered.append(name);
            }
            if (removed) {
                if (filtered.length() == 0) envVars.remove(key);
                else envVars.put(key, filtered.toString());
            }
        }
        Log.w("GuestProgramLauncher", "Android/Bionic FSR4/NPU layer and Vulkan FPS pacer disabled: " + reason);
    }

    protected static WineProcessLaunchBarrier.Info setActivePid(int newPid) {
        synchronized (lock) {
            pid = newPid;
        }
        if (newPid > 0) {
            try { return launchBarrier.launched(newPid); }
            catch (IOException unverified) {
                launchBarrier.captureFailed(unverified);
                Log.e("GuestProgramLauncher", "Could not record launched guest identity", unverified);
            }
        }
        return null;
    }

    @Override
    public void start() {
        requireGuestLaunchWorker();
        synchronized (GUEST_LAUNCH_LOCK) {
            awaitPreviousGuestExit();
            synchronized (lock) {
                checkGuestLaunchInterrupted();
                extractBox86_64Files();
                checkGuestLaunchInterrupted();
                pid = execGuestProgram();
                launchIdentity = setActivePid(pid);
            }
        }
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

    public String getBox86Preset() {
        return box86Preset;
    }

    public void setBox86Preset(String box86Preset) {
        this.box86Preset = box86Preset;
    }

    public String getBox64Preset() {
        return box64Preset;
    }

    public void setBox64Preset(String box64Preset) {
        this.box64Preset = box64Preset;
    }

    public String getFEXCorePreset() {
        return fexcorePreset;
    }

    public void setFEXCorePreset(String fexcorePreset) {
        this.fexcorePreset = fexcorePreset;
    }

    private int execGuestProgram() {
        Context context = environment.getContext();
        ImageFs imageFs = environment.getImageFs();
        File rootDir = imageFs.getRootDir();
        File tmpDir = environment.getTmpDir();
        String nativeLibraryDir = context.getApplicationInfo().nativeLibraryDir;

        SharedPreferences preferences = new com.winlator.cmod.core.MmkvPreferences();
        boolean enableBox86_64Logs = preferences.getBoolean("enable_box86_64_logs", false);

        EnvVars envVars = new EnvVars();
        if (!wow64Mode) addBox86EnvVars(envVars, enableBox86_64Logs);
        addBox64EnvVars(envVars, enableBox86_64Logs);
        envVars.putAll(FEXCorePresetManager.getEnvVars(context, fexcorePreset));
        envVars.put("HOME", ImageFs.HOME_PATH);
        envVars.put("USER", ImageFs.USER);
        envVars.put("TMPDIR", "/tmp");
        if (!envVars.has("WRAPPER_MAX_IMAGE_COUNT")) envVars.put("WRAPPER_MAX_IMAGE_COUNT", "0");
        envVars.put("LC_ALL", "en_US.utf8");
        envVars.put("DISPLAY", ":0");
        envVars.put("PATH", imageFs.getWinePath()+"/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        envVars.put("LD_LIBRARY_PATH", "/usr/lib/aarch64-linux-gnu:/usr/lib/arm-linux-gnueabihf");
        envVars.put("ANDROID_SYSVSHM_SERVER", UnixSocketConfig.SYSVSHM_SERVER_PATH);

        if ((new File(imageFs.getLibDir(), "libandroid-sysvshm.so")).exists()) 
            envVars.put("LD_PRELOAD", "libandroid-sysvshm.so");
        
        String ldPreload = envVars.get("LD_PRELOAD") != null ? envVars.get("LD_PRELOAD") : "";
        File[] jpegCandidates = new File[] {
            new File("/system/lib64/libjpeg.so"),
            new File("/system_ext/lib64/libjpeg.so"),
        };
        ldPreload = appendFirstExistingPreload(ldPreload, jpegCandidates);

        File[] cryptoCandidates = new File[] {
            new File("/system/lib64/libcrypto.so"),
            new File("/system_ext/lib64/libcrypto.so"),
            new File(imageFs.getLibDir(), "libcrypto.so.3"),
        };
        ldPreload = appendFirstExistingPreload(ldPreload, cryptoCandidates);

        if (!ldPreload.isEmpty()) envVars.put("LD_PRELOAD", ldPreload);
        
        // Добавляем пользовательские переменные окружения (могут перезаписать любые из вышеуказанных)
        if (this.envVars != null) envVars.putAll(this.envVars);

        // Launch-only recovery, before the final guest environment is escaped for PRoot.
        checkGuestLaunchInterrupted();
        synchronized (Fsr4NpuManager.class) {
            checkGuestLaunchInterrupted();
            try {
                Fsr4NpuManager.disableForUnsupportedRuntime(context, imageFs, null, null, envVars);
            } catch (RuntimeException | LinkageError e) {
                Log.e("GuestProgramLauncher", "FSR4/NPU prefix recovery failed", e);
            }
        }
        disableBionicFsr4Layer(envVars, "PRoot/glibc guest ABI is unsupported; continuing guest launch");

        prepareGameInput(envVars, false, null, null);

        boolean bindSHM = envVars.get("WINEESYNC").equals("1");

        String command = nativeLibraryDir+"/libproot.so";
        command += " --kill-on-exit";
        command += " --rootfs="+rootDir;
        command += " --cwd="+ImageFs.HOME_PATH;
        command += " --bind=/dev";

        if (bindSHM) {
            File shmDir = new File(rootDir, "/tmp/shm");
            shmDir.mkdirs();
            command += " --bind="+shmDir.getAbsolutePath()+":/dev/shm";
        }

        command += " --bind=/proc";
        command += " --bind=/sys";

        if (bindingPaths != null) {
            for (String path : bindingPaths) command += " --bind="+(new File(path)).getAbsolutePath();
        }

        com.winlator.cmod.core.LaunchReportManager.guestEnvironment(null, envVars, "proot");
        command += " /usr/bin/env "+envVars.toEscapedString()+" box64 "+guestExecutable;

        envVars.clear();
        envVars.put("PROOT_TMP_DIR", tmpDir);
        envVars.put("PROOT_LOADER", nativeLibraryDir+"/libproot-loader.so");
        if (!wow64Mode) envVars.put("PROOT_LOADER_32", nativeLibraryDir+"/libproot-loader32.so");

        checkGameInputLaunch();
        int launchedPid = ProcessHelper.exec(command, envVars.toStringArray(), rootDir, (status) -> {
            synchronized (lock) {
                pid = -1;
            }
            if (terminationCallback != null) terminationCallback.call(status);
        });
        com.winlator.cmod.core.LaunchReportManager.guestPid(null, launchedPid);
        return launchedPid;
    }

    private void extractBox86_64Files() {
        ImageFs imageFs = environment.getImageFs();
        Context context = environment.getContext();
        SharedPreferences preferences = new com.winlator.cmod.core.MmkvPreferences();
        String box86Version = preferences.getString("box86_version", DefaultVersion.BOX86);
        String box64Version = preferences.getString("box64_version", DefaultVersion.BOX64);
        String currentBox86Version = preferences.getString("current_box86_version", "");
        String currentBox64Version = preferences.getString("current_box64_version", "");
        File rootDir = imageFs.getRootDir();

        if (wow64Mode) {
            File box86File = new File(rootDir, "/usr/local/bin/box86");
            if (box86File.isFile()) {
                box86File.delete();
                preferences.edit().putString("current_box86_version", "").apply();
            }
        }
        else if (!box86Version.equals(currentBox86Version)) {
            TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, "box86_64/box86-"+box86Version+".tzst", rootDir);
            preferences.edit().putString("current_box86_version", box86Version).apply();
        }

        if (!box64Version.equals(currentBox64Version)) {
            TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, "box86_64/box64-"+box64Version+".tzst", rootDir);
            preferences.edit().putString("current_box64_version", box64Version).apply();
        }
    }

    private void addBox86EnvVars(EnvVars envVars, boolean enableLogs) {
        envVars.put("BOX86_NOBANNER", ProcessHelper.PRINT_DEBUG && enableLogs ? "0" : "1");
        envVars.put("BOX86_DYNAREC", "1");

        if (enableLogs) {
            envVars.put("BOX86_LOG", "1");
            envVars.put("BOX86_DYNAREC_MISSING", "1");
        }

        envVars.putAll(Box86_64PresetManager.getEnvVars("box86", environment.getContext(), box86Preset));
        envVars.put("BOX86_X11GLX", "1");
        envVars.put("BOX86_NORCFILES", "1");
    }

    private void addBox64EnvVars(EnvVars envVars, boolean enableLogs) {
        envVars.put("BOX64_NOBANNER", ProcessHelper.PRINT_DEBUG && enableLogs ? "0" : "1");
        envVars.put("BOX64_DYNAREC", "1");

        if (enableLogs) {
            envVars.put("BOX64_LOG", "1");
            envVars.put("BOX64_DYNAREC_MISSING", "1");
        } else {
            envVars.put("BOX64_LOG", "0");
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
        throw new UnsupportedOperationException("execShellCommand not implemented in base class.");
    }

}
