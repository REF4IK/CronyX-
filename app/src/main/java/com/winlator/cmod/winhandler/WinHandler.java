package com.winlator.cmod.winhandler;

import static com.winlator.cmod.inputcontrols.ExternalController.TRIGGER_IS_AXIS;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.preference.PreferenceManager;

import com.winlator.cmod.XServerDisplayActivity;
import com.winlator.cmod.core.StringUtils;
import com.winlator.cmod.inputcontrols.ControlsProfile;
import com.winlator.cmod.inputcontrols.ExternalController;
import com.winlator.cmod.inputcontrols.GamepadState;
import com.winlator.cmod.inputcontrols.GameRumbleSession;
import com.winlator.cmod.math.Mathf;
import com.winlator.cmod.xserver.XServer;
import com.winlator.cmod.runtime.display.wayland.WaylandCompositor;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class WinHandler {
    private static final short SERVER_PORT = 7947;
    private static final short CLIENT_PORT = 7946;
    public static final byte FLAG_DINPUT_MAPPER_STANDARD = 0x01;
    public static final byte FLAG_DINPUT_MAPPER_XINPUT = 0x02;
    public static final byte FLAG_INPUT_TYPE_XINPUT = 0x04;
    public static final byte FLAG_INPUT_TYPE_DINPUT = 0x08;
    public static final byte DEFAULT_INPUT_TYPE = FLAG_INPUT_TYPE_XINPUT;
    public static final byte INPUT_TYPE_MIXED = 2;
    private volatile DatagramSocket socket;
    private final ByteBuffer sendData = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
    private final ByteBuffer receiveData = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
    private final DatagramPacket sendPacket = new DatagramPacket(sendData.array(), 64);
    private final DatagramPacket receivePacket = new DatagramPacket(receiveData.array(), 64);
    private final ArrayDeque<Runnable> actions = new ArrayDeque<>();
    private volatile boolean initReceived = false;
    private volatile boolean running = false;
    private volatile OnGetProcessInfoListener onGetProcessInfoListener;
    private volatile OnGetProcessInfoListener reportObserver;

    public void setReportObserver(OnGetProcessInfoListener observer) { reportObserver = observer; }

    public void sampleProcesses() {
        // Piggyback on the task manager's requests when it is open.
        if (running && initReceived && reportObserver != null && onGetProcessInfoListener == null) listProcesses();
    }
    private volatile ExternalController currentController;
    private final InputManager inputManager;
    private volatile boolean controllerTrackingStopped;
    private final InputManager.InputDeviceListener inputDeviceListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { onControllerDevicesChanged(); }
        @Override public void onInputDeviceRemoved(int deviceId) { onControllerDeviceRemoved(deviceId); }
        @Override public void onInputDeviceChanged(int deviceId) { onControllerDevicesChanged(); }
    };
    private InetAddress localhost;
    private byte inputType = DEFAULT_INPUT_TYPE;
    private final XServerDisplayActivity activity;
    private final List<Integer> gamepadClients = new CopyOnWriteArrayList<>();
    private SharedPreferences preferences;
    private byte triggerType;

    private volatile boolean xinputDisabled; // Used for exclusive mouse control
    private boolean xinputDisabledInitialized = false;


    private boolean useLegacyInputMethod = false; // Default to using the new input method
    // Add this field near the other field declarations at the top of the class
    // Add these constants at the top of the class where other constants are defined
    public static final byte DINPUT_MAPPER_TYPE_STANDARD = 0;
    public static final byte DINPUT_MAPPER_TYPE_XINPUT = 1;
    private byte dinputMapperType = DINPUT_MAPPER_TYPE_XINPUT; // Default value, you can set this as needed



    // Gyro related variables
    private float gyroX = 0;
    private float gyroY = 0;
    // Add fields for sensitivity, smoothing, and inversion
    private float gyroSensitivityX = 0.35f;
    private float gyroSensitivityY = 0.25f;
    private float smoothingFactor = 0.45f; // For exponential smoothing
    private boolean invertGyroX = true;
    private boolean invertGyroY = false;
    private float gyroDeadzone = 0.01f;

    // Implement exponential smoothing
    private float smoothGyroX = 0;
    private float smoothGyroY = 0;

    private boolean processGyroWithLeftTrigger = false;

    private int gyroTriggerButton;
    private boolean isGyroActive = false;
    private boolean isToggleMode;


    public void setUseLegacyInputMethod(boolean useLegacy) {
        this.useLegacyInputMethod = useLegacy;
    }

    public void setGyroSensitivityX(float sensitivity) {
        this.gyroSensitivityX = sensitivity;
    }

    public void setGyroSensitivityY(float sensitivity) {
        this.gyroSensitivityY = sensitivity;
    }

    public void setSmoothingFactor(float factor) {
        this.smoothingFactor = factor;
    }

    public void setInvertGyroX(boolean invert) {
        this.invertGyroX = invert;
    }

    public void setInvertGyroY(boolean invert) {
        this.invertGyroY = invert;
    }

    public void setGyroDeadzone(float deadzone) {
        this.gyroDeadzone = deadzone;
    }

    private boolean isLeftTriggerPressed() {
        return currentController != null && currentController.state.triggerL > 0.5f; // Assuming 0.5f is the threshold for pressed
    }


    public void updateGyroData(float rawGyroX, float rawGyroY) {
        // Check if gyro is enabled before processing the data
        boolean gyroEnabled = preferences.getBoolean("gyro_enabled", false);
        if (!gyroEnabled) {
            return; // Exit if the gyro is disabled
        }

        boolean shouldProcessGyro = true;

        // Check if processing gyro data only when the left trigger is held
        if (processGyroWithLeftTrigger) {
            shouldProcessGyro = isLeftTriggerPressed();
        }

        // If gyro is enabled in settings, always set isGyroActive to true
        // This allows gyro to work without needing to press a button
        if (gyroEnabled && !processGyroWithLeftTrigger) {
            isGyroActive = true;
        }

        if (isGyroActive && shouldProcessGyro) {
            // Apply deadzone
            if (Math.abs(rawGyroX) < gyroDeadzone) rawGyroX = 0;
            if (Math.abs(rawGyroY) < gyroDeadzone) rawGyroY = 0;

            // Apply inversion - invert X axis for correct left/right movement
            // Keep Y axis as is for correct up/down movement
            rawGyroX = -rawGyroX;
            // rawGyroY stays as is (not inverted)

            // Also apply user preference inversion
            if (invertGyroX) rawGyroX = -rawGyroX;
            if (invertGyroY) rawGyroY = -rawGyroY;

            // Get sensitivity from preferences, default to 1.0 if not set
            float userSensitivity = preferences.getFloat("gyro_sensitivity", 1.0f);
            float sensitivityMultiplier = 5.0f * userSensitivity; // Base multiplier multiplied by user sensitivity
            
            rawGyroX *= gyroSensitivityX * sensitivityMultiplier;
            rawGyroY *= gyroSensitivityY * sensitivityMultiplier;

            // Apply smoothing
            smoothGyroX = smoothGyroX * smoothingFactor + rawGyroX * (1 - smoothingFactor);
            smoothGyroY = smoothGyroY * smoothingFactor + rawGyroY * (1 - smoothingFactor);

            // Update the gyro data
            this.gyroX = smoothGyroX;
            this.gyroY = smoothGyroY;

            // Send mouse movement instead of gamepad state
            int dx = (int) smoothGyroX;
            int dy = (int) smoothGyroY;
            
            if (dx != 0 || dy != 0) {
                mouseEvent(MouseEventFlags.MOVE, dx, dy, 0);
            }
        }
    }




    public WinHandler(XServerDisplayActivity activity) {
        this.activity = activity;
        preferences = new com.winlator.cmod.core.MmkvPreferences();
        triggerType = (byte) preferences.getInt("trigger_type", TRIGGER_IS_AXIS);
        xinputDisabled = preferences.getBoolean("xinput_toggle", false);
        inputManager = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
        if (inputManager != null) {
            inputManager.registerInputDeviceListener(inputDeviceListener, new Handler(Looper.getMainLooper()));
        }
    }
    private boolean sendPacket(int port) {
        final DatagramSocket sendingSocket = socket;
        if (sendingSocket == null || sendingSocket.isClosed()) return false;
        try {
            int size = sendData.position();
            if (size == 0) return false;
            sendPacket.setAddress(localhost);
            sendPacket.setPort(port);
            sendingSocket.send(sendPacket);
            return true;
        }
        catch (IOException e) {
            return false;
        }
    }

    public void exec(String command) {
        command = command.trim();
        if (command.isEmpty()) return;

        // The `split` function here should be sensitive to paths with spaces.
        // Instead of splitting, let's assume that command is directly provided in two parts: filename and parameters.
        // Adjust command splitting based on whether it contains quotes.

        String filename;
        String parameters;

        if (command.contains("\"")) {
            // If the command is quoted, extract the quoted part as the filename
            int firstQuote = command.indexOf("\"");
            int lastQuote = command.lastIndexOf("\"");
            filename = command.substring(firstQuote + 1, lastQuote);
            if (lastQuote + 1 < command.length()) {
                parameters = command.substring(lastQuote + 1).trim();
            } else {
                parameters = "";
            }
        } else {
            // Standard split when no quotes
            String[] cmdList = command.split(" ", 2);
            filename = cmdList[0];
            if (cmdList.length > 1) {
                parameters = cmdList[1];
            } else {
                parameters = "";
            }
        }

        addAction(() -> {
            byte[] filenameBytes = filename.getBytes();
            byte[] parametersBytes = parameters.getBytes();

            sendData.rewind();
            sendData.put(RequestCodes.EXEC);
            sendData.putInt(filenameBytes.length + parametersBytes.length + 8);
            sendData.putInt(filenameBytes.length);
            sendData.putInt(parametersBytes.length);
            sendData.put(filenameBytes);
            sendData.put(parametersBytes);
            sendPacket(CLIENT_PORT);
        });
    }


    public void killProcess(final String processName) {
        addAction(() -> {
            sendData.rewind();
            sendData.put(RequestCodes.KILL_PROCESS);
            byte[] bytes = processName.getBytes();
            sendData.putInt(bytes.length);
            sendData.put(bytes);
            sendPacket(CLIENT_PORT);
        });
    }

    public void listProcesses() {
        addAction(() -> {
            sendData.rewind();
            sendData.put(RequestCodes.LIST_PROCESSES);
            sendData.putInt(0);

            if (!sendPacket(CLIENT_PORT) && onGetProcessInfoListener != null) {
                onGetProcessInfoListener.onGetProcessInfo(0, 0, null);
            }
        });
    }

    public void setProcessAffinity(final String processName, final int affinityMask) {
        addAction(() -> {
            byte[] bytes = processName.getBytes();
            sendData.rewind();
            sendData.put(RequestCodes.SET_PROCESS_AFFINITY);
            sendData.putInt(9 + bytes.length);
            sendData.putInt(0);
            sendData.putInt(affinityMask);
            sendData.put((byte)bytes.length);
            sendData.put(bytes);
            sendPacket(CLIENT_PORT);
        });
    }

    public void setProcessAffinity(final int pid, final int affinityMask) {
        addAction(() -> {
            sendData.rewind();
            sendData.put(RequestCodes.SET_PROCESS_AFFINITY);
            sendData.putInt(9);
            sendData.putInt(pid);
            sendData.putInt(affinityMask);
            sendData.put((byte)0);
            sendPacket(CLIENT_PORT);
        });
    }

    private volatile boolean waylandMouseRouting;

    public void setWaylandMouseRouting(boolean on) {
        waylandMouseRouting = on;
    }

    private static void waylandMouseEvent(int flags, int dx, int dy, int wheelDelta) {
        if ((flags & MouseEventFlags.MOVE) != 0) WaylandCompositor.sendPointerDelta(dx, dy);
        if ((flags & MouseEventFlags.LEFTDOWN) != 0) WaylandCompositor.nativeSendSceneInput(3, 0x110, 1);
        if ((flags & MouseEventFlags.LEFTUP) != 0) WaylandCompositor.nativeSendSceneInput(3, 0x110, 0);
        if ((flags & MouseEventFlags.RIGHTDOWN) != 0) WaylandCompositor.nativeSendSceneInput(3, 0x111, 1);
        if ((flags & MouseEventFlags.RIGHTUP) != 0) WaylandCompositor.nativeSendSceneInput(3, 0x111, 0);
        if ((flags & MouseEventFlags.MIDDLEDOWN) != 0) WaylandCompositor.nativeSendSceneInput(3, 0x112, 1);
        if ((flags & MouseEventFlags.MIDDLEUP) != 0) WaylandCompositor.nativeSendSceneInput(3, 0x112, 0);
        if ((flags & MouseEventFlags.WHEEL) != 0 && wheelDelta != 0) {
            int steps = wheelDelta > 0 ? -Math.max(1, wheelDelta / 120) : Math.max(1, -wheelDelta / 120);
            WaylandCompositor.nativeSendSceneInput(4, steps, 0);
        }
    }

    public void mouseEvent(int flags, int dx, int dy, int wheelDelta) {
        if (waylandMouseRouting) {
            waylandMouseEvent(flags, dx, dy, wheelDelta);
            return;
        }
        if (!initReceived) return;
        addAction(() -> {
            sendData.rewind();
            sendData.put(RequestCodes.MOUSE_EVENT);
            sendData.putInt(10);
            sendData.putInt(flags);
            sendData.putShort((short)dx);
            sendData.putShort((short)dy);
            sendData.putShort((short)wheelDelta);
            sendData.put((byte)((flags & MouseEventFlags.MOVE) != 0 ? 1 : 0)); // cursor pos feedback
            sendPacket(CLIENT_PORT);
        });
    }

    public void keyboardEvent(byte vkey, int flags) {
        if (!initReceived) return;
        addAction(() -> {
            sendData.rewind();
            sendData.put(RequestCodes.KEYBOARD_EVENT);
            sendData.put(vkey);
            sendData.putInt(flags);
            sendPacket(CLIENT_PORT);
        });
    }

    public void bringToFront(final String processName) {
        bringToFront(processName, 0);
    }

    public void bringToFront(final String processName, final long handle) {
        addAction(() -> {
            sendData.rewind();
            try {
                sendData.put(RequestCodes.BRING_TO_FRONT);
                byte[] bytes = processName.getBytes();
                sendData.putInt(bytes.length);
                // FIXME: Chinese and Japanese got from winhandler.exe are broken, and they cause overflow.
                sendData.put(bytes);
                sendData.putLong(handle);
            } catch (java.nio.BufferOverflowException e) {
                e.printStackTrace();
                sendData.rewind();
            }
            sendPacket(CLIENT_PORT);
        });
    }

    private void addAction(Runnable action) {
        synchronized (actions) {
            actions.add(action);
            actions.notify();
        }
    }

    public OnGetProcessInfoListener getOnGetProcessInfoListener() {
        return onGetProcessInfoListener;
    }

    public void setOnGetProcessInfoListener(OnGetProcessInfoListener onGetProcessInfoListener) {
        synchronized (actions) {
            this.onGetProcessInfoListener = onGetProcessInfoListener;
        }
    }

    private boolean isSocketActive(DatagramSocket currentSocket) {
        return running && !controllerTrackingStopped && socket == currentSocket && !currentSocket.isClosed();
    }

    private void startSendThread(DatagramSocket sendingSocket) {
        new Thread(() -> {
            while (isSocketActive(sendingSocket)) {
                synchronized (actions) {
                    while (isSocketActive(sendingSocket) && initReceived && !actions.isEmpty()) actions.poll().run();
                    if (!isSocketActive(sendingSocket)) return;
                    try {
                        actions.wait();
                    }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }, "WinHandler-TX").start();
    }

    public void stop() {
        final DatagramSocket stoppedSocket;
        synchronized (this) {
            running = false;
            stoppedSocket = socket;
            socket = null;
            if (!controllerTrackingStopped) {
                controllerTrackingStopped = true;
                if (inputManager != null) inputManager.unregisterInputDeviceListener(inputDeviceListener);
                setCurrentController(null);
            }
        }
        if (stoppedSocket != null) stoppedSocket.close();
        activity.publishGameRumbleInput();

        synchronized (actions) {
            actions.notifyAll();
        }
    }

    private void handleRequest(byte requestCode, final int port) {
        switch (requestCode) {
            case RequestCodes.INIT: {
                initReceived = true;



                preferences = new com.winlator.cmod.core.MmkvPreferences();

                gyroTriggerButton = preferences.getInt("gyro_trigger_button", KeyEvent.KEYCODE_BUTTON_L1);
                isToggleMode = preferences.getInt("gyro_mode", 0) == 1; // 1 is toggle mode, 0 is hold mode


                // Load and apply trigger mode and xinput toggle settings
                triggerType = (byte) preferences.getInt("trigger_type", TRIGGER_IS_AXIS);

                refreshControllerMappings();

                // Only set xinputDisabled if it hasn't been set explicitly by XServerDisplayActivity
                if (!xinputDisabledInitialized) {
                    xinputDisabled = preferences.getBoolean("xinput_toggle", false);
                }
                activity.publishGameRumbleInput();

                // Load the flag to use legacy input method
                useLegacyInputMethod = preferences.getBoolean("useLegacyInputMethod", false);

                // Load and apply gyro settings
                setGyroSensitivityX(preferences.getFloat("gyro_x_sensitivity", 1.0f));
                setGyroSensitivityY(preferences.getFloat("gyro_y_sensitivity", 1.0f));
                setSmoothingFactor(preferences.getFloat("gyro_smoothing", 0.9f));
                setInvertGyroX(preferences.getBoolean("invert_gyro_x", false));
                setInvertGyroY(preferences.getBoolean("invert_gyro_y", false));
                setGyroDeadzone(preferences.getFloat("gyro_deadzone", 0.05f));

                processGyroWithLeftTrigger = preferences.getBoolean("process_gyro_with_left_trigger", false);

                synchronized (actions) {
                    actions.notify();
                }
                break;
            }

            case RequestCodes.GET_PROCESS: {
                OnGetProcessInfoListener listener = onGetProcessInfoListener, observer = reportObserver;
                if (listener == null && observer == null) return;
                receiveData.position(receiveData.position() + 4);
                int numProcesses = receiveData.getShort();
                int index = receiveData.getShort();
                int pid = receiveData.getInt();
                long memoryUsage = receiveData.getLong();
                int affinityMask = receiveData.getInt();
                boolean wow64Process = receiveData.get() == 1;

                byte[] bytes = new byte[32];
                receiveData.get(bytes);
                String name = StringUtils.fromANSIString(bytes);

                ProcessInfo info = new ProcessInfo(pid, name, memoryUsage, affinityMask, wow64Process);
                if (observer != null) observer.onGetProcessInfo(index, numProcesses, info);
                if (listener != null) listener.onGetProcessInfo(index, numProcesses, info);
                break;
            }
            case RequestCodes.GET_GAMEPAD: {
                if (xinputDisabled) return;
                boolean isXInput = receiveData.get() == 1;
                boolean notify = receiveData.get() == 1;
                final ControlsProfile profile = activity.getInputControlsView() != null
                        ? activity.getInputControlsView().getProfile() : null;
                boolean useVirtualGamepad = profile != null && profile.isVirtualGamepad();

                if (!useVirtualGamepad) refreshCurrentController(null);
                activity.publishGameRumbleInput();

                final ExternalController selectedController = currentController;
                final boolean enabled = selectedController != null || useVirtualGamepad;

                if (enabled && notify) {
                    if (!gamepadClients.contains(port)) gamepadClients.add(port);
                } else {
                    gamepadClients.remove(Integer.valueOf(port));
                }

                addAction(() -> {
                    sendData.rewind();
                    sendData.put(RequestCodes.GET_GAMEPAD);

                    if (enabled) {
                        sendData.putInt(!useVirtualGamepad ? selectedController.getDeviceId() : profile.id);

                        if (useLegacyInputMethod) {
                            // Use legacy DInput mapper type
                            sendData.put(dinputMapperType);
                        } else {
                            // Use new input type flags
                            sendData.put(inputType);
                        }

                        byte[] bytes = (useVirtualGamepad ? profile.getName() : selectedController.getName()).getBytes();
                        sendData.putInt(bytes.length);
                        sendData.put(bytes);
                    } else {
                        sendData.putInt(0);
                    }

                    sendPacket(port);
                });
                break;
            }
            case RequestCodes.GET_GAMEPAD_STATE: {
                if (xinputDisabled) return;
                int gamepadId = receiveData.getInt();
                final ControlsProfile profile = activity.getInputControlsView() != null
                        ? activity.getInputControlsView().getProfile() : null;
                boolean useVirtualGamepad = profile != null && profile.isVirtualGamepad();

                final ExternalController controller = currentController;
                final boolean matchingController = controller != null && controller.getDeviceId() == gamepadId;
                if (controller != null && !matchingController && !isGameRumbleBridgePrepared()) setCurrentController(null);
                activity.publishGameRumbleInput();
                final ExternalController selectedController = matchingController ? controller : null;
                final boolean enabled = selectedController != null || useVirtualGamepad;

                addAction(() -> {
                    sendData.rewind();
                    sendData.put(RequestCodes.GET_GAMEPAD_STATE);
                    sendData.put((byte)(enabled ? 1 : 0));

                    if (enabled) {
                        sendData.putInt(gamepadId);
                        if (useVirtualGamepad) {
                            profile.getGamepadState().writeTo(sendData);
                        } else {
                            selectedController.state.writeTo(sendData);
                        }
                    }

                    sendPacket(port);
                });
                break;
            }
            case RequestCodes.RELEASE_GAMEPAD: {
                gamepadClients.clear();
                if (!isGameRumbleBridgePrepared()) {
                    setCurrentController(null);
                    activity.publishGameRumbleInput();
                }
                break;
            }
            case RequestCodes.CURSOR_POS_FEEDBACK: {
                short x = receiveData.getShort();
                short y = receiveData.getShort();
                XServer xServer = activity.getXServer();
                xServer.pointer.setX(x);
                xServer.pointer.setY(y);
                activity.getXServerView().requestRender();
                break;
            }
            default: {
                // Handle any other request codes if needed
                break;
            }
        }
    }



    public void start() {
        try {
            localhost = InetAddress.getLocalHost();
        }
        catch (UnknownHostException e) {
            try {
                localhost = InetAddress.getByName("127.0.0.1");
            }
            catch (UnknownHostException ex) {}
        }

        synchronized (this) {
            if (running || controllerTrackingStopped) return;
            running = true;
        }
        new Thread(() -> {
            DatagramSocket createdSocket = null;
            try {
                synchronized (this) {
                    if (!running || controllerTrackingStopped) return;
                }
                createdSocket = new DatagramSocket(null);
                createdSocket.setReuseAddress(true);
                synchronized (this) {
                    if (!running || controllerTrackingStopped) return;
                    createdSocket.bind(new InetSocketAddress((InetAddress)null, SERVER_PORT));
                    socket = createdSocket;
                }
                startSendThread(createdSocket);

                while (isSocketActive(createdSocket)) {
                    createdSocket.receive(receivePacket);

                    synchronized (actions) {
                        if (!isSocketActive(createdSocket)) break;
                        receiveData.rewind();
                        byte requestCode = receiveData.get();
                        handleRequest(requestCode, receivePacket.getPort());
                    }
                }
            }
            catch (IOException e) {}
            finally {
                if (createdSocket != null) createdSocket.close();
                synchronized (this) {
                    if (socket == createdSocket) socket = null;
                    running = false;
                }
                synchronized (actions) {
                    actions.notifyAll();
                }
            }
        }, "WinHandler-RX").start();
    }

    public void sendGamepadState() {
        activity.publishGameRumbleInput();
        if (!initReceived || gamepadClients.isEmpty() || xinputDisabled ) return; // Add this check
        final ControlsProfile profile = activity.getInputControlsView() != null
                ? activity.getInputControlsView().getProfile() : null;
        final boolean useVirtualGamepad = profile != null && profile.isVirtualGamepad();
        final ExternalController selectedController = currentController;
        final boolean enabled = selectedController != null || useVirtualGamepad;

        for (final int port : gamepadClients) {
            addAction(() -> {
                sendData.rewind();
                sendData.put(RequestCodes.GET_GAMEPAD_STATE);
                sendData.put((byte)(enabled ? 1 : 0));

                if (enabled) {
                    sendData.putInt(!useVirtualGamepad ? selectedController.getDeviceId() : profile.id);
                    GamepadState state = useVirtualGamepad ? profile.getGamepadState() : selectedController.state;

                    // Combine gyro input with thumbstick input
                    state.thumbRX = Mathf.clamp(state.thumbRX + gyroX, -1.0f, 1.0f); // Apply clamping
                    state.thumbRY = Mathf.clamp(state.thumbRY + gyroY, -1.0f, 1.0f); // Apply clamping

                    state.writeTo(sendData);
                }

                sendPacket(port);
            });
        }
    }

    public void setXInputDisabled(boolean disabled) {
        this.xinputDisabled = disabled;
        this.xinputDisabledInitialized = true; // Mark as initialized
        activity.publishGameRumbleInput();
        Log.d("WinHandler", "XInput Disabled set to: " + xinputDisabled);
    }

    public boolean isXInputDisabled() {
        return xinputDisabled;
    }

    private boolean isGameRumbleBridgePrepared() {
        final GameRumbleSession session = activity.getGameRumbleSession();
        return session != null && session.isBridgePrepared();
    }



//    public boolean onGenericMotionEvent(MotionEvent event) {
//        boolean handled = false;
//        if (currentController != null && currentController.getDeviceId() == event.getDeviceId()) {
//            handled = currentController.updateStateFromMotionEvent(event);
//            if (handled) sendGamepadState();
//        }
//        return handled;
//    }

    public boolean onGenericMotionEvent(MotionEvent event) {
        ensureControllerForEvent(event.getDevice());
        boolean handled = false;
        final ExternalController controller = currentController;
        if (controller != null && controller.getDeviceId() == event.getDeviceId()) {
            handled = controller.updateStateFromMotionEvent(event);
            if (handled) sendGamepadState();

            // Check if gyroTriggerButton is L2 or R2, and process accordingly
            if (gyroTriggerButton == KeyEvent.KEYCODE_BUTTON_L2 || gyroTriggerButton == KeyEvent.KEYCODE_BUTTON_R2) {
                float triggerValue = 0f;
                if (gyroTriggerButton == KeyEvent.KEYCODE_BUTTON_L2) {
                    triggerValue = event.getAxisValue(MotionEvent.AXIS_LTRIGGER);
                } else if (gyroTriggerButton == KeyEvent.KEYCODE_BUTTON_R2) {
                    triggerValue = event.getAxisValue(MotionEvent.AXIS_RTRIGGER);
                }

                boolean isPressed = triggerValue > 0.5f; // Adjust threshold as needed

                if (isPressed) {
                    if (!isGyroActive) {
                        if (isToggleMode) {
                            isGyroActive = !isGyroActive;
                        } else {
                            isGyroActive = true;
                        }
                    }
                } else {
                    if (isGyroActive && !isToggleMode) {
                        isGyroActive = false;
                    }
                }
            }

            // Handle L3 and R3 if necessary
            if (gyroTriggerButton == KeyEvent.KEYCODE_BUTTON_THUMBL || gyroTriggerButton == KeyEvent.KEYCODE_BUTTON_THUMBR) {
                // Implement detection for L3 and R3 presses via MotionEvent if they don't generate KeyEvents
                // You may need to check specific axes or custom input methods here
            }
        }
        return handled;
    }


    public boolean onKeyEvent(KeyEvent event) {
        ensureControllerForEvent(event.getDevice());
        boolean handled = false;
        final ExternalController controller = currentController;

        if (event.getKeyCode() == gyroTriggerButton) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (isToggleMode) {
                    isGyroActive = !isGyroActive;
                } else {
                    isGyroActive = true;
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP && !isToggleMode) {
                isGyroActive = false;

                // Reset the analog stick to center when the gyro activator is released
                if (controller != null) {
                    controller.state.thumbRX = 0.0f; // Reset X axis
                    controller.state.thumbRY = 0.0f; // Reset Y axis
                }

                // Immediately send the updated gamepad state
                sendGamepadState();
            }
        }

        if (controller != null && controller.getDeviceId() == event.getDeviceId() && event.getRepeatCount() == 0) {
            int action = event.getAction();

            if (action == KeyEvent.ACTION_DOWN) {
                handled = controller.updateStateFromKeyEvent(event);
            } else if (action == KeyEvent.ACTION_UP) {
                handled = controller.updateStateFromKeyEvent(event);
            }

            if (handled) sendGamepadState();
        }
        return handled;
    }


    public byte getInputType() {
        return inputType;
    }

    public void setInputType(byte inputType) {
        this.inputType = inputType;
        activity.publishGameRumbleInput();
    }

    public ExternalController getCurrentController() {
        return currentController;
    }

    public void execWithDelay(String command, int delaySeconds) {
        if (command == null || command.trim().isEmpty() || delaySeconds < 0) return;

        // Use a scheduled executor for delay
        Executors.newSingleThreadScheduledExecutor().schedule(() -> exec(command), delaySeconds, TimeUnit.SECONDS);
    }

    public void initializeController() {
        triggerType = (byte) preferences.getInt("trigger_type", TRIGGER_IS_AXIS);
        refreshCurrentController(null);
        activity.publishGameRumbleInput();
    }

    private void onControllerDevicesChanged() {
        if (controllerTrackingStopped) return;
        refreshCurrentController(null);
        sendGamepadState();
    }

    private void onControllerDeviceRemoved(int deviceId) {
        synchronized (this) {
            if (controllerTrackingStopped) return;
            if (currentController != null && currentController.getDeviceId() == deviceId) setCurrentController(null);
        }
        onControllerDevicesChanged();
    }

    private void ensureControllerForEvent(InputDevice device) {
        if (ExternalController.isGameController(device) && refreshCurrentController(device)) {
            activity.publishGameRumbleInput();
        }
    }

    private synchronized boolean refreshCurrentController(InputDevice preferredDevice) {
        if (controllerTrackingStopped) return false;
        final ExternalController controller = currentController;
        if (controller != null) {
            InputDevice device = InputDevice.getDevice(controller.getDeviceId());
            if (ExternalController.isGameController(device) && device.getDescriptor().equals(controller.getId())) {
                controller.setTriggerType(triggerType);
                return false;
            }
        }

        ExternalController replacement = controller != null ? ExternalController.getController(controller.getId()) : null;
        if (replacement == null && ExternalController.isGameController(preferredDevice)) {
            replacement = ExternalController.getController(preferredDevice.getId());
        }
        if (replacement == null) replacement = ExternalController.getController(0);
        setCurrentController(replacement);
        return controller != replacement;
    }

    private synchronized void setCurrentController(ExternalController controller) {
        if (currentController == controller) return;
        if (currentController != null) currentController.unregisterListener();
        if (controller != null) {
            controller.setContext(activity);
            controller.setTriggerType(triggerType);
        }
        currentController = controller;
    }



    public void refreshControllerMappings() {
        if (currentController != null) {
            Log.d("WinHandler", "Refreshing controller mappings");
            initializeController(); // Make sure controller state is up-to-date
            sendGamepadState(); // Send updated state to Wine
        }
    }


    /**
     * Show the desktop by minimizing all windows
     */
    public void showDesktop() {
        // Send a command to minimize all windows
        exec("explorer.exe /minall");
    }
}
