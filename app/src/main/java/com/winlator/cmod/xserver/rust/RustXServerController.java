package com.winlator.cmod.xserver.rust;

import android.util.SparseArray;

import com.winlator.cmod.renderer.GPUImage;
import com.winlator.cmod.renderer.Texture;
import com.winlator.cmod.renderer.XServerRenderer;
import com.winlator.cmod.sysvshm.SysVSharedMemory;
import com.winlator.cmod.xconnector.XConnectorEpoll;
import com.winlator.cmod.xserver.Atom;
import com.winlator.cmod.xserver.Bitmask;
import com.winlator.cmod.xserver.Cursor;
import com.winlator.cmod.xserver.Drawable;
import com.winlator.cmod.xserver.Property;
import com.winlator.cmod.xserver.SHMSegmentManager;
import com.winlator.cmod.xserver.Visual;
import com.winlator.cmod.xserver.Window;
import com.winlator.cmod.xserver.WindowAttributes;
import com.winlator.cmod.xserver.WindowManager;
import com.winlator.cmod.xserver.XLock;
import com.winlator.cmod.xserver.XServer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/**
 * Mirror of the native Rust X11 server into the Java {@link XServer} object model.
 *
 * <p>The Java side owns no protocol state in Rust mode: it only creates {@link Window}/{@link Drawable}
 * objects so the existing renderers, task manager and frame counter keep working, and forwards input
 * commands to the native server.
 *
 * <p>Callbacks arrive on native threads, so all shared state is guarded by {@link #lock}. Renderer
 * notifications are issued after releasing the lock to avoid lock-order inversions with render threads.
 */
public class RustXServerController implements XServer.RustInputBackend, RustXServer.Listener {
    private final XServer xServer;
    private final String rendererLabel;
    private final Object lock = new Object();
    private final SparseArray<Window> windows = new SparseArray<>();
    private final SparseArray<Cursor> cursors = new SparseArray<>();
    private final SparseArray<GPUImage> presentTextures = new SparseArray<>();
    private volatile long handle;
    private volatile int rootId = -1;
    private volatile boolean started;
    private volatile boolean relativeMouse;
    private volatile int fpsLimit;

    public RustXServerController(XServer xServer) {
        this(xServer, "vulkan");
    }

    public RustXServerController(XServer xServer, String rendererLabel) {
        this.xServer = xServer;
        this.rendererLabel = rendererLabel != null && !rendererLabel.isEmpty() ? rendererLabel : "vulkan";
    }

    // ------------------------------------------------------------------ backend

    @Override
    public void start(String socketPath) {
        if (!RustXServer.isAvailable()) return;
        synchronized (lock) {
            if (started) return;
            if (handle == 0) {
                handle = RustXServer.nativeCreate(xServer.screenInfo.width, xServer.screenInfo.height, 32);
            }
            if (handle == 0) return;
            started = RustXServer.nativeStart(handle, socketPath, this);
            if (started) {
                if (relativeMouse) command(RustXServer.CMD_SET_RELATIVE, 1, 0);
                if (fpsLimit > 0) command(RustXServer.CMD_SET_FPS_LIMIT, fpsLimit, 0);
            }
        }
    }

    @Override
    public void stop() {
        long h;
        synchronized (lock) {
            if (!started) return;
            started = false;
            h = handle;
        }
        if (h != 0) RustXServer.nativeStop(h);
    }

    /** Releases the native server and invalidates all buffers. Call only after the renderer is gone. */
    public void destroy() {
        stop();
        long h;
        synchronized (lock) {
            h = handle;
            handle = 0;
            windows.clear();
            cursors.clear();
            presentTextures.clear();
            rootId = -1;
        }
        if (h != 0) RustXServer.nativeDestroy(h);
    }

    @Override
    public void pointerMove(int x, int y) {
        command(RustXServer.CMD_POINTER_MOVE, x, y);
    }

