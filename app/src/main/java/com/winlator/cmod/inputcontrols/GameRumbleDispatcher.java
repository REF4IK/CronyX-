package com.winlator.cmod.inputcontrols;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

import com.winlator.cmod.BuildConfig;

/**
 * Единственный поток аппаратного вывода. Вызывающие потоки меняют только
 * последнее желаемое состояние; в очереди находится не более одного drain.
 * Длительность считается от запроса, а не от освобождения занятого worker.
 */
public final class GameRumbleDispatcher implements AutoCloseable {
    private static final String TAG = "GameRumbleDispatcher";
    private static final int MAX_DURATION_MS = 3000;
    private static final int TEST_DURATION_MS = 250;
    private static final int TOUCH_DURATION_MS = 50;

    private final GameRumbleOutput engine;
    private final HandlerThread thread;
    private final Handler handler;
    private final Runnable drain = this::drain;
    private final Runnable expiry = this::expire;

    // Защищено монитором Dispatcher. Аппаратные вызовы его не удерживают.
    private int target = GameRumbleOutput.TARGET_OFF;
    private int intensity = 100;
    private int controllerDeviceId = -1;
    private int low;
    private int high;
    private long expiresAt;
    private long touchExpiresAt;
    private long revision;
    private boolean playPending;
    private boolean stopPending;
    private boolean touchPending;
    private boolean dirty;
    private boolean scheduled;
    private boolean closed;

    // Только worker.
    private int appliedTarget = GameRumbleOutput.TARGET_OFF;
    private int appliedIntensity = 100;
    private int appliedControllerDeviceId = -1;

