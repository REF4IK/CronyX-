package com.winlator.cmod.xserver.rust;

import java.nio.ByteBuffer;

/**
 * JNI façade for the native Rust X11 server ({@code libx11rust.so}).
 *
 * <p>Threading: all callbacks arrive on native server threads. The mirror layer
 * must synchronize its own state. Buffers returned by {@link #nativeGetBuffer}
 * stay valid until {@link #nativeDestroy(long)}.
 */
public final class RustXServer {
    private static final boolean LOADED;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("x11rust");
            loaded = true;
        }
        catch (Throwable ignored) {
        }
        LOADED = loaded;
    }

    private RustXServer() {}

    public static boolean isAvailable() {
        return LOADED;
    }

    /** Callbacks from the native server. Implemented by the Android mirror layer. */
    public interface Listener {
        void onWindowCreated(int id, int parentId, int x, int y, int width, int height,
                             int depth, boolean inputOutput, boolean overrideRedirect);

        void onWindowDestroyed(int id);

        void onWindowMapped(int id);

        void onWindowUnmapped(int id);

        void onWindowGeometry(int id, int x, int y, int width, int height);

        /** Backing buffer was (re)allocated; re-fetch it with {@link #nativeGetBuffer}. */
        void onWindowBuffer(int id, int width, int height);

        /** CPU pixels damaged; upload {@code id} on the renderer thread. */
        void onWindowContent(int id);

        void onWindowMetadata(int id, String name, String className, int pid, long hwnd, int windowGroup);

        /** DRI3/Present sent a new AHardwareBuffer over {@code fd}; takes ownership of the fd. */
        void onWindowPresent(int id, int pixmapId, int fd, int width, int height, int xOff, int yOff);

        /** Window went back to CPU content (clear any GPU texture). */
        void onWindowCpu(int id);

        void onCursorChanged(int windowId, int cursorId, int hotX, int hotY,
                             int width, int height, boolean visible);

        /** Server moved the pointer on its own (XWarpPointer). */
        void onPointer(int x, int y);

        void onFocus(int windowId);

        /** Resolve a guest SysV shm id to a file descriptor, or -1. */
        int getShmFd(int shmid);
    }

    public static final int CMD_POINTER_MOVE = 1;    // a=x b=y
    public static final int CMD_POINTER_DELTA = 2;   // a=dx b=dy
    public static final int CMD_POINTER_BUTTON = 3;  // a=button code (1..7) b=pressed
    public static final int CMD_KEY = 4;             // a=keycode b=keysym c=pressed
    public static final int CMD_SET_RELATIVE = 5;    // a=enabled
    public static final int CMD_DESTROY_WINDOW = 6;  // a=window id
    public static final int CMD_SET_FOCUS = 7;       // a=window id
    public static final int CMD_SET_FPS_LIMIT = 8;   // a=fps (0 = uncapped)
    public static final int CMD_BRING_TO_FRONT = 9;  // a=window id

    public static native long nativeCreate(int width, int height, int depth);

    public static native boolean nativeStart(long handle, String socketPath, Listener listener);

    public static native void nativeStop(long handle);

    public static native void nativeDestroy(long handle);

    /** Direct view of a drawable's pixels (RGBA8/BGRA8 as written by X11), or null. */
    public static native ByteBuffer nativeGetBuffer(long handle, int drawableId);

    /** Bytes per row of a drawable (0 if unknown). */
    public static native int nativeDrawableStride(long handle, int drawableId);

    public static native long nativeCommand(long handle, int cmd, int a, int b, int c, int d, int e);
}