    @Override
    public void pointerMoveDelta(int dx, int dy) {
        command(RustXServer.CMD_POINTER_DELTA, dx, dy);
    }

    @Override
    public void pointerButton(int button, boolean pressed) {
        command(RustXServer.CMD_POINTER_BUTTON, button, pressed ? 1 : 0);
    }

    @Override
    public void key(int keycode, int keysym, boolean pressed) {
        command(RustXServer.CMD_KEY, keycode, keysym, pressed ? 1 : 0);
    }

    @Override
    public void setRelativeMouse(boolean enabled) {
        relativeMouse = enabled;
        command(RustXServer.CMD_SET_RELATIVE, enabled ? 1 : 0, 0);
    }

    @Override
    public void destroyWindow(int windowId) {
        command(RustXServer.CMD_DESTROY_WINDOW, windowId, 0);
    }

    @Override
    public void setFpsLimit(int fps) {
        fpsLimit = fps;
        command(RustXServer.CMD_SET_FPS_LIMIT, fps, 0);
    }

    @Override
    public void bringToFront(int windowId) {
        command(RustXServer.CMD_BRING_TO_FRONT, windowId, 0);
    }

    private void command(int cmd, int a, int b) {
        command(cmd, a, b, 0, 0, 0);
    }

    private void command(int cmd, int a, int b, int c) {
        command(cmd, a, b, c, 0, 0);
    }

    private void command(int cmd, int a, int b, int c, int d, int e) {
        long h = handle;
        if (h != 0 && started) RustXServer.nativeCommand(h, cmd, a, b, c, d, e);
    }

    // ---------------------------------------------------------------- callbacks

