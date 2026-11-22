package com.winlator.cmod.contents;

import android.content.Context;
import android.util.Log;

import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.core.WineInfo;

import java.io.File;

/** Bundled D7VK (Direct3D 7 to Vulkan) wrapper, applied into a container prefix. */
public final class D7VKManager {
    private static final String TAG = "D7VK";
    private static final String BUNDLED_ASSET = "ddrawrapper/d7vk.tzst";

    private D7VKManager() {}

    public static boolean isD7VK(String selection) {
        return selection != null && selection.equalsIgnoreCase("d7vk");
    }

    public static boolean applyBundled(Context context, File windowsDir, WineInfo wineInfo) {
        if (wineInfo == null || wineInfo.path == null || wineInfo.path.isEmpty()) {
            Log.e(TAG, "Wine runtime path is unknown");
            return false;
        }

        File cacheDir = new File(context.getCacheDir(), "d7vk-bundled");
        FileUtils.delete(cacheDir);
        if (!cacheDir.mkdirs() && !cacheDir.isDirectory()) return false;

        try {
            if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, BUNDLED_ASSET, cacheDir)) {
                Log.e(TAG, "Cannot extract " + BUNDLED_ASSET);
                return false;
            }

            File source = new File(cacheDir, "syswow64/ddraw.dll");
            File targetDir = new File(windowsDir, "syswow64");
            File builtin = new File(wineInfo.path, "lib/wine/i386-windows/ddraw.dll");
            if (!source.isFile() || !builtin.isFile() || !targetDir.isDirectory()) {
                Log.e(TAG, "Missing D7VK or Wine ddraw files");
                return false;
            }

            // Wine's own ddraw is kept beside D7VK as ddraw_.dll (the proxy the wrapper expects).
            if (!FileUtils.copy(builtin, new File(targetDir, "ddraw_.dll"))) return false;
            return FileUtils.copy(source, new File(targetDir, "ddraw.dll"));
        } finally {
            FileUtils.delete(cacheDir);
        }
    }
}