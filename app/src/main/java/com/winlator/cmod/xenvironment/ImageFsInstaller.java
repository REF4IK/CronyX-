package com.winlator.cmod.xenvironment;

import android.content.Context;
import com.winlator.cmod.R;
import com.winlator.cmod.SettingsFragment;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.WineInfo;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

public abstract class ImageFsInstaller {
    public static final byte LATEST_VERSION = 21;

    public enum Stage {
        DOWNLOADING,
        INSTALLING
    }

    public interface OnProgressListener {
        void onProgress(int progress);
        void onFinished(boolean success);
        default void onStageChanged(Stage stage) {}
        default void onDownloadStarted(Download download) {}
    }

    // The UI samples the byte counter instead of recomposing for every 8 KiB read.
    public static final class Download {
        public final String name;
        public final long size;
        public volatile long downloaded;

        Download(String name, long size, long existing) {
            this.name = name;
            this.size = size;
            this.downloaded = existing;
        }
    }

    private static void resetContainerImgVersions(Context context) {
        ContainerManager manager = new ContainerManager(context);
        for (Container container : manager.getContainers()) {
            String imgVersion = container.getExtra("imgVersion");
            String wineVersion = container.getWineVersion();
            if (!imgVersion.isEmpty() && WineInfo.isMainWineVersion(wineVersion) && Short.parseShort(imgVersion) <= 5) {
                container.putExtra("wineprefixNeedsUpdate", "t");
            }

            container.putExtra("imgVersion", null);
            container.saveData();
        }
    }

    private static boolean installWineFromAssets(final Context context) {
        String[] versions = context.getResources().getStringArray(R.array.wine_entries);
        File rootDir = ImageFs.find(context).getRootDir();
        
        // Use parallel processing for faster extraction
        int numThreads = Math.min(versions.length, Runtime.getRuntime().availableProcessors());
        ExecutorService executor = Executors.newFixedThreadPool(numThreads);
        CompletionService<Boolean> completionService = new ExecutorCompletionService<>(executor);
        ArrayList<Future<Boolean>> futures = new ArrayList<>();
        
        for (String version : versions) {
            futures.add(completionService.submit(() -> {
                File outFile = new File(rootDir, "/opt/" + version);
                outFile.mkdirs();
                boolean ok = WineImages.extract(context, version + ".tzst", outFile, null);
                if (!ok) android.util.Log.e("ImageFsInstaller", "Failed to extract " + version);
                return ok;
            }));
        }
        
        // Wait for all extractions to complete
        boolean allOk = true;
        for (Future<Boolean> future : futures) {
            try {
                if (!future.get()) allOk = false;
            } catch (Exception e) {
                e.printStackTrace();
                allOk = false;
            }
        }
        
        executor.shutdown();
        return allOk;
    }

    private static boolean ensureAllImagesDownloaded(final Context context, final OnProgressListener listener) {
        final long wineTotal = WineImages.getTotalSize();
        final long componentsTotal = DownloadedAssets.getTotalSize();
        final long total = wineTotal + componentsTotal;
        int[] lastPercent = {-1};

        WineImages.ProgressListener scaled = percent -> {
            long packed = percent * wineTotal / 100L;
            int overall = (int) Math.min(100L, packed * 100L / total);
            if (listener != null && overall != lastPercent[0]) {
                lastPercent[0] = overall;
                listener.onProgress(overall);
            }
        };
        if (!WineImages.ensureDownloaded(context, scaled, listener)) return false;

        WineImages.ProgressListener scaledComponents = percent -> {
            long packed = wineTotal + percent * componentsTotal / 100L;
            int overall = (int) Math.min(100L, packed * 100L / total);
            if (listener != null && overall != lastPercent[0]) {
                lastPercent[0] = overall;
                listener.onProgress(overall);
            }
        };
        return DownloadedAssets.ensureDownloaded(context, scaledComponents, listener);
    }

    public static void installFromAssets(final Context context) {
        installFromAssets(context, null);
    }

    public static void installFromAssets(final Context context, final OnProgressListener listener) {
        ImageFs imageFs = ImageFs.find(context);
        File rootDir = imageFs.getRootDir();

        SettingsFragment.resetEmulatorsVersion(context);
        
        // Use parallel processing for faster extraction
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            boolean imagesReady = WineImages.areAllReady(context) && DownloadedAssets.areAllReady(context);
            if (listener != null) {
                listener.onStageChanged(imagesReady ? Stage.INSTALLING : Stage.DOWNLOADING);
                listener.onProgress(0);
            }
            if (!imagesReady && !ensureAllImagesDownloaded(context, listener)) {
                if (listener != null) listener.onFinished(false);
                executor.shutdown();
                return;
            }

            if (listener != null) {
                listener.onStageChanged(Stage.INSTALLING);
                listener.onProgress(0);
            }

            clearRootDir(rootDir);
            final byte compressionRatio = 28; // ZSTD level 10: ~28% of uncompressed
            final long contentLength = (long)(WineImages.getSize(context, WineImages.IMAGEFS) * (100.0f / compressionRatio));
            AtomicLong totalSizeRef = new AtomicLong();

            boolean success = WineImages.extract(context, WineImages.IMAGEFS, rootDir, (file, size) -> {
                if (size > 0) {
                    long totalSize = totalSizeRef.addAndGet(size);
                    final int progress = Math.min(100, (int)(((float)totalSize / contentLength) * 100));
                    if (listener != null) listener.onProgress(progress);
                }
                return file;
            });

            if (success) {
                success = installWineFromAssets(context);
                if (success) {
                    installGuestLibraries(rootDir);
                    imageFs.createImgVersionFile(LATEST_VERSION);
                    resetContainerImgVersions(context);
                }
            }

            if (listener != null) listener.onFinished(success);
            executor.shutdown();
        });
    }

    public static void downloadMissingImages(final Context context, final OnProgressListener listener) {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            if (listener != null) {
                listener.onStageChanged(Stage.DOWNLOADING);
                listener.onProgress(0);
            }
            boolean success = ensureAllImagesDownloaded(context, listener);
            if (listener != null) listener.onFinished(success);
            executor.shutdown();
        });
    }

    private static void clearRootDir(File rootDir) {
        if (rootDir.isDirectory()) {
            File[] files = rootDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isDirectory()) {
                        String name = file.getName();
                        if (name.equals("home")) {
                            continue;
                        }
                    }
                    FileUtils.delete(file);
                }
            }
        }
        else rootDir.mkdirs();
    }
    
    private static void installGuestLibraries(File rootDir) {
        // Install guest libraries for ALSA-Reflector functionality
        File guestLibDir = new File(rootDir, "/usr/lib/winlator/guest");
        guestLibDir.mkdirs();
        
        File guestLib = new File(guestLibDir, "libevshim_guest.so");
        if (!guestLib.exists()) {
            try {
                guestLib.createNewFile();
                android.util.Log.d("ImageFsInstaller", "Guest library placeholder created: " + guestLib.getPath());
            } catch (Exception e) {
                android.util.Log.e("ImageFsInstaller", "Failed to create guest library: " + e.getMessage());
            }
        }
    }
}
