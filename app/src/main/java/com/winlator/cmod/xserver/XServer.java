package com.winlator.cmod.xserver;

import android.util.SparseArray;

import com.winlator.cmod.core.CursorLocker;
import com.winlator.cmod.math.Mathf;
import com.winlator.cmod.renderer.XServerRenderer;
import com.winlator.cmod.winhandler.WinHandler;
import com.winlator.cmod.xserver.extensions.BigReqExtension;
import com.winlator.cmod.xserver.extensions.DRI3Extension;
import com.winlator.cmod.xserver.extensions.Extension;
import com.winlator.cmod.xserver.extensions.MITSHMExtension;
import com.winlator.cmod.xserver.extensions.PresentExtension;
import com.winlator.cmod.xserver.extensions.SyncExtension;

import java.nio.charset.Charset;
import java.util.EnumMap;
import java.util.concurrent.locks.ReentrantLock;

public class XServer {
    public enum Lockable {WINDOW_MANAGER, PIXMAP_MANAGER, DRAWABLE_MANAGER, GRAPHIC_CONTEXT_MANAGER, INPUT_DEVICE, CURSOR_MANAGER, SHMSEGMENT_MANAGER}

    /** Input sink for the native Rust X11 server. Null in the default Java mode. */
    public interface RustInputBackend {
        void start(String socketPath);
        void stop();
        void pointerMove(int x, int y);
        void pointerMoveDelta(int dx, int dy);
        void pointerButton(int button, boolean pressed);
        void key(int keycode, int keysym, boolean pressed);
        void setRelativeMouse(boolean enabled);
        void destroyWindow(int windowId);
        void setFpsLimit(int fps);
        void bringToFront(int windowId);
    }
    public static final short VERSION = 11;
    public static final String VENDOR_NAME = "Elbrus Technologies, LLC";
    public static final Charset LATIN1_CHARSET = Charset.forName("latin1");
    public final SparseArray<Extension> extensions = new SparseArray<>();
    public final ScreenInfo screenInfo;
    public final PixmapManager pixmapManager;
    public final ResourceIDs resourceIDs = new ResourceIDs(128);
    public final GraphicsContextManager graphicsContextManager = new GraphicsContextManager();
    public final SelectionManager selectionManager;
    public final DrawableManager drawableManager;
    public final WindowManager windowManager;
    public final CursorManager cursorManager;
    public final Keyboard keyboard = Keyboard.createKeyboard(this);
    public final Pointer pointer = new Pointer(this);
    public final InputDeviceManager inputDeviceManager;
    public final GrabManager grabManager;
    public final CursorLocker cursorLocker;
    private SHMSegmentManager shmSegmentManager;
    private XServerRenderer renderer;
    private WinHandler winHandler;
    private final EnumMap<Lockable, ReentrantLock> locks = new EnumMap<>(Lockable.class);
    private boolean relativeMouseMovement = false;
    private volatile boolean externalRelativeMode;
    private boolean simulateTouchScreen = false;
    private boolean isGrabbed = false;
    private XClient grabbingClient = null;
    private volatile RustInputBackend rustBackend = null;

    public XServer(ScreenInfo screenInfo) {
        this.screenInfo = screenInfo;
        cursorLocker = new CursorLocker(this);
        for (Lockable lockable : Lockable.values()) locks.put(lockable, new ReentrantLock());

        pixmapManager = new PixmapManager();
        drawableManager = new DrawableManager(this);
        cursorManager = new CursorManager(drawableManager);
        windowManager = new WindowManager(screenInfo, drawableManager);
        selectionManager = new SelectionManager(windowManager);
        inputDeviceManager = new InputDeviceManager(this);
        grabManager = new GrabManager(this);

        DesktopHelper.attachTo(this);
        setupExtensions();
    }

    public boolean isRelativeMouseMovement() {
        return relativeMouseMovement || externalRelativeMode;
    }

    /** Wayland pointer lock: host input must be delivered as relative motion. */
    public void setExternalRelativeMode(boolean on) {
        externalRelativeMode = on;
        cursorLocker.setEnabled(!isRelativeMouseMovement());
    }

