package com.winlator.cmod.inputcontrols;

import android.annotation.TargetApi;
import android.content.Context;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;
import android.view.InputDevice;

import com.winlator.cmod.BuildConfig;

/**
 * Вывод игровых low/high-каналов на явно выбранные устройства Android.
 * По умолчанию выключен, интенсивность 100%, контроллер не выбран (-1).
 * Все вызовы сериализованы; изменение настроек отменяет текущий импульс.
 * После close() экземпляр больше не воспроизводит вибрацию.
 */
public final class GameRumbleOutput implements AutoCloseable {
    public static final int TARGET_OFF = 0;
    public static final int TARGET_PHONE = 1;
    public static final int TARGET_CONTROLLER = 2;
    public static final int TARGET_BOTH = 3;

    private static final String TAG = "GameRumbleOutput";
    private static final int MAX_STRENGTH = 65535;
    private static final int MAX_DURATION_MS = 3000;
    private static final int TEST_DURATION_MS = 250;

    private final Context context;
    private int target = TARGET_OFF;
    private int intensity = 100;
    private int controllerDeviceId = -1;
    private boolean closed;
    private Output phoneOutput;
    private InputDevice controllerDevice;
    private Output controllerOutput;

    public GameRumbleOutput(Context context) {
        if (context == null) throw new IllegalArgumentException("Context is required");
        Context applicationContext = context.getApplicationContext();
        this.context = applicationContext != null ? applicationContext : context;
    }

    /** Неизвестная цель трактуется как OFF. Самостоятельного выбора устройств нет. */
    public synchronized void setTarget(int target) {
        if (closed) return;
        int newTarget = target >= TARGET_OFF && target <= TARGET_BOTH ? target : TARGET_OFF;
        if (this.target != newTarget || newTarget == TARGET_OFF) {
            stopLocked();
            this.target = newTarget;
        }
    }

    /** Уровень ограничивается диапазоном 0..100; 0 немедленно останавливает вывод. */
    public synchronized void setIntensity(int intensity) {
        if (closed) return;
        int newIntensity = clamp(intensity, 100);
        if (this.intensity != newIntensity || newIntensity == 0) {
            stopLocked();
            this.intensity = newIntensity;
        }
    }

    /** Реальный InputDevice ID. Отрицательное значение снимает выбор контроллера. */
    public synchronized void setControllerDeviceId(int deviceId) {
        if (closed) return;
        int newDeviceId = deviceId < 0 ? -1 : deviceId;
        if (controllerDeviceId != newDeviceId) {
            stopLocked();
            controllerDeviceId = newDeviceId;
        }
    }

    /**
     * Заменяет предыдущий импульс. Каналы ограничиваются диапазоном 0..65535,
     * положительная длительность — диапазоном 1..3000 мс.
     * Оба нулевых канала или durationMs <= 0 означают точную остановку.
     * Телефон и одноканальный контроллер получают max(low, high).
     */
    public synchronized void play(int low, int high, int durationMs) {
        if (closed) return;

        low = clamp(low, MAX_STRENGTH);
        high = clamp(high, MAX_STRENGTH);
        if (durationMs <= 0 || (low == 0 && high == 0)
                || intensity == 0 || target == TARGET_OFF) {
            stopLocked();
            return;
        }

        int lowAmplitude = toAmplitude(low);
        int highAmplitude = toAmplitude(high);
        int duration = Math.min(durationMs, MAX_DURATION_MS);

        if ((target & TARGET_PHONE) != 0) {
            if (phoneOutput == null) phoneOutput = findPhoneOutput();
            playOutput(phoneOutput, lowAmplitude, highAmplitude, duration);
        } else {
            Output previousPhone = phoneOutput;
            phoneOutput = null;
            cancelOutput(previousPhone);
        }
        if ((target & TARGET_CONTROLLER) != 0) {
            InputDevice device = findControllerDevice();
            if (controllerDevice != device) {
                // InputManager заменяет снимок при изменении поколения устройства.
                // Его manager и список моторов кешируются внутри старого снимка.
                Output previousController = controllerOutput;
                controllerOutput = null;
                controllerDevice = device;
                cancelOutput(previousController);
            }
            // Один Android token на активный вывод. Новый полный эффект заменяет
            // старый без cancel/start на каждом игровом кадре.
            if (controllerOutput == null && device != null) {
                controllerOutput = findControllerOutput(device);
            }
            playOutput(controllerOutput, lowAmplitude, highAmplitude, duration);
        }
    }

    public synchronized void stop() {
        stopLocked();
    }