    public GameRumbleDispatcher(Context context) {
        engine = new GameRumbleOutput(context);
        thread = new HandlerThread("GameRumble-Output");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    public synchronized void setTarget(int target) {
        if (closed) return;
        int next = target >= GameRumbleOutput.TARGET_OFF
                && target <= GameRumbleOutput.TARGET_BOTH ? target : GameRumbleOutput.TARGET_OFF;
        if (this.target == next && next != GameRumbleOutput.TARGET_OFF) return;
        this.target = next;
        stopLocked();
    }

    public synchronized void setIntensity(int intensity) {
        if (closed) return;
        int next = Math.max(0, Math.min(100, intensity));
        if (this.intensity == next && next != 0) return;
        this.intensity = next;
        stopLocked();
    }

    public synchronized void setControllerDeviceId(int deviceId) {
        if (closed) return;
        int next = deviceId < 0 ? -1 : deviceId;
        if (controllerDeviceId == next) return;
        controllerDeviceId = next;
        stopLocked();
    }

    /** Короткий alias для вызывающих, использующих имя controllerId. */
    public void setControllerId(int deviceId) {
        setControllerDeviceId(deviceId);
    }

    public synchronized void play(int low, int high, int durationMs) {
        if (closed) return;
        this.low = Math.max(0, Math.min(65535, low));
        this.high = Math.max(0, Math.min(65535, high));
        touchPending = false;
        touchExpiresAt = 0;
        if (durationMs <= 0 || (this.low == 0 && this.high == 0)) {
            stopLocked();
            return;
        }
        expiresAt = SystemClock.elapsedRealtime() + Math.min(durationMs, MAX_DURATION_MS);
        playPending = true;
        scheduleLocked();
    }

    public synchronized void test() {
        play(65535, 65535, TEST_DURATION_MS);
    }

    /** Решение о приоритете телефона принимает worker, а не UI до Binder-вызова. */
    public synchronized void touchPhone() {
        if (closed) return;
        touchPending = true;
        touchExpiresAt = SystemClock.elapsedRealtime() + TOUCH_DURATION_MS;
        scheduleLocked();
    }

    public synchronized void stop() {
        if (!closed) stopLocked();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        stopLocked();
    }

    private void stopLocked() {
        touchPending = false;
        touchExpiresAt = 0;
        stopGameLocked();
    }

    private void stopGameLocked() {
        low = high = 0;
        expiresAt = 0;
        playPending = false;
        // Отдельный latch: stop -> play до drain всё равно выполнит stop первым.
        stopPending = true;
        scheduleLocked();
    }

    private void scheduleLocked() {
        revision++;
        dirty = true;
        if (scheduled) return;
        scheduled = true;
        if (!handler.post(drain)) {
            scheduled = false;
            if (BuildConfig.DEBUG) Log.w(TAG, "Output worker rejected a request");
        }
    }

    /** Явный stop нужен и при истечении lease: драйвер может не погасить мотор сам. */
    private void expire() {
        synchronized (this) {
            if (closed || expiresAt == 0 || (low == 0 && high == 0)) return;
            long remaining = expiresAt - SystemClock.elapsedRealtime();
            if (remaining > 0) {
                handler.postDelayed(expiry, remaining);
                return;
            }
            // Истёк только игровой lease: новый touch остаётся самостоятельным.
            stopGameLocked();
        }
    }

    private void drain() {
        while (true) {
            final int nextTarget;
            final int nextIntensity;
            final int nextController;
            final int nextLow;
            final int nextHigh;
            final long deadline;
            final long touchDeadline;
            final long nextRevision;
            final boolean stop;
            final boolean play;
            final boolean touch;
            final boolean closing;
            synchronized (this) {
                // Поток touch/config может удерживать drain в цикле, не давая
                // Handler выполнить expiry. Проверяем текущий lease здесь тоже.
                if (!closed && expiresAt != 0 && expiresAt <= SystemClock.elapsedRealtime()
                        && (low != 0 || high != 0)) stopGameLocked();
                if (!dirty) {
                    scheduled = false;
                    return;
                }
                dirty = false;
                nextTarget = target;
                nextIntensity = intensity;
                nextController = controllerDeviceId;
                nextLow = low;
                nextHigh = high;
                deadline = expiresAt;
                touchDeadline = touchExpiresAt;
                nextRevision = revision;
                stop = stopPending;
                play = playPending;
                touch = touchPending;
                closing = closed;
                stopPending = playPending = touchPending = false;
            }

            if (closing) {
                handler.removeCallbacks(expiry);
                try {
                    try {
                        engine.stop();
                    } finally {
                        engine.close();
                    }
                } catch (RuntimeException error) {
                    if (BuildConfig.DEBUG) Log.w(TAG, "Output worker could not close", error);
                } finally {
                    thread.quitSafely();
                    synchronized (this) {
                        scheduled = false;
                    }
                }
                return;
            }

            try {
                if (stop) {
                    handler.removeCallbacks(expiry);
                    engine.stop();
                }
                if (appliedTarget != nextTarget) {
                    engine.setTarget(nextTarget);
                    appliedTarget = nextTarget;
                }
                if (appliedIntensity != nextIntensity) {
                    engine.setIntensity(nextIntensity);
                    appliedIntensity = nextIntensity;
                }
                if (appliedControllerDeviceId != nextController) {
                    engine.setControllerDeviceId(nextController);
                    appliedControllerDeviceId = nextController;
                }

                // Пока Binder был занят, мог прийти stop/close или более свежий play.
                synchronized (this) {
                    if (revision != nextRevision) {
                        // Touch не должен съесть уже снятый с очереди игровой play.
                        // Новые stop/config/play сами задают актуальное состояние.
                        if (play && expiresAt == deadline && low == nextLow && high == nextHigh
                                && !stopPending && !closed) playPending = true;
                        continue;
                    }
                }

                long now = SystemClock.elapsedRealtime();
                if (play) {
                    long remaining = deadline - now;
                    if (remaining > 0 && nextTarget != GameRumbleOutput.TARGET_OFF
                            && nextIntensity > 0) {
                        engine.play(nextLow, nextHigh, (int) Math.min(remaining, MAX_DURATION_MS));
                        // Нельзя оставить продлённый импульс, если сам Binder вернулся поздно.
                        long after = SystemClock.elapsedRealtime();
                        if (after >= deadline) engine.stop();
                        else {
                            handler.removeCallbacks(expiry);
                            handler.postDelayed(expiry, deadline - after);
                        }
                    } else {
                        engine.stop();
                    }
                }

                if (touch) {
                    synchronized (this) {
                        if (revision != nextRevision) continue;
                    }
                    now = SystemClock.elapsedRealtime();
                    boolean phoneBusy = (nextTarget & GameRumbleOutput.TARGET_PHONE) != 0
                            && nextIntensity > 0 && (nextLow != 0 || nextHigh != 0) && deadline > now;
                    if (!phoneBusy && touchDeadline > now) engine.touchPhone();
                }
            } catch (RuntimeException error) {
                if (BuildConfig.DEBUG) Log.w(TAG, "Output worker failed", error);
                try {
                    engine.stop();
                } catch (RuntimeException stopError) {
                    if (BuildConfig.DEBUG) Log.w(TAG, "Output worker could not stop", stopError);
                }
            }
        }
    }
}
