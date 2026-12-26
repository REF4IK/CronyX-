package com.winlator.cmod.xenvironment;

import android.content.Context;

import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.OnExtractFileListener;
import com.winlator.cmod.core.TarCompressorUtils;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Large Wine/ImageFs archives are not bundled into the APK anymore.
 * They are downloaded on first launch from the Components-Adrenotools- release
 * and cached in files/wine-images. All extraction helpers prefer the cached
 * file and fall back to the bundled asset (useful for old local builds).
 */
public final class WineImages {
    private static final String TAG = "WineImages";
    private static final String RELEASE_URL =
            "https://github.com/REF4IK/Components-Adrenotools-/releases/download/wine-images/";

    public static final String IMAGEFS = "imagefs.tzst";
    public static final String PROTON_X86_64 = "proton-9.0-x86_64.tzst";
    public static final String PROTON_ARM64EC = "proton-9.0-arm64ec.tzst";
    public static final String CONTAINER_PATTERN_COMMON = "container_pattern_common.tzst";
    public static final String PROTON_X86_64_CONTAINER_PATTERN = "proton-9.0-x86_64_container_pattern.tzst";
    public static final String PROTON_ARM64EC_CONTAINER_PATTERN = "proton-9.0-arm64ec_container_pattern.tzst";

    private static final Map<String, Long> SIZES = new LinkedHashMap<>();
    private static final long TOTAL_SIZE;

    static {
        SIZES.put(IMAGEFS, 200706076L);
        SIZES.put(PROTON_X86_64, 48611523L);
        SIZES.put(PROTON_ARM64EC, 67527361L);
        SIZES.put(CONTAINER_PATTERN_COMMON, 40830650L);
        SIZES.put(PROTON_X86_64_CONTAINER_PATTERN, 8698674L);
        SIZES.put(PROTON_ARM64EC_CONTAINER_PATTERN, 10309411L);

        long total = 0;
        for (long size : SIZES.values()) total += size;
        TOTAL_SIZE = total;
    }

    public interface ProgressListener {
        void onProgress(int percent);
    }

    private WineImages() {}

    public static File getDir(Context context) {
        File dir = new File(context.getFilesDir(), "wine-images");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    public static File getFile(Context context, String name) {
        return new File(getDir(context), name);
    }

    public static long getExpectedSize(String name) {
        Long size = SIZES.get(name);
        return size != null ? size : -1L;
    }

    public static boolean isReady(Context context, String name) {
        File file = getFile(context, name);
        long expected = getExpectedSize(name);
        return file.isFile() && (expected <= 0 ? file.length() > 0 : file.length() == expected);
    }

    public static boolean areAllReady(Context context) {
        for (String name : SIZES.keySet()) {
            if (!isReady(context, name)) return false;
        }
        return true;
    }

    public static long getTotalSize() {
        return TOTAL_SIZE;
    }

    public static long getSize(Context context, String name) {
        File cached = getFile(context, name);
        if (cached.isFile() && cached.length() > 0) return cached.length();
        return FileUtils.getSize(context, name);
    }

    /**
     * Downloads every Wine image as part of the single bundle archive.
     * See {@link BundleDownloader}.
     */
    public static boolean ensureDownloaded(Context context, ProgressListener listener,
                                           ImageFsInstaller.OnProgressListener installer) {
        return BundleDownloader.ensureDownloaded(context, listener, installer);
    }

    /**
     * Extracts a bundled/cached .tzst archive into destination.
     */
    public static boolean extract(Context context, String name, File destination, OnExtractFileListener listener) {
        File cached = getFile(context, name);
        long expected = getExpectedSize(name);
        if (cached.isFile() && (expected <= 0 ? cached.length() > 0 : cached.length() == expected)) {
            return TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, cached, destination, listener);
        }
        return TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, name, destination, listener);
    }
}