    /** Один импульс 250 мс с текущими целью, устройством и интенсивностью. */
    public synchronized void test() {
        play(MAX_STRENGTH, MAX_STRENGTH, TEST_DURATION_MS);
    }

    /** Обычная touch-haptics телефона; не меняет цель и не прерывает контроллер. */
    public synchronized void touchPhone() {
        if (closed) return;
        Output previousPhone = phoneOutput;
        phoneOutput = null;
        cancelOutput(previousPhone);
        phoneOutput = findPhoneOutput();
        playOutput(phoneOutput, VibrationEffect.DEFAULT_AMPLITUDE,
                VibrationEffect.DEFAULT_AMPLITUDE, 50);
    }

    @Override
    public synchronized void close() {
        closed = true;
        stopLocked();
    }

    private int toAmplitude(int strength) {
        if (strength == 0 || intensity == 0) return 0;
        // Только положительный сигнал округляется минимум до 1; точный zero
        // никогда не превращается в DEFAULT_AMPLITUDE или ненулевой импульс.
        return Math.max(1, (int) ((strength * (long) intensity * 255
                + MAX_STRENGTH * 50L) / (MAX_STRENGTH * 100L)));
    }

    @SuppressWarnings("deprecation")
    private Output findPhoneOutput() {
        try {
            Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            return singleOutput(vibrator);
        } catch (RuntimeException e) {
            debug("Cannot access phone vibrator", e);
            return null;
        }
    }

