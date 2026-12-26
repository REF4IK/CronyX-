package com.winlator.cmod.xenvironment;

import android.content.Context;
import android.util.Log;

import com.winlator.cmod.contents.Downloader;
import com.winlator.cmod.core.TarCompressorUtils;

import java.io.File;

/**
 * Single-archive first-launch download: cronyx-bundle.tar.zst (tar + zstd at
 * level 22, window 128 MB — the same framing as the Proton .tzst archives)
 * contains every Wine image and component archive (plus libQnnHtpPrepare.so)
 * laid out at filesDir-relative paths (wine-images/..., downloaded-assets/...).
 * The archive is downloaded once with resume support and streamed out with
 * the existing zstd tar extractor; per-file readiness is still verified by
 * {@link WineImages} and {@link DownloadedAssets} exact-size checks.
 */
public final class BundleDownloader {
    private static final String TAG = "BundleDownloader";
    private static final String ARCHIVE_URL =
            "https://github.com/REF4IK/Components-Adrenotools-/releases/download/bundle/cronyx-bundle.tar.zst";
    private static final String ARCHIVE_NAME = "cronyx-bundle.tar.zst";
    private static final long ARCHIVE_SIZE = 576126541L;
    public static final long QNN_PREPARE_SIZE = 87913152L;
    private static final long TOTAL_UNCOMPRESSED =
            WineImages.getTotalSize() + DownloadedAssets.getTotalSize() + QNN_PREPARE_SIZE;

    private BundleDownloader() {}

    public static boolean areAllReady(Context context) {
        return WineImages.areAllReady(context) && DownloadedAssets.areAllReady(context);
    }

    private static void reportProgress(WineImages.ProgressListener listener, int percent, int[] lastPercent) {
        if (listener == null || percent == lastPercent[0]) return;
        lastPercent[0] = percent;
        listener.onProgress(percent);
    }

    private static long expectedSizeForEntry(String entryName) {
        if (entryName.startsWith("wine-images/")) {
            return WineImages.getExpectedSize(entryName.substring("wine-images/".length()));
        }
        if (entryName.startsWith("downloaded-assets/")) {
            String rest = entryName.substring("downloaded-assets/".length());
            if (rest.equals("libQnnHtpPrepare.so")) return QNN_PREPARE_SIZE;
            return DownloadedAssets.getExpectedSize(rest);
        }
        return -1L;
    }

    public static boolean ensureDownloaded(Context context, WineImages.ProgressListener listener,
                                           ImageFsInstaller.OnProgressListener installer) {
        if (areAllReady(context)) {
            int[] done = {-1};
            reportProgress(listener, 100, done);
            return true;
        }

        File bundleDir = new File(context.getFilesDir(), "bundle");
        if (!bundleDir.isDirectory()) bundleDir.mkdirs();
        File archive = new File(bundleDir, ARCHIVE_NAME);
        File part = new File(bundleDir, ARCHIVE_NAME + ".part");
        int[] lastPercent = {-1};

        if (!(archive.isFile() && archive.length() == ARCHIVE_SIZE)) {
            if (archive.exists()) archive.delete();
            if (part.isFile() && part.length() > ARCHIVE_SIZE) part.delete();

            ImageFsInstaller.Download file = new ImageFsInstaller.Download(
                    ARCHIVE_NAME, ARCHIVE_SIZE, part.isFile() ? part.length() : 0L);
            if (installer != null) installer.onDownloadStarted(file);

            boolean ok = false;
            for (int attempt = 0; attempt < 2 && !ok; attempt++) {
                ok = Downloader.downloadFile(ARCHIVE_URL, part, true, (downloaded, total) -> {
                    file.downloaded = downloaded;
                    int percent = (int) Math.min(70L, Math.max(0L, downloaded) * 70L / ARCHIVE_SIZE);
                    reportProgress(listener, percent, lastPercent);
                });
                if (ok && part.length() != ARCHIVE_SIZE) {
                    Log.e(TAG, "Archive size mismatch: expected " + ARCHIVE_SIZE + ", got " + part.length());
                    ok = false;
                    if (part.length() > ARCHIVE_SIZE) part.delete();
                }
            }

            if (!ok) {
                Log.e(TAG, "Failed to download " + ARCHIVE_NAME);
                return false;
            }
            if (archive.exists()) archive.delete();
            if (!part.renameTo(archive)) {
                Log.e(TAG, "Failed to finalize " + ARCHIVE_NAME);
                return false;
            }
        }

        reportProgress(listener, 70, lastPercent);
        if (!extractArchive(context, archive, listener, lastPercent)) {
            archive.delete();
            return false;
        }

        if (!areAllReady(context)) {
            Log.e(TAG, "Bundle extraction finished but files are missing");
            archive.delete();
            return false;
        }

        archive.delete();
        reportProgress(listener, 100, lastPercent);
        return true;
    }

    private static boolean extractArchive(Context context, File archive, WineImages.ProgressListener listener,
                                          int[] lastPercent) {
        File root = context.getFilesDir();
        String rootPath = root.getAbsolutePath();
        String rootPrefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        long[] extracted = {0};

        return TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, archive, root, (file, size) -> {
            String path = file.getPath();
            if (!path.startsWith(rootPrefix) && !path.equals(rootPath)) return null;
            String entryName = path.startsWith(rootPrefix)
                    ? path.substring(rootPrefix.length()).replace('\\', '/')
                    : path.replace('\\', '/');

            if (size > 0) {
                extracted[0] += size;
                int percent = (int) Math.min(99L,
                        70L + Math.min(extracted[0], TOTAL_UNCOMPRESSED) * 29L / TOTAL_UNCOMPRESSED);
                reportProgress(listener, percent, lastPercent);
            }

            long expected = expectedSizeForEntry(entryName);
            if (expected > 0 && file.isFile() && file.length() == expected) return null;

            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            return file;
        });
    }
}
