package com.winlator.cmod.xenvironment;

import android.content.Context;
import android.util.Log;

import com.winlator.cmod.contents.Downloader;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bundled component archives (DXVK/VKD3D wrappers, graphics drivers and
 * WinComponents) downloaded on first launch from the Components-Adrenotools-
 * "components" release and cached under files/downloaded-assets/<asset path>.
 * Generic asset readers (FileUtils/TarCompressorUtils) prefer these cached
 * files over the APK assets directory.
 */
public final class DownloadedAssets {
    private static final String TAG = "DownloadedAssets";
    private static final String RELEASE_URL =
            "https://github.com/REF4IK/Components-Adrenotools-/releases/download/components/";

    private static final Map<String, Long> SIZES = new LinkedHashMap<>();
    private static final long TOTAL_SIZE;

    static {
        SIZES.put("dxwrapper/d8vk-1.0.tzst", 1128672L);
        SIZES.put("dxwrapper/dxvk-0.40.1.tzst", 5657871L);
        SIZES.put("dxwrapper/dxvk-0.96.tzst", 5898862L);
        SIZES.put("dxwrapper/dxvk-1.10.3.tzst", 7544894L);
        SIZES.put("dxwrapper/dxvk-1.5.5.tzst", 3024415L);
        SIZES.put("dxwrapper/dxvk-2.3.1.tzst", 3899869L);
        SIZES.put("dxwrapper/dxvk-2.3.1-arm64ec-gplasync.tzst", 7885836L);
        SIZES.put("dxwrapper/dxvk-2.4.1.tzst", 9121924L);
        SIZES.put("dxwrapper/dxvk-2.4.1-gplasync.tzst", 9131308L);
        SIZES.put("dxwrapper/dxvk-async-1.10.3.tzst", 10075341L);
        SIZES.put("dxwrapper/vkd3d-2.12-0.tzst", 2140490L);
        SIZES.put("dxwrapper/vkd3d-2.13-0.tzst", 2134905L);
        SIZES.put("dxwrapper/vkd3d-2.14.1-0.tzst", 2349256L);
        SIZES.put("dxwrapper/vkd3d-2.8-0.tzst", 1974187L);
        SIZES.put("graphics_driver/extra_libs.tzst", 21125721L);
        SIZES.put("graphics_driver/leegao_bcn.tzst", 3030791L);
        SIZES.put("graphics_driver/leegao_bcn_legacy.tzst", 1111581L);
        SIZES.put("graphics_driver/opengl_freedreno.tzst", 4203211L);
        SIZES.put("graphics_driver/opengl_zink.tzst", 17499538L);
        SIZES.put("graphics_driver/wrapper.tzst", 3815106L);
        SIZES.put("graphics_driver/wrapper-leegao.tzst", 2365265L);
        SIZES.put("wincomponents/ddraw.tzst", 166133L);
        SIZES.put("wincomponents/direct3d.tzst", 31207067L);
        SIZES.put("wincomponents/directmusic.tzst", 337109L);
        SIZES.put("wincomponents/directplay.tzst", 429728L);
        SIZES.put("wincomponents/directshow.tzst", 2209278L);
        SIZES.put("wincomponents/directsound.tzst", 434853L);
        SIZES.put("wincomponents/opengl.tzst", 8170693L);
        SIZES.put("wincomponents/vcrun2010.tzst", 1038731L);
        SIZES.put("wincomponents/vcrun2022.tzst", 6246056L);
        SIZES.put("wincomponents/xaudio.tzst", 2329991L);

        long total = 0;
        for (long size : SIZES.values()) total += size;
        TOTAL_SIZE = total;
    }

    private DownloadedAssets() {}

    public static long getTotalSize() {
        return TOTAL_SIZE;
    }

    public static File getDir(Context context) {
        File dir = new File(context.getFilesDir(), "downloaded-assets");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    public static File getFile(Context context, String assetPath) {
        return new File(getDir(context), assetPath);
    }

    public static long getExpectedSize(String assetPath) {
        Long size = SIZES.get(assetPath);
        return size != null ? size : -1L;
    }

    public static boolean isReady(Context context, String assetPath) {
        File file = getFile(context, assetPath);
        long expected = getExpectedSize(assetPath);
        return file.isFile() && (expected <= 0 ? file.length() > 0 : file.length() == expected);
    }

    public static boolean areAllReady(Context context) {
        for (String assetPath : SIZES.keySet()) {
            if (!isReady(context, assetPath)) return false;
        }
        return true;
    }

    private static void reportProgress(WineImages.ProgressListener listener, int percent, int[] lastPercent) {
        if (listener == null || percent == lastPercent[0]) return;
        lastPercent[0] = percent;
        listener.onProgress(percent);
    }

    /**
     * Downloads missing archives sequentially with resume support.
     * Partial files use the .part suffix and are renamed only after a full
     * size check, so a killed download is safely resumed on the next launch.
     */
    public static boolean ensureDownloaded(Context context, WineImages.ProgressListener listener,
                                           ImageFsInstaller.OnProgressListener installer) {
        File dir = getDir(context);
        long completed = 0;
        int[] lastPercent = {-1};

        for (Map.Entry<String, Long> entry : SIZES.entrySet()) {
            if (isReady(context, entry.getKey())) completed += entry.getValue();
        }

        if (completed == TOTAL_SIZE) {
            reportProgress(listener, 100, lastPercent);
            return true;
        }

        for (Map.Entry<String, Long> entry : SIZES.entrySet()) {
            String assetPath = entry.getKey();
            long expected = entry.getValue();
            if (isReady(context, assetPath)) continue;

            String fileName = assetPath.substring(assetPath.lastIndexOf('/') + 1);
            File target = new File(dir, assetPath);
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();

            if (target.exists()) target.delete();

            File part = new File(parent, fileName + ".part");
            if (part.isFile() && part.length() > expected) part.delete();

            boolean ok = false;
            for (int attempt = 0; attempt < 2 && !ok; attempt++) {
                final long base = completed;
                ImageFsInstaller.Download file = new ImageFsInstaller.Download(fileName, expected, part.length());
                if (installer != null) installer.onDownloadStarted(file);
                ok = Downloader.downloadFile(RELEASE_URL + fileName, part, true, (downloaded, total) -> {
                    file.downloaded = downloaded;
                    long overall = base + Math.max(0L, Math.min(downloaded, expected));
                    int percent = (int) Math.min(99L, overall * 100L / TOTAL_SIZE);
                    reportProgress(listener, percent, lastPercent);
                });

                if (ok) {
                    long length = part.length();
                    if (length != expected) {
                        Log.e(TAG, "Size mismatch for " + assetPath + ": expected " + expected + ", got " + length);
                        ok = false;
                        if (length > expected) part.delete();
                    }
                }
            }

            if (!ok) {
                Log.e(TAG, "Failed to download " + assetPath);
                return false;
            }

            if (target.exists()) target.delete();
            if (!part.renameTo(target)) {
                Log.e(TAG, "Failed to move " + part.getName() + " to " + target.getPath());
                return false;
            }

            completed += expected;
            reportProgress(listener, (int) Math.min(99L, completed * 100L / TOTAL_SIZE), lastPercent);
        }

        reportProgress(listener, 100, lastPercent);
        return true;
    }
}