    private InputDevice findControllerDevice() {
        if (controllerDeviceId < 0) return null;
        try {
            InputDevice device = InputDevice.getDevice(controllerDeviceId);
            if (device == null || device.isVirtual()
                    || (!device.supportsSource(InputDevice.SOURCE_GAMEPAD)
                    && !device.supportsSource(InputDevice.SOURCE_JOYSTICK))) return null;
            return device;
        } catch (RuntimeException e) {
            debug("Cannot access controller " + controllerDeviceId, e);
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private Output findControllerOutput(InputDevice device) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    Output output = Api31Output.create(device);
                    if (output != null) return output;
                } catch (RuntimeException e) {
                    debug("Cannot access controller motors; trying its single vibrator", e);
                }
            }
            // Fallback относится только к выбранному InputDevice, не к телефону.
            return singleOutput(device.getVibrator());
        } catch (RuntimeException e) {
            debug("Cannot access controller " + controllerDeviceId, e);
            return null;
        }
    }

    private void stopLocked() {
        Output previousPhone = phoneOutput;
        Output previousController = controllerOutput;
        phoneOutput = null;
        controllerDevice = null;
        controllerOutput = null;
        cancelOutput(previousPhone);
        cancelOutput(previousController);
    }

    private static Output singleOutput(Vibrator vibrator) {
        return vibrator != null && vibrator.hasVibrator() ? new SingleOutput(vibrator) : null;
    }

    private static void playOutput(Output output, int low, int high, int durationMs) {
        if (output == null) return;
        try {
            output.play(low, high, durationMs);
        } catch (RuntimeException e) {
            debug("Cannot play rumble", e);
            cancelOutput(output);
        }
    }

    private static void cancelOutput(Output output) {
        if (output == null) return;
        try {
            output.cancel();
        } catch (RuntimeException e) {
            debug("Cannot cancel rumble", e);
        }
    }

    private static VibrationEffect oneShot(Vibrator vibrator, int amplitude, int durationMs) {
        int supportedAmplitude = vibrator.hasAmplitudeControl()
                ? amplitude : VibrationEffect.DEFAULT_AMPLITUDE;
        return VibrationEffect.createOneShot(durationMs, supportedAmplitude);
    }

    private static int clamp(int value, int maximum) {
        return Math.max(0, Math.min(value, maximum));
    }

    private static void debug(String message, RuntimeException error) {
        if (BuildConfig.DEBUG) Log.w(TAG, message, error);
    }

    private interface Output {
        void play(int low, int high, int durationMs);
        void cancel();
    }

    private static final class SingleOutput implements Output {
        private final Vibrator vibrator;

        private SingleOutput(Vibrator vibrator) {
            this.vibrator = vibrator;
        }

        @Override
        public void play(int low, int high, int durationMs) {
            vibrator.vibrate(oneShot(vibrator, Math.max(low, high), durationMs));
        }

        @Override
        public void cancel() {
            vibrator.cancel();
        }
    }

    /** Новые API изолированы, чтобы класс загружался и на Android 8–11. */
    @TargetApi(Build.VERSION_CODES.S)
    private static final class Api31Output implements Output {
        private final VibratorManager manager;
        private final int lowId;
        private final Vibrator lowMotor;
        private final int highId;
        private final Vibrator highMotor;
        private final boolean resetOnStop;

        private Api31Output(VibratorManager manager, int lowId, Vibrator lowMotor,
                            int highId, Vibrator highMotor, boolean resetOnStop) {
            this.manager = manager;
            this.lowId = lowId;
            this.lowMotor = lowMotor;
            this.highId = highId;
            this.highMotor = highMotor;
            this.resetOnStop = resetOnStop;
        }

        private static Output create(InputDevice device) {
            VibratorManager manager = device.getVibratorManager();
            if (manager == null) return null;
            int lowId = -1;
            Vibrator lowMotor = null;
            int highId = -1;
            Vibrator highMotor = null;
            int[] ids = manager.getVibratorIds();
            if (ids != null) {
                // Android не сообщает частотную роль мотора. Берём первые два
                // доступных ID в порядке драйвера: low, затем high.
                for (int id : ids) {
                    if (lowMotor != null && id == lowId) continue;
                    Vibrator motor;
                    try {
                        motor = manager.getVibrator(id);
                        if (motor == null || !motor.hasVibrator()) continue;
                    } catch (RuntimeException e) {
                        debug("Cannot access controller motor " + id, e);
                        continue;
                    }
                    if (lowMotor == null) {
                        lowId = id;
                        lowMotor = motor;
                    } else {
                        highId = id;
                        highMotor = motor;
                        break;
                    }
                }
            }
            if (lowMotor == null) return singleOutput(manager.getDefaultVibrator());
            // На проверенном DS4 по Bluetooth cancel завершал эффект в Android,
            // но физические моторы оставались включены. Ограничиваем обход DS4.
            int product = device.getProductId();
            boolean resetOnStop = device.getVendorId() == 0x054c
                    && (product == 0x05c4 || product == 0x09cc);
            return new Api31Output(manager, lowId, lowMotor, highId, highMotor, resetOnStop);
        }

        private static VibrationEffect channelEffect(Vibrator motor, int amplitude, int durationMs) {
            // Полный вектор включает точный zero: пропуск канала не используется
            // для остановки старого мотора при замене без предварительного cancel.
            return amplitude == 0 ? VibrationEffect.createWaveform(
                    new long[]{durationMs}, new int[]{0}, -1) : oneShot(motor, amplitude, durationMs);
        }

        @Override
        public void play(int low, int high, int durationMs) {
            CombinedVibration.ParallelCombination combination = CombinedVibration.startParallel();
            if (highMotor == null) {
                combination.addVibrator(lowId, channelEffect(lowMotor, Math.max(low, high), durationMs));
            } else {
                combination.addVibrator(lowId, channelEffect(lowMotor, low, durationMs));
                combination.addVibrator(highId, channelEffect(highMotor, high, durationMs));
            }
            manager.vibrate(combination.combine());
        }

        @Override
        public void cancel() {
            boolean cancelled = false;
            try {
                manager.cancel();
                cancelled = true;
            } catch (RuntimeException e) {
                // InputDeviceVibrator имеет собственный Binder token: motor.cancel()
                // не отменяет эффект, запущенный через manager.vibrate().
                debug("Cannot cancel controller manager", e);
            }
            if (resetOnStop) {
                // InputReader игнорирует повторный cancel, если уже считает FF
                // выключенным. Нулевая waveform проходит тем же путём. Слабый
                // ограниченный шаг обновляет оба FF-канала и завершается тишиной.
                // Не отменять его сразу: он должен дойти до драйвера. Новый play
                // с тем же manager token заменяет его без отложенного Java stop.
                try {
                    VibrationEffect reset = VibrationEffect.createWaveform(
                            new long[]{1, 20}, new int[]{1, 0}, -1);
                    CombinedVibration.ParallelCombination combination = CombinedVibration.startParallel()
                            .addVibrator(lowId, reset);
                    if (highMotor != null) combination.addVibrator(highId, reset);
                    manager.vibrate(combination.combine());
                } catch (RuntimeException e) {
                    debug("Cannot reset stopped DS4 motors", e);
                }
            } else if (!cancelled) {
                try {
                    // Сохраняем token владельца и точные нулевые амплитуды.
                    play(0, 0, 1);
                } catch (RuntimeException e) {
                    debug("Cannot stop controller with its manager token", e);
                }
            }
        }
    }
}
