package com.winlator.cmod.inputcontrols;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import com.winlator.cmod.BuildConfig;
import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.core.MmkvPreferences;

import java.io.File;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.Locale;

/** One game session: current input snapshot and a leased return channel for real game effects. */
public final class GameRumbleSession implements AutoCloseable {
    public static final String PREF_ENABLED = "game_rumble_enabled";
    public static final String PREF_TARGET = "game_rumble_target";
    public static final String PREF_INTENSITY = "game_rumble_intensity";
    private static final String TAG = "GameRumble";
    private static final int RECEIVE_TIMEOUT_MS = 200;
    private static final int OUTPUT_REFRESH_MS = 500;
    private static volatile GameRumbleSession active;
    private static final boolean NATIVE_AVAILABLE;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("cmodinput");
            loaded = true;
        } catch (LinkageError error) {
            if (BuildConfig.DEBUG) Log.e(TAG, "Input snapshot library unavailable", error);
        }
        NATIVE_AVAILABLE = loaded;
    }

    private final Context context;
    private final SharedPreferences preferences = new MmkvPreferences();
    private final GameRumbleDispatcher output;
    private final GameRumbleMixer mixer = new GameRumbleMixer();
    private final GamepadState inputState = new GamepadState();
    private DatagramSocket socket;
    private File snapshotFile;
    private long writer;
    private long token;
    private int generation;
    private int target;
    private int intensity;
    private int controllerDeviceId = -1;
    // Preserve manual routing between device changes, including temporary input disable.
    private int targetDeviceId = Integer.MIN_VALUE;
    private boolean enabled;
    private boolean closed;
    private boolean paused;
    private boolean connected;
    private boolean inputEnabled = true;
    private int dispatchedLow;
    private int dispatchedHigh;
    private long dispatchedAt;
    private long dispatchedUntil;
    private boolean testing;
    private long testUntil;
    private long phoneRumbleUntil;
    private String preparationError;

    public GameRumbleSession(Context context) {
        Context application = context.getApplicationContext();
        this.context = application != null ? application : context;
        enabled = preferences.getBoolean(PREF_ENABLED, true);
        target = Math.max(0, Math.min(3, preferences.getInt(PREF_TARGET, GameRumbleOutput.TARGET_PHONE)));
        intensity = Math.max(0, Math.min(100, preferences.getInt(PREF_INTENSITY, 100)));
        output = new GameRumbleDispatcher(this.context);
        output.setTarget(target);
        output.setIntensity(intensity);
        active = this;
    }

    public static GameRumbleSession getActive() { return active; }

    /** Called on the launch worker, after the old Wine process has exited. */
    public synchronized void prepare(EnvVars env) throws IOException {
        prepare(env, new File(context.getFilesDir(), "cmod-input-sessions"), null);
    }

    /** PRoot uses the same backing file through its path inside the guest root. */
    public synchronized void prepare(EnvVars env, File directory, String guestDirectory) throws IOException {
        if (closed) throw new IOException("Game input session is closed");
        stopGuest();
        if (!NATIVE_AVAILABLE) throw new IOException("libcmodinput.so is missing");
        preparationError = null;
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create input session directory");
        DatagramSocket nextSocket = new DatagramSocket(null);
        File nextFile = null;
        long nextWriter = 0;
        try {
            nextSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            nextSocket.setSoTimeout(RECEIVE_TIMEOUT_MS);
            nextFile = File.createTempFile("pad-", ".mem", directory);
            long nextToken;
            SecureRandom random = new SecureRandom();
            do { nextToken = random.nextLong(); } while (nextToken == 0);
            nextWriter = nativeCreate(nextFile.getAbsolutePath(), nextToken, nextSocket.getLocalPort());
            if (nextWriter == 0) throw new IOException("Cannot map input snapshot");
            socket = nextSocket;
            snapshotFile = nextFile;
            writer = nextWriter;
            token = nextToken;
            publishLocked();
            env.put("CMOD_INPUT_FILE", guestDirectory != null
                    ? guestDirectory + "/" + nextFile.getName() : nextFile.getAbsolutePath());
            env.put("CMOD_INPUT_TOKEN", String.format(Locale.ROOT, "%016x", nextToken));
            env.put("CMOD_INPUT_PORT", nextSocket.getLocalPort());
            int currentGeneration = generation;
            final long receiverToken = nextToken;
            Thread receiver = new Thread(() -> receive(nextSocket, receiverToken, currentGeneration), "GameRumble-RX");
            receiver.setDaemon(true);
            receiver.start();
            if (BuildConfig.DEBUG) Log.d(TAG, "Return channel ready before guest launch");
        } catch (IOException | RuntimeException error) {
            nextSocket.close();
            if (nextWriter != 0) nativeClose(nextWriter);
            if (nextFile != null) nextFile.delete();
            writer = 0;
            socket = null;
            snapshotFile = null;
            throw error;
        }
    }

    /** Primitive JNI writes only; no disk access, polling or allocations on the input path. */
    public synchronized void updateInput(GamepadState state, boolean connected, int deviceId, boolean enabled) {
        if (closed) return;
        this.connected = connected && state != null;
        inputEnabled = enabled;
        if (state != null) inputState.copy(state);
        if (controllerDeviceId != deviceId) {
            mixer.reset();
            stopOutputLocked();
            controllerDeviceId = deviceId;
            output.setControllerDeviceId(deviceId);
        }
        if (enabled && targetDeviceId != deviceId) {
            targetDeviceId = deviceId;
            if (target != GameRumbleOutput.TARGET_OFF) {
                applyTargetLocked(deviceId >= 0 ? GameRumbleOutput.TARGET_CONTROLLER : GameRumbleOutput.TARGET_PHONE);
            }
        }
        if (!this.connected || !enabled) {
            mixer.reset();
            stopOutputLocked();
        }
        publishLocked();
    }

    private void publishLocked() {
        if (writer == 0) return;
        int left = GameRumbleProtocol.trigger(inputState.triggerL);
        int right = GameRumbleProtocol.trigger(inputState.triggerR);
        if (inputState.isPressed(10)) left = 255;
        if (inputState.isPressed(11)) right = 255;
        nativePublish(writer, connected, inputEnabled,
                GameRumbleProtocol.xinputButtons(inputState), left, right,
                GameRumbleProtocol.axis(inputState.thumbLX, false),
                GameRumbleProtocol.axis(inputState.thumbLY, true),
                GameRumbleProtocol.axis(inputState.thumbRX, false),
                GameRumbleProtocol.axis(inputState.thumbRY, true));
    }

    private void receive(DatagramSocket receiver, long expectedToken, int expectedGeneration) {
        byte[] bytes = new byte[64];
        DatagramPacket datagram = new DatagramPacket(bytes, bytes.length);
        int receiveTimeoutMs = 0;
        while (!receiver.isClosed()) {
            try {
                synchronized (this) {
                    if (closed || generation != expectedGeneration || socket != receiver) return;
                    int timeout = receiveTimeoutLocked(SystemClock.elapsedRealtime());
                    if (timeout != receiveTimeoutMs) {
                        receiver.setSoTimeout(timeout);
                        receiveTimeoutMs = timeout;
                    }
                }
                datagram.setLength(bytes.length);
                receiver.receive(datagram);
                if (!datagram.getAddress().isLoopbackAddress()) continue;
                GameRumbleProtocol.Packet packet = GameRumbleProtocol.decode(bytes, datagram.getLength(), expectedToken);
                synchronized (this) {
                    if (closed || generation != expectedGeneration || socket != receiver) return;
                    long now = SystemClock.elapsedRealtime();
                    acceptPacketLocked(packet, datagram.getPort(), now);
                    dispatchLocked(now);
                }
            } catch (SocketTimeoutException timeout) {
                synchronized (this) {
                    if (closed || generation != expectedGeneration || socket != receiver) return;
                    long now = SystemClock.elapsedRealtime();
                    dispatchLocked(now);
                }
            } catch (IOException error) {
                synchronized (this) {
                    if (generation == expectedGeneration && socket == receiver && !receiver.isClosed()) {
                        // Preserve the input snapshot: a return-channel failure must not disconnect the pad.
                        preparationError = "The game vibration return channel closed";
                        mixer.reset();
                        stopOutputLocked();
                        receiver.close();
                        if (BuildConfig.DEBUG) Log.w(TAG, "Return channel failed", error);
                    }
                }
                return;
            }
        }
    }

    private void acceptPacketLocked(GameRumbleProtocol.Packet packet, int senderPort, long now) {
        if (packet == null || !connected || !inputEnabled) return;
        if (!mixer.accept(packet, senderPort, now)) return;
        if (packet.kind == GameRumbleProtocol.KIND_RUMBLE) {
            // Включая zero: реальная новая команда игры завершает hardware test.
            if (testing) stopOutputLocked();
            if (BuildConfig.DEBUG) {
                long count = mixer.getReceivedCommandCount();
                if (count <= 3 || (count & 255) == 0) {
                    Log.d(TAG, "Game effect #" + count + " source=" + packet.source
                            + " low=" + packet.low + " high=" + packet.high);
                }
            }
        }
    }

    private void dispatchLocked(long now) {
        if (testing) {
            if (!paused && now < testUntil) return;
            stopOutputLocked();
        }
        GameRumbleMixer.State state = mixer.current(now);
        boolean muted = paused || !enabled || !connected || !inputEnabled
                || target == GameRumbleOutput.TARGET_OFF || intensity == 0;
        int low = muted ? 0 : state.low;
        int high = muted ? 0 : state.high;
        if (low == 0 && high == 0) {
            if (dispatchedLow != 0 || dispatchedHigh != 0) stopOutputLocked();
            return;
        }
        long until = now + state.durationMs;
        // Не откладываем продление за срок старого импульса: следующий RX tick
        // может прийти лишь через RECEIVE_TIMEOUT_MS после обычного refresh.
        boolean leaseChanged = until < dispatchedUntil || (until > dispatchedUntil
                && dispatchedUntil <= Math.max(now, dispatchedAt + OUTPUT_REFRESH_MS)
                + RECEIVE_TIMEOUT_MS);
        if (low != dispatchedLow || high != dispatchedHigh || now - dispatchedAt >= OUTPUT_REFRESH_MS
                || leaseChanged) {
            output.play(low, high, Math.max(1, state.durationMs));
            dispatchedLow = low;
            dispatchedHigh = high;
            dispatchedAt = now;
            dispatchedUntil = until;
            phoneRumbleUntil = (target & GameRumbleOutput.TARGET_PHONE) != 0 && intensity > 0
                    ? until : 0;
        }
    }

    /** Короткий источник должен смениться при своём expiry, даже без новых пакетов. */
    private int receiveTimeoutLocked(long now) {
        long deadline = testing ? testUntil : dispatchedUntil;
        return deadline == 0 ? RECEIVE_TIMEOUT_MS
                : (int) Math.max(1, Math.min(RECEIVE_TIMEOUT_MS, deadline - now));
    }

    public synchronized void setPaused(boolean paused) {
        this.paused = paused;
        if (paused) stopOutputLocked();
        else if (!closed) dispatchLocked(SystemClock.elapsedRealtime());
    }

    public synchronized boolean isEnabled() { return enabled; }
    public synchronized boolean isClosed() { return closed; }

    /** Installation is changed on the next launch; target and intensity apply immediately. */
    public synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
        preferences.edit().putBoolean(PREF_ENABLED, enabled).apply();
        if (!enabled) stopOutputLocked();
    }

    public synchronized int getTarget() { return target; }

    public synchronized void setTarget(int target) {
        int next = Math.max(0, Math.min(3, target));
        if (this.target == next && next != GameRumbleOutput.TARGET_OFF) return;
        preferences.edit().putInt(PREF_TARGET, next).apply();
        applyTargetLocked(next);
    }

    private void applyTargetLocked(int target) {
        if (this.target == target && target != GameRumbleOutput.TARGET_OFF) return;
        this.target = target;
        output.setTarget(this.target);
        stopOutputLocked();
        if (!closed) dispatchLocked(SystemClock.elapsedRealtime());
    }

    public synchronized int getIntensity() { return intensity; }

    public synchronized void setIntensity(int intensity) {
        int next = Math.max(0, Math.min(100, intensity));
        if (this.intensity == next && next != 0) return;
        this.intensity = next;
        preferences.edit().putInt(PREF_INTENSITY, this.intensity).apply();
        output.setIntensity(this.intensity);
        stopOutputLocked();
        if (!closed) dispatchLocked(SystemClock.elapsedRealtime());
    }

    public synchronized int getControllerDeviceId() { return controllerDeviceId; }
    public synchronized long getReceivedCommandCount() { return mixer.getReceivedCommandCount(); }
    public synchronized int getConnectedProcessCount() { return mixer.getConnectedProcessCount(SystemClock.elapsedRealtime()); }
    public synchronized boolean isBridgePrepared() { return writer != 0 && socket != null && !socket.isClosed(); }
    public synchronized boolean isPhoneRumbling() { return !closed && SystemClock.elapsedRealtime() < phoneRumbleUntil; }
    public synchronized String getPreparationError() { return preparationError; }

    public synchronized void setPreparationError(String message) {
        stopGuest();
        preparationError = message;
    }

    /** Hardware test only. Deliberately does not increment the real-game command counter. */
    public synchronized void test() {
        if (closed || paused || target == GameRumbleOutput.TARGET_OFF || intensity == 0) return;
        long now = SystemClock.elapsedRealtime();
        output.test();
        testing = true;
        testUntil = now + 250;
        dispatchedLow = dispatchedHigh = 0;
        dispatchedAt = 0;
        dispatchedUntil = 0;
        phoneRumbleUntil = (target & GameRumbleOutput.TARGET_PHONE) != 0 ? testUntil : 0;
    }

    /** Touch проходит через тот же worker, включая атомарный выбор приоритета телефона. */
    public synchronized void touchHaptic() {
        if (!closed && !paused) output.touchPhone();
    }

    private void stopOutputLocked() {
        output.stop();
        dispatchedLow = dispatchedHigh = 0;
        dispatchedAt = 0;
        dispatchedUntil = 0;
        testing = false;
        testUntil = 0;
        phoneRumbleUntil = 0;
    }

    /** Retires this guest's token; a subsequent launch gets a new file and port. */
    public synchronized void stopGuest() {
        generation++;
        if (socket != null) socket.close();
        socket = null;
        if (writer != 0) nativeClose(writer);
        writer = 0;
        token = 0;
        if (snapshotFile != null) snapshotFile.delete();
        snapshotFile = null;
        mixer.reset();
        stopOutputLocked();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        stopGuest();
        output.close();
        if (active == this) active = null;
    }

    private static native long nativeCreate(String path, long token, int port);
    private static native void nativePublish(long writer, boolean connected, boolean enabled,
                                             int buttons, int lt, int rt, int lx, int ly, int rx, int ry);
    private static native void nativeClose(long writer);
}