    /** Input mirror used by the embedded Wayland compositor while no X client is drawing. */
    public interface InputSink {
        void onPointerMove(int x, int y);
        void onPointerButton(Pointer.Button button, boolean pressed);
        void onKey(int evdev, boolean pressed);
    }

    private volatile InputSink inputSink;

    public void setInputSink(InputSink sink) {
        inputSink = sink;
    }

    public boolean hasInputSink() {
        return inputSink != null;
    }

    private void sinkPointerMove() {
        InputSink sink = inputSink;
        if (sink != null) sink.onPointerMove(pointer.getX(), pointer.getY());
    }

    private void sinkPointerButton(Pointer.Button button, boolean pressed) {
        InputSink sink = inputSink;
        if (sink != null) sink.onPointerButton(button, pressed);
    }

    private void sinkKey(XKeycode xKeycode, boolean pressed) {
        InputSink sink = inputSink;
        if (sink != null) sink.onKey((xKeycode.id & 0xff) - 8, pressed);
    }

    public RustInputBackend getRustBackend() {
        return rustBackend;
    }

    public void setRustBackend(RustInputBackend rustBackend) {
        this.rustBackend = rustBackend;
    }

    public void setRelativeMouseMovement(boolean relativeMouseMovement) {
        this.relativeMouseMovement = relativeMouseMovement;
        cursorLocker.setEnabled(!isRelativeMouseMovement());
        RustInputBackend backend = rustBackend;
        if (backend != null) backend.setRelativeMouse(relativeMouseMovement);
    }

    public boolean isSimulateTouchScreen() { return simulateTouchScreen; }

    public void setSimulateTouchScreen(boolean simulateTouchScreen) {
        this.simulateTouchScreen = simulateTouchScreen;
    }

    public XServerRenderer getRenderer() {
        return renderer;
    }

    public void setRenderer(XServerRenderer renderer) {
        this.renderer = renderer;
    }

    // HostRenderer support for GL (Bannerlator full port)
    public void setHostRenderer(com.winlator.cmod.renderer.HostRenderer host) {
        if (host instanceof XServerRenderer) {
            this.renderer = (XServerRenderer) host;
        } else {
            // GL path uses its own listeners; keep X renderer null but store for debug
            this.renderer = null;
        }
        // keep reference for isNativeMode etc if needed
    }

    public void setRenderingEnabled(boolean enabled) {
        windowManager.setRenderingEnabled(enabled);
    }

    public WinHandler getWinHandler() {
        return winHandler;
    }

    public void setWinHandler(WinHandler winHandler) {
        this.winHandler = winHandler;
    }

    public SHMSegmentManager getSHMSegmentManager() {
        return shmSegmentManager;
    }

    public void setSHMSegmentManager(SHMSegmentManager shmSegmentManager) {
        this.shmSegmentManager = shmSegmentManager;
    }

    private class SingleXLock implements XLock {
        private final ReentrantLock lock;

        private SingleXLock(Lockable lockable) {
            this.lock = locks.get(lockable);
            lock.lock();
        }

        @Override
        public void close() {
            lock.unlock();
        }
    }

    private class MultiXLock implements XLock {
        private final Lockable[] lockables;

        private MultiXLock(Lockable[] lockables) {
            this.lockables = lockables;
            for (Lockable lockable : lockables) locks.get(lockable).lock();
        }

        @Override
        public void close() {
            for (int i = lockables.length - 1; i >= 0; i--) {
                locks.get(lockables[i]).unlock();
            }
        }
    }

    public XLock lock(Lockable lockable) {
        return new SingleXLock(lockable);
    }

    public XLock lock(Lockable... lockables) {
        return new MultiXLock(lockables);
    }

    public XLock lockAll() {
        return new MultiXLock(Lockable.values());
    }

    public Extension getExtensionByName(String name) {
        for (int i = 0; i < extensions.size(); i++) {
            Extension extension = extensions.valueAt(i);
            if (extension.getName().equals(name)) return extension;
        }
        return null;
    }