    @Override
    public void onWindowCreated(int id, int parentId, int x, int y, int width, int height,
                                int depth, boolean inputOutput, boolean overrideRedirect) {
        boolean isRoot = parentId < 0 || (parentId == 0 && rootId < 0);

        synchronized (lock) {
            if (windows.indexOfKey(id) >= 0) return;
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                if (isRoot) {
                    rootId = id;
                    Window root = xServer.windowManager.rootWindow;
                    windows.put(id, root);
                    setData(root.getContent(), id);
                }
                else {
                    Window parent = windows.get(parentId);
                    if (parent == null) parent = xServer.windowManager.rootWindow;

                    Visual visual = xServer.pixmapManager.getVisualForDepth((byte)depth);
                    if (visual == null) visual = xServer.pixmapManager.visual;

                    Drawable content = null;
                    if (inputOutput) {
                        content = new Drawable(id, width, height, visual);
                        setData(content, id);
                    }

                    Window window = new Window(id, content, x, y, width, height, null);
                    window.attributes.setWindowClass(inputOutput ? WindowAttributes.WindowClass.INPUT_OUTPUT
                                                                  : WindowAttributes.WindowClass.INPUT_ONLY);
                    window.attributes.setOverrideRedirect(overrideRedirect);
                    parent.addChild(window);
                    windows.put(id, window);
                    xServer.windowManager.addMirrorWindow(window);
                }
            }
        }
    }

    @Override
    public void onWindowDestroyed(int id) {
        Window window;
        boolean isRoot;
        synchronized (lock) {
            window = windows.get(id);
            if (window == null) return;
            isRoot = id == rootId;
            windows.remove(id);
            if (isRoot) rootId = -1;
            else try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                window.attributes.setMapped(false);
                Window parent = window.getParent();
                if (parent != null) parent.removeChild(window);
                xServer.windowManager.removeMirrorWindow(id);
            }
        }

        if (isRoot) return;
        xServer.windowManager.notifyMirrorUnmap(window);
        Texture texture = window.getContent() != null ? window.getContent().getTexture() : null;
        if (texture != null) destroyTexture(texture);
    }

    @Override
    public void onWindowMapped(int id) {
        Window window = getWindow(id);
        if (window == null) return;
        synchronized (lock) {
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                window.attributes.setMapped(true);
            }
        }
        markDirty(window.getContent());
        xServer.windowManager.notifyMirrorMap(window);
        xServer.windowManager.notifyMirrorContent(window);
    }

    @Override
    public void onWindowUnmapped(int id) {
        Window window = getWindow(id);
        if (window == null) return;
        synchronized (lock) {
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                window.attributes.setMapped(false);
            }
        }
        xServer.windowManager.notifyMirrorUnmap(window);
    }

    @Override
    public void onWindowGeometry(int id, int x, int y, int width, int height) {
        Window window = getWindow(id);
        if (window == null || id == rootId) return;

        boolean resized;
        Texture oldTexture = null;
        synchronized (lock) {
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                Drawable content = window.getContent();
                int oldWidth = content != null ? content.width : window.getWidth();
                int oldHeight = content != null ? content.height : window.getHeight();
                resized = oldWidth != width || oldHeight != height;

                if (resized && content != null) {
                    Drawable newContent = new Drawable(id, width, height, content.visual);
                    ByteBuffer buffer = buffer(id);
                    if (buffer != null && buffer.capacity() >= (long)width * height * 4) newContent.setData(buffer);
                    oldTexture = content.getTexture();
                    window.setContent(newContent);
                }

                window.setX((short)x);
                window.setY((short)y);
                window.setWidth((short)width);
                window.setHeight((short)height);
            }
        }

        if (oldTexture != null) destroyTexture(oldTexture);
        markDirty(window.getContent());
        xServer.windowManager.notifyMirrorGeometry(window, resized);
        if (resized) xServer.windowManager.notifyMirrorContent(window);
    }

    @Override
    public void onWindowBuffer(int id, int width, int height) {
        Window window = getWindow(id);
        if (window == null) return;

        if (id == rootId) {
            setData(window.getContent(), id);
            return;
        }

        boolean resized;
        Texture oldTexture = null;
        synchronized (lock) {
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                Drawable content = window.getContent();
                if (content == null) return;

                resized = content.width != width || content.height != height;
                if (resized) {
                    Drawable newContent = new Drawable(id, width, height, content.visual);
                    setData(newContent, id);
                    oldTexture = content.getTexture();
                    window.setContent(newContent);
                    window.setWidth((short)width);
                    window.setHeight((short)height);
                }
                else setData(content, id);
            }
        }

        if (oldTexture != null) destroyTexture(oldTexture);
        markDirty(window.getContent());
        xServer.windowManager.notifyMirrorGeometry(window, resized);
        xServer.windowManager.notifyMirrorContent(window);
    }

    @Override
    public void onWindowContent(int id) {
        Window window = getWindow(id);
        if (window == null) return;
        markDirty(window.getContent());
        xServer.windowManager.notifyMirrorContent(window);
    }

    @Override
    public void onWindowMetadata(int id, String name, String className, int pid, long hwnd, int windowGroup) {
        Window window = getWindow(id);
        if (window == null) return;

        ArrayList<Property> modified = new ArrayList<>();
        synchronized (lock) {
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                if (name != null && !name.isEmpty()) {
                    modified.add(addProperty(window, "WM_NAME", "UTF8_STRING", Property.Format.BYTE_ARRAY,
                        name.getBytes(StandardCharsets.UTF_8)));
                }
                if (className != null && !className.isEmpty()) {
                    String wmClass = className + "\0" + className + "\0";
                    modified.add(addProperty(window, "WM_CLASS", "STRING", Property.Format.BYTE_ARRAY,
                        wmClass.getBytes(XServer.LATIN1_CHARSET)));
                }
                if (pid > 0) {
                    modified.add(addProperty(window, "_NET_WM_PID", "CARDINAL", Property.Format.INT_ARRAY,
                        ints(pid)));
                }
                if (hwnd != 0) {
                    ByteBuffer data = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                    data.putLong(0, hwnd);
                    modified.add(addProperty(window, "_NET_WM_HWND", "INTEGER", Property.Format.INT_ARRAY,
                        data.array()));
                }

                int[] hints = new int[Window.WMHints.values().length];
                hints[Window.WMHints.FLAGS.ordinal()] = 1 << 6; // WindowGroupHint
                hints[Window.WMHints.INPUT.ordinal()] = 1;
                hints[Window.WMHints.WINDOW_GROUP.ordinal()] = windowGroup;
                modified.add(addProperty(window, "WM_HINTS", "WM_HINTS", Property.Format.INT_ARRAY, ints(hints)));

                // The native server owns the real _MESA_DRV* window properties used by
                // the FPS HUD; mirror a synthetic pair so findBestFrameRatingSnapshot
                // can pick the game window. Skip explorer (the desktop).
                String lowerClass = className != null
                    ? className.toLowerCase(java.util.Locale.ENGLISH) : "";
                // Only real game-sized windows; helper 1x1 windows must not claim the HUD
                // (changeFrameRatingVisibility locks onto the first window with the property).
                if (!lowerClass.isEmpty() && !lowerClass.contains("explorer") && !lowerClass.contains("wfm")
                        && window.getContent() != null
                        && window.getWidth() >= 320 && window.getHeight() >= 200) {
                    modified.add(addProperty(window, "_MESA_DRV", "STRING",
                        Property.Format.BYTE_ARRAY, new byte[]{'1'}));
                    modified.add(addProperty(window, "_MESA_DRV_RENDERER", "STRING",
                        Property.Format.BYTE_ARRAY, rendererLabel.getBytes(XServer.LATIN1_CHARSET)));
                    modified.add(addProperty(window, "_MESA_DRV_GPU_NAME", "STRING",
                        Property.Format.BYTE_ARRAY, "Adreno".getBytes(XServer.LATIN1_CHARSET)));
                }
            }
        }

        for (Property property : modified) xServer.windowManager.notifyMirrorProperty(window, property);
    }

    @Override
    public void onWindowPresent(int id, int pixmapId, int fd, int width, int height, int xOff, int yOff) {
        Window window = getWindow(id);
        if (window == null || window.getContent() == null) {
            XConnectorEpoll.closeFd(fd);
            return;
        }

        GPUImage image;
        synchronized (lock) {
            image = presentTextures.get(pixmapId);
            if (image == null || image.getHardwareBufferPtr() == 0) {
                try {
                    image = new GPUImage(fd);
                }
                catch (Throwable ignored) {
                    image = null;
                }
                if (image != null && image.getHardwareBufferPtr() != 0) {
                    presentTextures.put(pixmapId, image);
                }
                else if (image != null) {
                    image.destroy();
                    image = null;
                }
            }
        }
        // Rust re-sends the AHB every frame; the cached GPUImage owns the first one.
        XConnectorEpoll.closeFd(fd);
        if (image == null) return;

        Texture oldTexture;
        synchronized (lock) {
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                Drawable content = window.getContent();
                if (content == null) {
                    return;
                }
                oldTexture = content.getTexture();
                content.setTexture(image);
                content.setDirectScanout(true);
            }
        }
        if (oldTexture != null && oldTexture != image) destroyTexture(oldTexture);

        // Drive all window listeners (renderer, FPS HUD, profiling) for AHB presents,
        // including when scanout paused normal X rendering.
        xServer.windowManager.notifyMirrorContentAlways(window);
    }

    @Override
    public void onWindowCpu(int id) {
        Window window = getWindow(id);
        if (window == null || window.getContent() == null) return;

        Texture oldTexture;
        synchronized (lock) {
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                Drawable content = window.getContent();
                oldTexture = content.getTexture();
                // Keep a CPU texture: GL renderers dereference getTexture() unconditionally.
                content.setTexture(new Texture());
                content.setDirectScanout(false);
                setData(content, id);
            }
        }
        if (oldTexture != null) destroyTexture(oldTexture);

        markDirty(window.getContent());
        xServer.windowManager.notifyMirrorContent(window);
    }

    @Override
    public void onCursorChanged(int windowId, int cursorId, int hotX, int hotY,
                                int width, int height, boolean visible) {
        if (cursorId <= 0 || width <= 0 || height <= 0) return;

        Window target;
        Cursor cursor;
        boolean isRoot;
        synchronized (lock) {
            cursor = cursors.get(cursorId);
            if (cursor == null || cursor.cursorImage.width != width || cursor.cursorImage.height != height) {
                Drawable image = new Drawable(cursorId, width, height, xServer.pixmapManager.visual);
                setData(image, cursorId);
                cursor = new Cursor(cursorId, hotX, hotY, image, image, image);
                cursors.put(cursorId, cursor);
            }
            cursor.setVisible(visible);

            isRoot = windowId <= 0 || windowId == rootId || windowId == xServer.windowManager.rootWindow.id;
            target = isRoot ? xServer.windowManager.rootWindow : windows.get(windowId);
            if (target == null) return;

            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER, XServer.Lockable.CURSOR_MANAGER)) {
                target.attributes.setCursor(cursor);
                if (isRoot) xServer.cursorManager.setCursor(cursorId, cursor);
            }
        }

        xServer.windowManager.notifyMirrorAttributes(target,
            new Bitmask(WindowAttributes.FLAG_CURSOR));
        markDirty(cursor.cursorImage);
    }

    @Override
    public void onPointer(int x, int y) {
        try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER, XServer.Lockable.INPUT_DEVICE)) {
            xServer.pointer.setPosition(x, y);
        }
    }

    @Override
    public void onFocus(int windowId) {
        Window window;
        synchronized (lock) {
            window = windows.get(windowId);
            if (window == null) return;
            try (XLock ignored = xServer.lock(XServer.Lockable.WINDOW_MANAGER)) {
                // No z-order callback in the ABI: focus is the closest hint, raise like a click-to-focus WM.
                Window parent = window.getParent();
                if (parent != null) parent.moveChildAbove(window, null);
                xServer.windowManager.setFocus(window, WindowManager.FocusRevertTo.NONE);
            }
        }
        xServer.windowManager.notifyMirrorZOrder(window);
    }

    @Override
    public int getShmFd(int shmid) {
        SHMSegmentManager manager = xServer.getSHMSegmentManager();
        SysVSharedMemory sharedMemory = manager != null ? manager.getSysVSharedMemory() : null;
        return sharedMemory != null ? sharedMemory.getFd(shmid) : -1;
    }

    // ------------------------------------------------------------------ helpers

    private Window getWindow(int id) {
        synchronized (lock) {
            return windows.get(id);
        }
    }

    private ByteBuffer buffer(int drawableId) {
        long h = handle;
        return h != 0 ? RustXServer.nativeGetBuffer(h, drawableId) : null;
    }

    private void setData(Drawable drawable, int drawableId) {
        if (drawable == null) return;
        ByteBuffer buffer = buffer(drawableId);
        if (buffer != null) drawable.setData(buffer);
    }

    /** Java drawImage() normally flips this flag; the Rust server writes the buffer directly. */
    private static void markDirty(Drawable drawable) {
        Texture texture = drawable != null ? drawable.getTexture() : null;
        if (texture != null) texture.setNeedsUpdate(true);
    }

    private void destroyTexture(Texture texture) {
        XServerRenderer renderer = xServer.getRenderer();
        // No renderer yet means no GL thread; GPU/GL resources are reclaimed with the process.
        if (renderer == null || renderer.getXServerView() == null) return;
        renderer.getXServerView().queueEvent(texture::destroy);
    }

    private static Property addProperty(Window window, String name, String type,
                                        Property.Format format, byte[] data) {
        Property property = new Property(Atom.internAtom(name), Atom.internAtom(type), format, data);
        window.addProperty(property);
        return property;
    }

    private static byte[] ints(int... values) {
        ByteBuffer data = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) data.putInt(value);
        return data.array();
    }
}