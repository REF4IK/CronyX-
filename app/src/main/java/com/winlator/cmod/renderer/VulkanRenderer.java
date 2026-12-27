package com.winlator.cmod.renderer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.Surface;
import android.widget.Toast;

import com.winlator.cmod.R;
import com.winlator.cmod.core.SpatialUpscalerConfig;
import com.winlator.cmod.widget.FrameRating;
import com.winlator.cmod.widget.XServerView;
import com.winlator.cmod.xserver.Bitmask;
import com.winlator.cmod.xserver.Cursor;
import com.winlator.cmod.xserver.Drawable;
import com.winlator.cmod.xserver.Pointer;
import com.winlator.cmod.xserver.Window;
import com.winlator.cmod.xserver.WindowAttributes;
import com.winlator.cmod.xserver.WindowManager;
import com.winlator.cmod.xserver.XLock;
import com.winlator.cmod.xserver.XServer;

import java.util.ArrayList;

public class VulkanRenderer implements XServerRenderer, HostRenderer,
                                       WindowManager.OnWindowModificationListener,
                                       Pointer.OnPointerMotionListener {

    static { System.loadLibrary("vulkan_renderer"); }

    public final XServerView xServerView;
    private final XServer xServer;
    private long nativeHandle = 0;
    public static native long[] nativeLaunchPresents(long owner, boolean stop);
    public static native long[] nativeBenchmarkPresents(long owner, boolean stop);
    private static native void nativeBenchmarkInput();
    public volatile boolean benchmarkActive;
    private native double[] nativeBenchmarkGpu(long handle, boolean enabled);
    private native String nativeBenchmarkDevice(long handle);
    public double[] benchmarkGpu(boolean enabled) {
        synchronized (lock) { return nativeHandle == 0 || rendererClosed ? null : nativeBenchmarkGpu(nativeHandle,enabled); }
    }
    public String benchmarkDevice() {
        synchronized (lock) { return nativeHandle == 0 || rendererClosed ? null : nativeBenchmarkDevice(nativeHandle); }
    }
    public void benchmarkPresent(int id, int width, int height) {
        if (benchmarkActive && (fpsWindowId != -1 ? id == fpsWindowId :
                width == xServer.screenInfo.width && height == xServer.screenInfo.height)) nativeBenchmarkInput();
    }
    private final Object lock = new Object();

    public final ViewTransformation viewTransformation = new ViewTransformation();
    private boolean fullscreen = false;
    // Ползунок «Растяжение экрана» (0..1): 0 — aspect-fit, 1 — во весь экран. Действует,
    // пока fullscreen == true; живое управление из эффектов.
    private volatile float stretchAmount = 1.0f;
    private float magnifierZoom = 1.0f;
    private boolean screenOffsetYRelativeToCursor = false;
    public int surfaceWidth;
    public int surfaceHeight;
    private String[] unviewableWMClasses = null;
    private boolean cursorVisible = false;
    private volatile boolean nativeMode = false;
    private boolean requestedNativeMode = false;
    private String driverPath = null;
    private java.util.concurrent.ExecutorService initExecutor = null;
    private volatile boolean initComplete = false;
    private String driverLibraryName = null;
    private String nativeLibDir = null;
    private Drawable rootCursorDrawable;
    private Cursor lastCursor = null;
    private boolean xRenderingPausedForScanout = false;
    private int[] effectTypes = new int[0];
    private float[] effectParams = new float[0];
    private boolean effectsPresent = false;
    private volatile int spatialUpscalerMode = SpatialUpscalerConfig.MODE_OFF;
    private native int[] nativeSpatialStatus(long handle);
    public int[] spatialStatus() {
        synchronized (lock) {
            return rendererClosed || nativeHandle == 0 ? null : nativeSpatialStatus(nativeHandle);
        }
    }
    private int spatialSharpness = 50;
    private boolean rendererClosed = false;
    private int surfaceGeneration = 0;
    private int scanoutRevision = 0;

    private volatile ArrayList<RenderableWindow> renderableWindows = new ArrayList<>();
    private android.view.SurfaceControl scanoutGameSC;
    private android.view.SurfaceControl scanoutCursorSC;
    private android.view.Surface        scanoutGameSurface;
    private android.view.Surface        scanoutCursorSurface;

    public VulkanRenderer(XServerView xServerView, XServer xServer) {
        this.xServerView = xServerView;
        this.xServer = xServer;
        rootCursorDrawable = createRootCursorDrawable();
        xServer.windowManager.addOnWindowModificationListener(this);
        xServer.pointer.addOnPointerMotionListener(this);
    }

    private Drawable createRootCursorDrawable() {
        try {
            Context context = xServerView.getContext();
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            Bitmap bitmap = BitmapFactory.decodeResource(context.getResources(), R.drawable.cursor, options);
            return Drawable.fromBitmap(bitmap);
        } catch (Exception e) { return null; }
    }

    private native long nativeInit(Surface surface, int screenWidth, int screenHeight, String driverPath, String libraryName, String nativeLibDir);
    private native void nativeResize(long handle, int width, int height);
    private native void nativeDestroy(long handle);
    private native void nativeUpdateWindowContent(long handle, long id, java.nio.ByteBuffer pixels,
        short width, short height, short stride, int x, int y);
    private native void nativeUpdateWindowContentAHB(long handle, long id, long ahbPtr,
        short width, short height, int x, int y);
    private native void nativeSetTransform(long handle, float ox, float oy, float sx, float sy);
    private native void nativeSetPointerPos(long handle, short x, short y);
    private native void nativeSetCursorVisible(long handle, boolean visible);
    private native void nativeUpdateCursorImage(long handle, java.nio.ByteBuffer pixels,
        short width, short height, short hotX, short hotY);
    private native void nativeSetRenderList(long handle, long[] ids, int[] xs, int[] ys, int count);
    private native void nativeRemoveWindow(long handle, long id);

    private native void nativeInitScanout(long handle);
    private native void nativeDetachSurface(long handle);
    private native boolean nativeReattachSurface(long handle, android.view.Surface surface);
    private native void nativeDestroyScanout(long handle);
    private native void nativeSetScanoutDisabled(long handle, boolean disabled);
    private native void nativeScanoutSetBuffer(long handle, long ahbPtr, int x, int y, int w, int h, int fenceFd);
    private native void nativeScanoutSetCursorImage(long handle, java.nio.ByteBuffer pixels, short w, short h, short stride);
    private native void nativeScanoutSetCursorPos(long handle, short x, short y, short hotX, short hotY);
    private native boolean nativeIsScanoutActive(long handle);
    private native boolean nativeIsGameFrameDelivered(long handle);
    private native void nativeSetScanoutWindow(long handle, android.view.Surface game, android.view.Surface cursor);
    private native void nativeScanoutSetDst(long handle, int x, int y, int w, int h);
    private native void nativeSetVerboseLog(long handle, boolean v);
    private native void nativeDumpRendererInfo(long handle);
    private native void nativeSetFilterMode(long handle, int mode);
    private native void nativeSetSwapRB(long handle, boolean enabled);
    private native void nativeSetPresentMode(long handle, int mode);
    private native int[] nativeGetSupportedPresentModes(long handle);
    private native void nativeSetEffects(long handle, int[] types, float[] params, int count);
    private native void nativeClearEffects(long handle);
    private native boolean nativeHasEffects(long handle);
    private native void nativeSetSpatialUpscaler(long handle, int mode, int sharpness);
    private native boolean nativeLsfgSupported(long handle);
    private native String nativeLsfgCapsReason(long handle);
    private native void nativeSetFrameGenEngine(long handle, int kind);
    private native boolean nativeFrameGenSupported(long handle, int kind);
    private native String nativeFrameGenSupportReason(long handle, int kind);
    private native void nativeSetFrameGenArmed(long handle, boolean armed, int multiplier);
    private native void nativeSetLsfgCachePath(long handle, String path);
    private native void nativeSetFrameGenTuning(long handle, float flowScale, float refreshHz, int quality);
    private native void nativeSetFrameGenWfgFlowMinSide(long handle, int flowMinSide);
    private native void nativeSetFrameGenTargetRate(long handle, int targetRate);
    private native float[] nativeFrameGenStats(long handle);

    private static volatile boolean gpuImageChecked = false;

    private static long did(Drawable d) {
        return (long) System.identityHashCode(d);
    }

    public void onSurfaceCreated(Surface surface) {
        final int generation;
        synchronized (lock) {
            if (rendererClosed) return;
            initComplete = false;
            generation = ++surfaceGeneration;
            updateScanoutStateLocked();
        }
        if (!gpuImageChecked) { GPUImage.checkIsSupported(); gpuImageChecked = true; }
        if (initExecutor != null) {
            initExecutor.shutdownNow();
            try { initExecutor.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
        synchronized (lock) {
            if (rendererClosed || generation != surfaceGeneration) return;
            initExecutor = java.util.concurrent.Executors.newSingleThreadExecutor();
            initExecutor.execute(() -> initializeSurface(surface, generation));
        }
    }

    private void initializeSurface(Surface surface, int generation) {
        synchronized (lock) {
            if (rendererClosed || generation != surfaceGeneration || !surface.isValid()) return;
            if (nativeHandle != 0) {
                boolean ok = nativeReattachSurface(nativeHandle, surface);
                if (!ok) {
                    nativeDestroy(nativeHandle);
                    nativeHandle = 0;
                }
            }
            if (nativeHandle == 0) {
                nativeHandle = nativeInit(surface, xServer.screenInfo.width, xServer.screenInfo.height, driverPath, driverLibraryName, nativeLibDir);
                if (nativeHandle == 0) return;
                nativeSetPresentMode(nativeHandle, pendingPresentMode);
                nativeSetFilterMode(nativeHandle, pendingFilterMode);
                nativeSetSwapRB(nativeHandle, pendingSwapRB);
                if (pendingLsfgCachePath != null) nativeSetLsfgCachePath(nativeHandle, pendingLsfgCachePath);
                nativeSetFrameGenEngine(nativeHandle, pendingFgEngineKind);
                nativeSetFrameGenTuning(nativeHandle, pendingFgFlowScale, pendingFgRefreshHz, pendingFgQuality);
                nativeSetFrameGenWfgFlowMinSide(nativeHandle, pendingFgWfgFlowMinSide);
                nativeSetFrameGenTargetRate(nativeHandle, pendingFgTargetRate);
                if (pendingFgArmed) nativeSetFrameGenArmed(nativeHandle, true, pendingFgMultiplier);
            }
            nativeSetSpatialUpscaler(nativeHandle, spatialUpscalerMode, spatialSharpness);
            applyEffectsLocked();
            initComplete = true;
            updateScanoutStateLocked();
            updateTransform();
            nativeSetCursorVisible(nativeHandle, cursorVisible);
            nativeSetVerboseLog(nativeHandle, true);
            nativeDumpRendererInfo(nativeHandle);
        }
        queueSceneRefresh();
    }

    private void uploadAllMappedWindows() {
        try (XLock xl = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
            uploadWindowsRecursive(xServer.windowManager.rootWindow);
        }
    }

    private void uploadWindowsRecursive(Window window) {
        if (!window.attributes.isMapped()) return;
        if (window != xServer.windowManager.rootWindow) {
            onUpdateWindowContent(window);
        }
        for (Window child : window.getChildren()) {
            uploadWindowsRecursive(child);
        }
    }

    public void onSurfaceChanged(int width, int height) {
        surfaceWidth = width; surfaceHeight = height;
        viewTransformation.update(width, height, xServer.screenInfo.width, xServer.screenInfo.height);
        synchronized (lock) {
            if (nativeHandle != 0) { nativeResize(nativeHandle, width, height); updateTransform(); }
        }
    }

    public void onSurfaceDestroyed() {
        final int generation;
        final boolean wasNativeMode;
        synchronized (lock) {
            initComplete = false;
            generation = ++surfaceGeneration;
            wasNativeMode = nativeMode;
            nativeMode = false;
            ++scanoutRevision;
        }
        if (initExecutor != null) {
            initExecutor.shutdownNow();
            try { initExecutor.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            initExecutor = null;
        }
        synchronized (lock) {
            if (generation != surfaceGeneration) return;
            if (nativeHandle != 0) {
                nativeSetScanoutDisabled(nativeHandle, true);
                if (wasNativeMode) {
                    nativeDestroy(nativeHandle);
                    nativeHandle = 0;
                } else {
                    nativeDetachSurface(nativeHandle);
                }
            }
            updateScanoutStateLocked();
        }
    }

    public XServerView getXServerView() { return xServerView; }

    public XServerView getRendererView() { return xServerView; }

    public void setOnFrameRenderedListener(Runnable listener) {}

    public String getForceFullscreenWMClass() { return null; }

    public void setForceFullscreenWMClass(String wmClass) {}

    public void forceCleanup() {
        synchronized (lock) {
            rendererClosed = true;
            initComplete = false;
            ++surfaceGeneration;
            ++scanoutRevision;
            nativeMode = false;
        }
        if (initExecutor != null) {
            initExecutor.shutdownNow();
            try { initExecutor.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            initExecutor = null;
        }
        synchronized (lock) {
            if (nativeHandle != 0) {
                nativeSetScanoutDisabled(nativeHandle, true);
                nativeDestroy(nativeHandle);
                nativeHandle = 0;
            }
            updateScanoutStateLocked();
        }
    }

    private void releaseScanoutSurfaces() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try (android.view.SurfaceControl.Transaction txn = new android.view.SurfaceControl.Transaction()) {
                if (scanoutGameSC != null) txn.setVisibility(scanoutGameSC, false);
                if (scanoutCursorSC != null) txn.setVisibility(scanoutCursorSC, false);
                txn.apply();
            } catch (Exception e) {
                android.util.Log.w("VulkanRenderer", "Failed to hide scanout layers: " + e);
            }
        }
        if (scanoutGameSurface   != null) { scanoutGameSurface.release();   scanoutGameSurface   = null; }
        if (scanoutCursorSurface != null) { scanoutCursorSurface.release(); scanoutCursorSurface = null; }
        if (scanoutGameSC        != null) { scanoutGameSC.release();        scanoutGameSC        = null; }
        if (scanoutCursorSC      != null) { scanoutCursorSC.release();      scanoutCursorSC      = null; }
    }

    private void applyScanoutSwapTransform() {
        if (scanoutGameSC == null || android.os.Build.VERSION.SDK_INT < 29) return;
        try {
            android.view.SurfaceControl.Transaction txn = new android.view.SurfaceControl.Transaction();
            float[] matrix = pendingSwapRB
                ? new float[]{0f, 0f, 1f, 0f, 1f, 0f, 1f, 0f, 0f}
                : new float[]{1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
            float[] translation = new float[]{0f, 0f, 0f};
            java.lang.reflect.Method setColorTransform = android.view.SurfaceControl.Transaction.class.getMethod(
                "setColorTransform",
                android.view.SurfaceControl.class,
                float[].class,
                float[].class
            );
            setColorTransform.invoke(txn, scanoutGameSC, matrix, translation);
            txn.apply();
            txn.close();
        } catch (Exception e) {
            android.util.Log.w("VulkanRenderer", "Scanout color transform unavailable: " + e);
        }
    }

    private void updateTransform() {
        if (nativeHandle == 0) return;
        float zoom = magnifierZoom;
        float cx = surfaceWidth / 2f;
        float cy = surfaceHeight / 2f;
        if (fullscreen) {
            float t = Math.max(0f, Math.min(1f, stretchAmount));
            viewTransformation.update(surfaceWidth, surfaceHeight,
                xServer.screenInfo.width, xServer.screenInfo.height);
            if (t > 0f) {
                // Растяжение ползунком: сценовая трансформация интерполируется от aspect-fit
                // (sceneScale/sceneOffset, t=0) до fill всей поверхности (t=1, прежний
                // фиксированный fullscreen-stretch). Нативная формула: surface = ox + x*sx
                // (в единицах X-экрана, нормированных на surface), см. window.vert push.
                float sx = viewTransformation.sceneScaleX + (1f - viewTransformation.sceneScaleX) * t;
                float sy = viewTransformation.sceneScaleY + (1f - viewTransformation.sceneScaleY) * t;
                float ox = viewTransformation.sceneOffsetX * (1f - t);
                float oy = viewTransformation.sceneOffsetY * (1f - t);
                nativeSetTransform(nativeHandle,
                    ox * zoom + cx * (1f - zoom),
                    oy * zoom + cy * (1f - zoom),
                    sx * zoom, sy * zoom);
                int w = Math.round(viewTransformation.viewWidth + (surfaceWidth - viewTransformation.viewWidth) * t);
                int h = Math.round(viewTransformation.viewHeight + (surfaceHeight - viewTransformation.viewHeight) * t);
                nativeScanoutSetDst(nativeHandle,
                    (surfaceWidth - w) / 2,
                    (surfaceHeight - h) / 2,
                    w, h);
            } else {
                // Ползунок = 0: fullscreen-режим показывает aspect-fit letterbox.
                nativeSetTransform(nativeHandle,
                    viewTransformation.sceneOffsetX * zoom + cx * (1f - zoom),
                    viewTransformation.sceneOffsetY * zoom + cy * (1f - zoom),
                    viewTransformation.sceneScaleX * zoom, viewTransformation.sceneScaleY * zoom);
                nativeScanoutSetDst(nativeHandle,
                    viewTransformation.viewOffsetX,
                    viewTransformation.viewOffsetY,
                    viewTransformation.viewWidth,
                    viewTransformation.viewHeight);
            }
        } else {
            float py = 0;
            if (screenOffsetYRelativeToCursor) {
                short halfH = (short)(xServer.screenInfo.height / 2);
                py = Math.max(0, Math.min(xServer.pointer.getY() - halfH / 2.0f, halfH));
            }
            float baseOx = viewTransformation.sceneOffsetX;
            float baseOy = viewTransformation.sceneOffsetY - py;
            float baseSx = viewTransformation.sceneScaleX;
            float baseSy = viewTransformation.sceneScaleY;
            nativeSetTransform(nativeHandle,
                baseOx * zoom + cx * (1f - zoom),
                baseOy * zoom + cy * (1f - zoom),
                baseSx * zoom,
                baseSy * zoom);
            nativeScanoutSetDst(nativeHandle,
                viewTransformation.viewOffsetX,
                viewTransformation.viewOffsetY,
                viewTransformation.viewWidth,
                viewTransformation.viewHeight);
        }
    }

    public void updateScene() {
        ArrayList<RenderableWindow> newList = new ArrayList<>();
        try (XLock xl = xServer.lock(XServer.Lockable.WINDOW_MANAGER, XServer.Lockable.DRAWABLE_MANAGER)) {
            collectWindows(newList, xServer.windowManager.rootWindow,
                xServer.windowManager.rootWindow.getX(),
                xServer.windowManager.rootWindow.getY());
        }
        synchronized (lock) {
            renderableWindows = newList;
            pushRenderList(newList);
        }
    }

    private void collectWindows(ArrayList<RenderableWindow> list, Window window, int x, int y) {
        if (!window.attributes.isMapped()) return;
        if (window != xServer.windowManager.rootWindow) {
            boolean viewable = true;
            if (unviewableWMClasses != null) {
                String wc = window.getClassName();
                for (String cls : unviewableWMClasses) {
                    if (wc.contains(cls)) {
                        if (window.attributes.isEnabled()) window.disableAllDescendants();
                        viewable = false; break;
                    }
                }
            }
            if (viewable) list.add(new RenderableWindow(window.getContent(), x, y));
        }
        for (Window child : window.getChildren())
            collectWindows(list, child, child.getX() + x, child.getY() + y);
    }

    private void pushRenderList(ArrayList<RenderableWindow> list) {
        if (nativeHandle == 0) return;
        int screenW = xServer.screenInfo.width, screenH = xServer.screenInfo.height;

        int start = 0;
        for (int i = list.size() - 1; i >= 0; i--) {
            RenderableWindow rw = list.get(i);
            if (rw.content != null && rw.content.width >= screenW && rw.content.height >= screenH) {
                start = i; break;
            }
        }

        if (nativeMode && nativeIsScanoutActive(nativeHandle)) {
            ArrayList<RenderableWindow> ns = new ArrayList<>();
            for (int i = start; i < list.size(); i++) {
                RenderableWindow rw = list.get(i);
                if (rw.content != null && !rw.content.isDirectScanout()) ns.add(rw);
            }
            int n = ns.size();
            long[] ids = new long[n]; int[] xs = new int[n]; int[] ys = new int[n];
            for (int i = 0; i < n; i++) {
                ids[i] = did(ns.get(i).content);
                xs[i] = ns.get(i).rootX; ys[i] = ns.get(i).rootY;
            }
            nativeSetRenderList(nativeHandle, ids, xs, ys, n);
            return;
        }
        if (fullscreen) {
            int n = list.size() - start;
            if (n <= 0) { nativeSetRenderList(nativeHandle, new long[0], new int[0], new int[0], 0); return; }
            long[] ids = new long[n]; int[] xs = new int[n]; int[] ys = new int[n];
            for (int i = 0; i < n; i++) {
                RenderableWindow rw = list.get(start + i);
                ids[i] = did(rw.content);
                xs[i] = rw.rootX; ys[i] = rw.rootY;
            }
            nativeSetRenderList(nativeHandle, ids, xs, ys, n);
            return;
        }

        int n = list.size() - start;
        long[] ids = new long[n]; int[] xs = new int[n]; int[] ys = new int[n];
        for (int i = 0; i < n; i++) {
            RenderableWindow rw = list.get(start + i);
            ids[i] = did(rw.content);
            xs[i] = rw.rootX; ys[i] = rw.rootY;
        }
        nativeSetRenderList(nativeHandle, ids, xs, ys, n);
    }

    private void sendCursorToNative(Cursor cursor) {
        if (nativeHandle == 0) return;
        Drawable cd; short hotX = 0, hotY = 0;
        boolean effVis = cursorVisible;
        if (cursor != null) {
            if (!cursor.isVisible()) effVis = false;
            cd = cursor.cursorImage; hotX = (short)cursor.hotSpotX; hotY = (short)cursor.hotSpotY;
        } else { cd = rootCursorDrawable; }
        nativeSetCursorVisible(nativeHandle, effVis);
        if (effVis && cd != null && cd.getBuffer() != null) {
            synchronized (cd.renderLock) {
                nativeUpdateCursorImage(nativeHandle, cd.getBuffer(), cd.width, cd.height, hotX, hotY);
                if (nativeMode) {
                    java.nio.ByteBuffer buf = cd.getBuffer();
                    short stride = (short)(buf.capacity() / (cd.height * 4));
                    nativeScanoutSetCursorImage(nativeHandle, buf, cd.width, cd.height, stride);
                }
            }
        }
    }

    public void onUpdateWindowContentDirect(Window window, Drawable pixmap, short xOff, short yOff) {
        if (!nativeMode && window.id == fpsWindowId) {
            if (classicHudRef != null) classicHudRef.update();
        }
        synchronized (lock) {
            if (nativeHandle == 0 || pixmap == null) return;
            int rx = window.getRootX() + xOff, ry = window.getRootY() + yOff;
            synchronized (pixmap.renderLock) {
                if (pixmap.getTexture() instanceof GPUImage) {
                    GPUImage g = (GPUImage) pixmap.getTexture();
                    long ahbPtr = g.getHardwareBufferPtr();
                    if (ahbPtr != 0) {
                        if (nativeMode && pixmap.isDirectScanout() && nativeIsScanoutActive(nativeHandle)) {
                            int fence = g.unlock();
                            nativeScanoutSetBuffer(nativeHandle, ahbPtr,
                                rx, ry, pixmap.width, pixmap.height, fence);
                            g.lock();
                            java.nio.ByteBuffer lockedVd = g.getVirtualData();
                            if (lockedVd != null) pixmap.setData(lockedVd);
                        } else {
                            Drawable content = window.getContent();
                            long contentId = did(content);
                            // DRI3 pixmap dimensions can describe the backing,
                            // not the logical window. Only a full, unoffset
                            // present establishes an unambiguous SGSR source.
                            boolean fullRect = content != null && xOff == 0 && yOff == 0
                                    && content.width > 0 && content.height > 0
                                    && content.width == pixmap.width && content.height == pixmap.height
                                    && content.width == g.getWidth() && content.height == g.getHeight();
                            short logicalW = fullRect ? content.width : (short) 0;
                            short logicalH = fullRect ? content.height : (short) 0;
                            nativeUpdateWindowContentAHB(nativeHandle, contentId, ahbPtr,
                                logicalW, logicalH, rx, ry);
                        }
                        return;
                    }
                    java.nio.ByteBuffer vd = g.getVirtualData();
                    if (vd != null) {
                        short s = g.getStride() > 0 ? g.getStride() : pixmap.width;
                        nativeUpdateWindowContent(nativeHandle, did(window.getContent()), vd,
                            pixmap.width, pixmap.height, s, rx, ry);
                        return;
                    }
                }
                java.nio.ByteBuffer buf = pixmap.getBuffer();
                if (buf == null) return;
                short stride = (short)(buf.capacity() / (pixmap.height * 4));
                nativeUpdateWindowContent(nativeHandle, did(window.getContent()), buf,
                    pixmap.width, pixmap.height, stride, rx, ry);
            }
        }
    }

    @Override
    public void onUpdateWindowContent(Window window) {
        synchronized (lock) {
            if (nativeHandle == 0) return;
            Drawable drawable = window.getContent();
            if (drawable == null || !window.attributes.isMapped()) return;
            if (unviewableWMClasses != null) {
                String wc = window.getClassName();
                for (String cls : unviewableWMClasses) if (wc.contains(cls)) return;
            }
            int rx = window.getRootX(), ry = window.getRootY();
            synchronized (drawable.renderLock) {
                if (drawable.getTexture() instanceof GPUImage) {
                    GPUImage g = (GPUImage) drawable.getTexture();
                    long ahbPtr = g.getHardwareBufferPtr();
                    if (ahbPtr != 0) {
                        boolean scanoutNow = nativeMode && nativeIsScanoutActive(nativeHandle);
                        if (nativeMode && drawable.isDirectScanout() && scanoutNow) {
                            int fence = g.unlock();
                            nativeScanoutSetBuffer(nativeHandle, ahbPtr,
                                rx, ry, drawable.width, drawable.height, fence);
                            g.lock();
                            java.nio.ByteBuffer lockedVd = g.getVirtualData();
                            if (lockedVd != null) drawable.setData(lockedVd);
                            boolean delivered = nativeIsGameFrameDelivered(nativeHandle);

                            if (!xRenderingPausedForScanout && delivered) {
                                xServer.setRenderingEnabled(false);
                                xRenderingPausedForScanout = true;
                            }
                            if (classicHudRef != null) classicHudRef.update();
                        } else if (!scanoutNow) {
                            nativeUpdateWindowContentAHB(nativeHandle, did(drawable), ahbPtr,
                                drawable.width, drawable.height, rx, ry);
                        }
                        return;
                    }
                    java.nio.ByteBuffer vd = g.getVirtualData();
                    if (vd != null) {
                        short s = g.getStride() > 0 ? g.getStride() : drawable.width;
                        nativeUpdateWindowContent(nativeHandle, did(drawable), vd,
                            drawable.width, drawable.height, s, rx, ry);
                        return;
                    }
                }
                java.nio.ByteBuffer buf = drawable.getBuffer();
                if (buf == null) return;
                short stride = (short)(buf.capacity() / (drawable.height * 4));
                nativeUpdateWindowContent(nativeHandle, did(drawable), buf,
                    drawable.width, drawable.height, stride, rx, ry);
            }
        }
    }

    @Override
    public void onPointerMove(short x, short y) {
        synchronized (lock) {
            if (nativeHandle == 0) return;
            // Always draw the cursor inside the X screen bounds
            short px = xServer.pointer.getClampedX();
            short py = xServer.pointer.getClampedY();
            nativeSetPointerPos(nativeHandle, px, py);
            Window pw = xServer.inputDeviceManager.getPointWindow();
            Cursor cursor = pw != null ? pw.attributes.getCursor() : null;
            if (cursor != lastCursor) { lastCursor = cursor; sendCursorToNative(cursor); }
            if (nativeMode) {
                short hotX = 0, hotY = 0;
                if (cursor != null) { hotX = (short)cursor.hotSpotX; hotY = (short)cursor.hotSpotY; }
                nativeScanoutSetCursorPos(nativeHandle, px, py, hotX, hotY);
            }
            if (screenOffsetYRelativeToCursor) updateTransform();
        }
    }

    public void onDestroyWindow(Window window) {
        final long id = did(window.getContent());
        xServerView.queueEvent(() -> {
            synchronized (lock) {
                if (nativeHandle != 0) nativeRemoveWindow(nativeHandle, id);
            }
            updateScene();
        });
    }

    @Override public void onMapWindow(Window window) { xServerView.queueEvent(this::updateScene); }

    @Override
    public void onUnmapWindow(Window window) {
        final long id = did(window.getContent());
        xServerView.queueEvent(() -> {
            synchronized (lock) {
                if (nativeHandle != 0) nativeRemoveWindow(nativeHandle, id);
            }
            updateScene();
        });
    }

    @Override public void onChangeWindowZOrder(Window window) { xServerView.queueEvent(this::updateScene); }

    @Override
    public void onUpdateWindowGeometry(Window window, boolean resized) {
        xServerView.queueEvent(this::updateScene);
    }

    @Override
    public void onUpdateWindowAttributes(Window window, Bitmask mask) {
        if (mask.isSet(WindowAttributes.FLAG_CURSOR)) {
            synchronized (lock) {
                Window pw = xServer.inputDeviceManager.getPointWindow();
                if (pw == window) { lastCursor = window.attributes.getCursor(); sendCursorToNative(lastCursor); }
            }
        }
    }

    public void setCursorVisible(boolean visible) {
        cursorVisible = visible;
        synchronized (lock) {
            if (nativeHandle != 0) { nativeSetCursorVisible(nativeHandle, visible); if (visible) sendCursorToNative(lastCursor); }
        }
    }

    public boolean isCursorVisible() { return cursorVisible; }

    public void setNativeMode(boolean mode) {
        synchronized (lock) {
            if (rendererClosed || requestedNativeMode == mode) return;
            requestedNativeMode = mode;
            updateScanoutStateLocked();
        }
        queueSceneRefresh();
        final String msg = mode ? "Native Rendering+ Enabled" : "Native Rendering+ Disabled";
        xServerView.post(() -> Toast.makeText(xServerView.getContext(), msg, Toast.LENGTH_SHORT).show());
    }

    public boolean isNativeMode() { return nativeMode; }

    public boolean isNativeModeRequested() {
        synchronized (lock) { return requestedNativeMode; }
    }

    @Override
    public boolean supportsSpatialUpscaler() { return true; }

    @Override
    public void setSpatialUpscaler(int mode, int sharpness) {
        synchronized (lock) {
            if (rendererClosed) return;
            boolean changed = spatialUpscalerMode != mode;
            spatialUpscalerMode = SpatialUpscalerConfig.normalizeMode(mode);
            spatialSharpness = sharpness;
            if (nativeHandle != 0) {
                nativeSetSpatialUpscaler(nativeHandle, spatialUpscalerMode, sharpness);
                if (!changed) return;
            }
            updateScanoutStateLocked();
        }
        queueSceneRefresh();
    }

    public void disableScanoutForEffects() {
        synchronized (lock) {
            if (rendererClosed) return;
            effectsPresent = true;
            updateScanoutStateLocked();
        }
        queueSceneRefresh();
    }

    private boolean requiresCompositorLocked() {
        return effectsPresent || spatialUpscalerMode != SpatialUpscalerConfig.MODE_OFF
                || (pendingFgArmed && pendingFgEngineKind != FG_ENGINE_OFF);
    }

    /** Preserve the user's native-mode request while any compositor feature owns presentation. */
    private void updateScanoutStateLocked() {
        boolean blocked = requiresCompositorLocked();
        nativeMode = requestedNativeMode && !blocked && initComplete && !rendererClosed;
        xRenderingPausedForScanout = false;
        xServer.setRenderingEnabled(true);
        if (nativeHandle != 0) {
            // The native setter serializes teardown with an in-flight frame.
            nativeSetScanoutDisabled(nativeHandle, !nativeMode);
        }
        final int revision = ++scanoutRevision;
        xServerView.post(() -> applyScanoutState(revision));
    }

    /** SurfaceControl work stays on the UI thread and cannot revive a superseded state. */
    private void applyScanoutState(int revision) {
        synchronized (lock) {
            if (revision != scanoutRevision) return;
            if (!nativeMode || nativeHandle == 0 || !initComplete || rendererClosed) {
                releaseScanoutSurfaces();
            } else if (!nativeIsScanoutActive(nativeHandle)) {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    try {
                        releaseScanoutSurfaces();
                        android.view.SurfaceControl parent = (android.view.SurfaceControl) xServerView.getSurfaceControl();
                        if (parent == null) throw new IllegalStateException("SurfaceControl is not ready");
                        scanoutGameSC = new android.view.SurfaceControl.Builder()
                                .setParent(parent).setName("winlator_game").setOpaque(true).build();
                        scanoutGameSurface = new Surface(scanoutGameSC);
                        scanoutCursorSC = new android.view.SurfaceControl.Builder()
                                .setParent(parent).setName("winlator_cursor").setFormat(1).build();
                        scanoutCursorSurface = new Surface(scanoutCursorSC);
                        try (android.view.SurfaceControl.Transaction txn = new android.view.SurfaceControl.Transaction()) {
                            txn.setLayer(scanoutGameSC, 1).setLayer(scanoutCursorSC, 2)
                                    .setVisibility(scanoutGameSC, true).setVisibility(scanoutCursorSC, true);
                            if (android.os.Build.VERSION.SDK_INT >= 30) {
                                float targetFps = fpsLimit > 0 ? (float) fpsLimit
                                        : xServerView.getDisplay() != null ? xServerView.getDisplay().getRefreshRate() : 60f;
                                txn.setFrameRate(scanoutGameSC, targetFps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                            }
                            txn.apply();
                        }
                        applyScanoutSwapTransform();
                        nativeSetScanoutWindow(nativeHandle, scanoutGameSurface, scanoutCursorSurface);
                    } catch (Exception e) {
                        android.util.Log.w("VulkanRenderer", "Sibling SC failed, using child SC: " + e);
                        releaseScanoutSurfaces();
                        nativeInitScanout(nativeHandle);
                    }
                } else {
                    nativeInitScanout(nativeHandle);
                }
                updateTransform();
                sendCursorToNative(lastCursor);
            }
        }
        queueSceneRefresh();
    }

    private void queueSceneRefresh() {
        xServerView.queueEvent(() -> {
            synchronized (lock) {
                if (rendererClosed || !initComplete || nativeHandle == 0) return;
            }
            uploadAllMappedWindows();
            updateScene();
        });
    }

    public void setDriverInfo(String driverPath, String libraryName, String nativeLibDir) {
        this.driverPath = driverPath;
        this.driverLibraryName = libraryName;
        this.nativeLibDir = nativeLibDir;
        android.util.Log.d("Winlator_Renderer",
            "setDriverInfo: path=" + driverPath + " lib=" + libraryName);
    }

    public void setVerboseLog(boolean v) {
        synchronized (lock) { if (nativeHandle != 0) nativeSetVerboseLog(nativeHandle, v); }
    }

    public void dumpRendererInfo() {
        synchronized (lock) { if (nativeHandle != 0) nativeDumpRendererInfo(nativeHandle); }
    }

    public void setFilterMode(int mode) {
        pendingFilterMode = mode;
        synchronized (lock) { if (nativeHandle != 0) nativeSetFilterMode(nativeHandle, mode); }
    }

    public void setSwapRB(boolean enabled) {
        pendingSwapRB = enabled;
        synchronized (lock) { if (nativeHandle != 0) nativeSetSwapRB(nativeHandle, enabled); }
    }

    public void setVkPresentMode(int mode) {
        pendingPresentMode = mode;
        synchronized (lock) { if (nativeHandle != 0) nativeSetPresentMode(nativeHandle, mode); }
    }

    public int[] getSupportedPresentModes() {
        synchronized (lock) {
            if (nativeHandle != 0) return nativeGetSupportedPresentModes(nativeHandle);
        }
        return new int[0];
    }

    /**
     * Whether this device can run the native (compositor-side) LSFG chain:
     * Vulkan 1.3, required shader features enabled, storage-capable swapchain
     * format. False while the renderer is not up — "not yet known", not "no".
     */
    public boolean isLsfgNativeSupported() {
        synchronized (lock) {
            if (nativeHandle != 0) return nativeLsfgSupported(nativeHandle);
        }
        return false;
    }

    // Frame-gen engines. Off is always available; the other engines are gated
    // by their own device and format capabilities.
    public static final int FG_ENGINE_OFF     = 0;
    public static final int FG_ENGINE_CRONYFG = 1;
    public static final int FG_ENGINE_LSFG    = 2;
    public static final int FG_ENGINE_WFG     = 3;

    /** Selects the engine; takes effect immediately and is replayed on init. */
    public void setFrameGenEngine(int kind) {
        synchronized (lock) {
            if (rendererClosed) return;
            pendingFgEngineKind = kind;
            if (nativeHandle != 0) nativeSetFrameGenEngine(nativeHandle, kind);
            updateScanoutStateLocked();
        }
        queueSceneRefresh();
    }

    public boolean isFrameGenSupported(int kind) {
        synchronized (lock) {
            if (nativeHandle != 0) return nativeFrameGenSupported(nativeHandle, kind);
        }
        return false;
    }

    /** Human-readable verdict for the selected engine. */
    public String getFrameGenSupportReason(int kind) {
        synchronized (lock) {
            if (nativeHandle != 0) {
                String r = nativeFrameGenSupportReason(nativeHandle, kind);
                if (r != null) return r;
            }
        }
        return "renderer not started";
    }

    /**
     * Arm or disarm native LSFG frame generation. Changing this recreates the
     * swapchain (TRANSFER_DST usage + deeper image queue).
     *
     * @param multiplier requested 2x-4x ceiling.
     */
    public void setFrameGenArmed(boolean armed, int multiplier) {
        synchronized (lock) {
            if (rendererClosed) return;
            pendingFgArmed = armed;
            pendingFgMultiplier = multiplier;
            if (nativeHandle != 0) nativeSetFrameGenArmed(nativeHandle, armed, multiplier);
            updateScanoutStateLocked();
        }
        queueSceneRefresh();
    }

    /** Whether native frame generation is currently armed in the renderer. */
    public boolean isFrameGenArmed() { return pendingFgArmed; }

    /** Path to the SPIR-V cache built from the user's Lossless.dll. */
    public void setLsfgCachePath(String path) {
        pendingLsfgCachePath = path;
        synchronized (lock) {
            if (nativeHandle != 0) nativeSetLsfgCachePath(nativeHandle, path);
        }
    }

    /**
     * Live native frame-gen telemetry, or null when the renderer is down:
     * {generations trusted, generations planned, real fps, presented fps,
     * thermal status (-1 = no signal), GPU ms per generated frame (-1),
     * CronyFG flow short side in px (0 for LSFG)}.
     */
    public float[] getFrameGenStats() {
        synchronized (lock) {
            if (nativeHandle != 0) return nativeFrameGenStats(nativeHandle);
        }
        return null;
    }

    /** Flow scale (0.25-1.0), the panel's real refresh rate, and the CronyFG quality preset (0..5). */
    public void setFrameGenTuning(float flowScale, float refreshHz, int quality) {
        pendingFgFlowScale = flowScale;
        pendingFgRefreshHz = refreshHz;
        pendingFgQuality = quality;
        synchronized (lock) {
            if (nativeHandle != 0) nativeSetFrameGenTuning(nativeHandle, flowScale, refreshHz, quality);
        }
    }

    /** WFG/DIS flow resolution preset: Fast=180 or Balanced=252. */
    public void setFrameGenWfgFlowMinSide(int flowMinSide) {
        pendingFgWfgFlowMinSide = flowMinSide >= 252 ? 252 : 180;
        synchronized (lock) {
            if (nativeHandle != 0) {
                nativeSetFrameGenWfgFlowMinSide(nativeHandle, pendingFgWfgFlowMinSide);
            }
        }
    }

    /**
     * Adaptive output-FPS target, 0 = fixed multiplier. Takes effect live;
     * replayed on renderer init like the other FG settings.
     */
    public void setFrameGenTargetRate(int targetRate) {
        pendingFgTargetRate = Math.max(0, targetRate);
        synchronized (lock) {
            if (nativeHandle != 0) nativeSetFrameGenTargetRate(nativeHandle, pendingFgTargetRate);
        }
    }

    /** Human-readable verdict, naming the first gate that failed. */
    public String getLsfgCapsReason() {
        synchronized (lock) {
            if (nativeHandle != 0) {
                String r = nativeLsfgCapsReason(nativeHandle);
                if (r != null) return r;
            }
        }
        return "renderer not started";
    }
    public void setNativeColorFormat(int format) {}
    public int getNativeColorFormat() { return 0; }

    private FrameRating classicHudRef = null;
    private volatile int fpsWindowId = -1;

    public void setFpsWindowId(int id) { fpsWindowId = id; }

    public void setFrameRating(Object fr) {
        if (fr instanceof FrameRating) classicHudRef = (FrameRating) fr;
    }

    public boolean isFullscreen() { return fullscreen; }
    public void toggleFullscreen() { fullscreen = !fullscreen; synchronized (lock) { updateTransform(); } xServerView.queueEvent(this::updateScene); }
    @Override public float getStretchAmount() { return fullscreen ? Math.max(0f, Math.min(1f, stretchAmount)) : 0f; }
    public void setStretchAmount(float amount) {
        stretchAmount = amount;
        synchronized (lock) { updateTransform(); }
        xServerView.requestRender();
    }
    public void setScreenOffsetYRelativeToCursor(boolean b) { screenOffsetYRelativeToCursor = b; synchronized (lock) { updateTransform(); } }
    public boolean isScreenOffsetYRelativeToCursor() { return screenOffsetYRelativeToCursor; }
    public void setMagnifierZoom(float zoom) {
        magnifierZoom = zoom;
        synchronized (lock) { updateTransform(); }
    }
    public float getMagnifierZoom() { return magnifierZoom; }
    public void setUnviewableWMClasses(String... classes) { this.unviewableWMClasses = classes; }
    public String[] getUnviewableWMClasses() { return unviewableWMClasses; }
    private int fpsLimit = 0;
    private int     pendingPresentMode    = 2;
    private int     pendingFilterMode     = 0;
    private boolean pendingSwapRB         = false;
    private boolean pendingFgArmed        = false;
    private int     pendingFgMultiplier   = 2;
    private int     pendingFgEngineKind   = FG_ENGINE_LSFG;
    private float   pendingFgFlowScale    = 0.8f;
    private int     pendingFgQuality      = 2;
    private int     pendingFgWfgFlowMinSide = 180;
    private float   pendingFgRefreshHz    = 0f;
    private int     pendingFgTargetRate   = 0;
    private String  pendingLsfgCachePath  = null;
    public int getFpsLimit() { return fpsLimit; }
    public void setFpsLimit(int limit) {
        this.fpsLimit = limit;
        if (android.os.Build.VERSION.SDK_INT >= 30 && scanoutGameSC != null) {
            float targetFps = limit > 0 ? (float)limit
                : xServerView.getDisplay() != null
                    ? xServerView.getDisplay().getRefreshRate() : 60f;
            new android.view.SurfaceControl.Transaction()
                .setFrameRate(scanoutGameSC, targetFps,
                    android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                .apply();
        }
    }
    public int getSurfaceWidth() { return surfaceWidth; }
    public int getSurfaceHeight() { return surfaceHeight; }
    public void requestRender() {}

    // ============ Effect API ============
    public static final int EFFECT_NONE = 0;
    public static final int EFFECT_COLOR = 1;
    public static final int EFFECT_FXAA = 2;
    public static final int EFFECT_CRT = 3;
    public static final int EFFECT_TOON = 4;
    public static final int EFFECT_VIGNETTE = 5;
    public static final int EFFECT_SEPIA = 6;
    public static final int EFFECT_BLUR = 7;
    public static final int EFFECT_PIXELATE = 8;
    public static final int EFFECT_GRAYSCALE = 9;
    public static final int EFFECT_SHARPEN = 10;
    public static final int EFFECT_SMOOTH = 11;
    public static final int EFFECT_HDR = 12;
    public static final int EFFECT_NTSC = 13;

    public void setEffects(int[] types, float[][] paramsArr) {
        synchronized (lock) {
            if (rendererClosed) return;
            effectTypes = types != null ? types.clone() : new int[0];
            int count = effectTypes.length;
            effectParams = new float[count * 8];
            for (int i = 0; i < count; i++) {
                if (paramsArr != null && i < paramsArr.length && paramsArr[i] != null) {
                    int len = Math.min(paramsArr[i].length, 8);
                    System.arraycopy(paramsArr[i], 0, effectParams, i * 8, len);
                }
            }
            effectsPresent = count > 0;
            updateScanoutStateLocked();
            applyEffectsLocked();
        }
        queueSceneRefresh();
    }

    public void clearEffects() {
        setEffects(null, null);
    }

    private void applyEffectsLocked() {
        if (nativeHandle == 0) return;
        if (effectTypes.length == 0) nativeClearEffects(nativeHandle);
        else nativeSetEffects(nativeHandle, effectTypes, effectParams, effectTypes.length);
    }

    public boolean hasEffects() {
        synchronized (lock) { return nativeHandle != 0 && nativeHasEffects(nativeHandle); }
    }

    private static class RenderableWindow {
        public final Drawable content; public int rootX, rootY;
        public RenderableWindow(Drawable c, int x, int y) { content=c; rootX=x; rootY=y; }
    }
}