    public void injectPointerMove(int x, int y) {
        RustInputBackend backend = rustBackend;
        try (XLock lock = lock(Lockable.WINDOW_MANAGER, Lockable.INPUT_DEVICE)) {
            pointer.setPosition(Mathf.clamp(x, 0, screenInfo.width - 1), Mathf.clamp(y, 0, screenInfo.height - 1));
        }
        if (backend != null) backend.pointerMove(x, y);
        sinkPointerMove();
    }

    public void injectPointerMoveDelta(int dx, int dy) {
        RustInputBackend backend = rustBackend;
        try (XLock lock = lock(Lockable.WINDOW_MANAGER, Lockable.INPUT_DEVICE)) {
            // Do NOT clamp here: games derive mouse-look from the absolute delta of
            // MotionNotify coordinates. CursorLocker pulls the pointer back softly.
            pointer.setPosition(pointer.getX() + dx, pointer.getY() + dy);
            if (cursorLocker == null) pointer.clampPosition();
        }
        if (backend != null) backend.pointerMoveDelta(dx, dy);
        sinkPointerMove();
    }

    public void injectPointerButtonPress(Pointer.Button buttonCode) {
        RustInputBackend backend = rustBackend;
        try (XLock lock = lock(Lockable.WINDOW_MANAGER, Lockable.INPUT_DEVICE)) {
            pointer.setButton(buttonCode, true);
        }
        if (backend != null) {
            // Pin the native pointer to the visible cursor before the click: the
            // Java mirror may have been corrected by CursorLocker.
            if (!relativeMouseMovement) backend.pointerMove(pointer.getClampedX(), pointer.getClampedY());
            backend.pointerButton(buttonCode.code(), true);
        }
        sinkPointerButton(buttonCode, true);
    }

    public void injectPointerButtonRelease(Pointer.Button buttonCode) {
        RustInputBackend backend = rustBackend;
        try (XLock lock = lock(Lockable.WINDOW_MANAGER, Lockable.INPUT_DEVICE)) {
            pointer.setButton(buttonCode, false);
        }
        if (backend != null) {
            if (!relativeMouseMovement) backend.pointerMove(pointer.getClampedX(), pointer.getClampedY());
            backend.pointerButton(buttonCode.code(), false);
        }
        sinkPointerButton(buttonCode, false);
    }

    public void injectKeyPress(XKeycode xKeycode) {
        injectKeyPress(xKeycode, 0);
    }

    public void injectKeyPress(XKeycode xKeycode, int keysym) {
        RustInputBackend backend = rustBackend;
        try (XLock lock = lock(Lockable.WINDOW_MANAGER, Lockable.INPUT_DEVICE)) {
            keyboard.setKeyPress(xKeycode.id, keysym);
        }
        if (backend != null) backend.key(xKeycode.id, keysym, true);
        sinkKey(xKeycode, true);
    }

    public void injectKeyRelease(XKeycode xKeycode) {
        RustInputBackend backend = rustBackend;
        try (XLock lock = lock(Lockable.WINDOW_MANAGER, Lockable.INPUT_DEVICE)) {
            keyboard.setKeyRelease(xKeycode.id);
        }
        if (backend != null) backend.key(xKeycode.id, 0, false);
        sinkKey(xKeycode, false);
    }

    private void setupExtensions() {
        extensions.put(BigReqExtension.MAJOR_OPCODE, new BigReqExtension());
        extensions.put(MITSHMExtension.MAJOR_OPCODE, new MITSHMExtension());
        extensions.put(DRI3Extension.MAJOR_OPCODE, new DRI3Extension());
        extensions.put(PresentExtension.MAJOR_OPCODE, new PresentExtension());
        extensions.put(SyncExtension.MAJOR_OPCODE, new SyncExtension());
    }

    public <T extends Extension> T getExtension(int opcode) {
        return (T)extensions.get(opcode);
    }

    public synchronized void setGrabbed(boolean grabbed, XClient client) {
        this.isGrabbed = grabbed;
        this.grabbingClient = client;
    }

    public synchronized boolean isGrabbedBy(XClient client) {
        return isGrabbed && grabbingClient == client;
    }
}
