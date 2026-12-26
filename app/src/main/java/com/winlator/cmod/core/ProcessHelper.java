package com.winlator.cmod.core;

import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public abstract class ProcessHelper {
    public static final boolean PRINT_DEBUG = false;
    private static final ArrayList<Callback<String>> debugCallbacks = new ArrayList<>();
    private static final AtomicLong debugStreamIds = new AtomicLong();
    private static final AtomicLong debugProcessIds = new AtomicLong();

    /** Optional pipe identity for log recorders; existing live-log callbacks still receive raw lines. */
    public interface DebugOutputCallback extends Callback<String> {
        void onOutput(long streamId, String line);
    }

    /** Diagnostic observation is independent of the legacy callbacks that can close an Activity. */
    public interface DebugProcessCallback extends DebugOutputCallback {
        void onProcessStarted(long processId, int pid);
        void onProcessExited(long processId, int exitCode, boolean outputDrained);
        default void onProcessExited(long processId, int exitCode, boolean outputDrained, long drainMs) {
            onProcessExited(processId, exitCode, outputDrained);
        }
    }
    private static final byte SIGCONT = 18;
    private static final byte SIGSTOP = 19;
    private static final byte SIGTERM = 15;
    private static final byte SIGKILL = 9;

    public static void suspendProcess(int pid) {
        Process.sendSignal(pid, SIGSTOP);
        Log.d("ProcessHelper", "Process suspended with pid: " + pid);
    }

    public static void resumeProcess(int pid) {
        Process.sendSignal(pid, SIGCONT);
        Log.d("ProcessHelper", "Process resumed with pid: " + pid);
    }

    public static void terminateProcess(int pid) {
        Process.sendSignal(pid, SIGTERM);
        Log.d("ProcessHelper", "Process terminated with pid: " + pid);
    }

    public static void killProcess(int pid) {
        Process.sendSignal(pid, SIGKILL);
        Log.d("ProcessHelper", "Process killed with pid: " + pid);
    }

    public static void terminateAllWineProcesses() {
        for (String process : listRunningWineProcesses()) {
            terminateProcess(Integer.parseInt(process));
        }
    }

    public static void killAllWineProcesses() {
        for (String process : listRunningWineProcesses()) {
            killProcess(Integer.parseInt(process));
        }
    }

    public static void pauseAllWineProcesses() {
        for (String process : listRunningWineProcesses()) {
            suspendProcess(Integer.parseInt(process));
        }
    }

    public static void resumeAllWineProcesses() {
        for (String process : listRunningWineProcesses()) {
            resumeProcess(Integer.parseInt(process));
        }
    }

    public static int exec(String command) {
        return exec(command, null);
    }

    public static int exec(String command, String[] envp) {
        return exec(command, envp, null);
    }

    public static int exec(String command, String[] envp, File workingDir) {
        return exec(command, envp, workingDir, null);
    }

    public static int exec(String command, String[] envp, File workingDir, Callback<Integer> terminationCallback) {
        // Store env vars for future use
        EnvironmentManager.setEnvVars(envp);

        int pid = -1;
        try {
            String[] splitCommand = splitCommand(command);
            ProcessBuilder pb = new ProcessBuilder(splitCommand);
            pb.directory(workingDir);
            pb.environment().putAll(EnvironmentManager.getEnvVars());
            boolean capture;
            ArrayList<DebugProcessCallback> observers = new ArrayList<>();
            synchronized (debugCallbacks) {
                capture = !debugCallbacks.isEmpty();
                for (Callback<String> callback : debugCallbacks)
                    if (callback instanceof DebugProcessCallback) observers.add((DebugProcessCallback) callback);
            }
            if (!capture) {
                File null_file = new File("/dev/null");
                pb.redirectError(null_file);
                pb.redirectOutput(null_file);
            }
            //java.lang.Process process = Runtime.getRuntime().exec(splitCommand, envp, workingDir);
            java.lang.Process process = pb.start();

            pid = processPid(process);
            Log.d("ProcessHelper", "Process started with pid: " + pid);
            long processId = debugProcessIds.incrementAndGet();
            for (DebugProcessCallback observer : observers) {
                try { observer.onProcessStarted(processId, pid); }
                catch (RuntimeException ignored) { }
            }
            Thread stdout = capture ? createDebugThread(process.getInputStream(), observers) : null;
            Thread stderr = capture ? createDebugThread(process.getErrorStream(), observers) : null;
            if (!observers.isEmpty()) observeExit(process, processId, observers, stdout, stderr);
            // Legacy terminationCallback delivery is intentionally unchanged: several callers exit
            // the game when a Wine/start launcher exits. DebugProcessCallback records the real status.
        }
        catch (Exception e) {
            // IOException messages may repeat arguments, including credentials.
            Log.e("ProcessHelper", "Cannot start process (" + e.getClass().getSimpleName() + ")");
        }
        return pid;
    }

    private static int processPid(java.lang.Process process) {
        try {
            Field field = process.getClass().getDeclaredField("pid");
            field.setAccessible(true);
            try { return field.getInt(process); }
            finally { field.setAccessible(false); }
        } catch (Exception ignored) {
            try { return ((Number) java.lang.Process.class.getMethod("pid").invoke(process)).intValue(); }
            catch (Exception unavailable) { return -1; }
        }
    }

    private static void observeExit(java.lang.Process process, long processId, List<DebugProcessCallback> observers,
                                    Thread stdout, Thread stderr) {
        Thread waiter = new Thread(() -> {
            try {
                int status = process.waitFor();
                long exited = System.nanoTime();
                long deadline = exited + java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
                for (Thread reader : new Thread[]{stdout, stderr}) {
                    long left = deadline - System.nanoTime();
                    if (reader != null && left > 0) reader.join(Math.max(1, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(left)));
                }
                boolean drained = (stdout == null || !stdout.isAlive()) && (stderr == null || !stderr.isAlive());
                for (DebugProcessCallback observer : observers) {
                    try { observer.onProcessExited(processId, status, drained, (System.nanoTime() - exited) / 1000000); }
                    catch (RuntimeException ignored) { }
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }, "guest-process-exit");
        waiter.setDaemon(true);
        waiter.start();
    }

    private static Thread createDebugThread(final InputStream inputStream) {
        return createDebugThread(inputStream, null);
    }

    private static Thread createDebugThread(final InputStream inputStream, List<DebugProcessCallback> boundObservers) {
        final long streamId = debugStreamIds.incrementAndGet();
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream))) {
                String line;
                String lastPrintedLine = null;
                long duplicateCount = 0;
                while ((line = readDebugLine(reader)) != null) {
                    if (PRINT_DEBUG) {
                        if (line.equals(lastPrintedLine)) {
                            duplicateCount++;
                            if (duplicateCount % 100 == 0) {
                                System.out.println("[suppressed " + duplicateCount + " repeated lines]");
                            }
                        }
                        else {
                            if (duplicateCount > 0 && duplicateCount % 100 != 0) {
                                System.out.println("[suppressed " + duplicateCount + " repeated lines]");
                            }
                            System.out.println(line);
                            lastPrintedLine = line;
                            duplicateCount = 0;
                        }
                    }
                    synchronized (debugCallbacks) {
                        if (!debugCallbacks.isEmpty()) {
                            for (Callback<String> callback : debugCallbacks) {
                                if (boundObservers != null && callback instanceof DebugProcessCallback) continue;
                                if (callback instanceof DebugOutputCallback)
                                    ((DebugOutputCallback) callback).onOutput(streamId, line);
                                else callback.call(line);
                            }
                        }
                    }
                    if (boundObservers != null) for (DebugProcessCallback observer : boundObservers) {
                        try { observer.onOutput(streamId, line); }
                        catch (RuntimeException ignored) { }
                    }
                }
            }
            catch (IOException e) {
                Log.e("ProcessHelper", "Error in debug thread", e);
            }
        }, "guest-process-output");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static String readDebugLine(BufferedReader reader) throws IOException {
        StringBuilder line = new StringBuilder();
        boolean oversized = false, any = false;
        int value;
        while ((value = reader.read()) != -1) {
            any = true;
            if (value == '\n') break;
            if (line.length() < 8192) line.append((char) value);
            else oversized = true;
        }
        if (!any) return null;
        if (oversized) return "[oversized process line omitted]";
        if (line.length() > 0 && line.charAt(line.length() - 1) == '\r') line.setLength(line.length() - 1);
        return line.toString();
    }

    public static void removeAllDebugCallbacks() {
        synchronized (debugCallbacks) {
            debugCallbacks.clear();
            Log.d("ProcessHelper", "All debug callbacks removed");
        }
    }

    public static void addDebugCallback(Callback<String> callback) {
        synchronized (debugCallbacks) {
            if (!debugCallbacks.contains(callback)) debugCallbacks.add(callback);
            Log.d("ProcessHelper", "Added debug callback: " + callback.toString());
        }
    }

    public static void removeDebugCallback(Callback<String> callback) {
        synchronized (debugCallbacks) {
            debugCallbacks.remove(callback);
            Log.d("ProcessHelper", "Removed debug callback: " + callback.toString());
        }
    }

    public static String[] splitCommand(String command) {
        ArrayList<String> result = new ArrayList<>();
        boolean startedQuotes = false;
        String value = "";
        char currChar, nextChar;
        for (int i = 0, count = command.length(); i < count; i++) {
            currChar = command.charAt(i);

            if (startedQuotes) {
                if (currChar == '"') {
                    startedQuotes = false;
                    if (!value.isEmpty()) {
                        value += '"';
                        result.add(value);
                        value = "";
                    }
                }
                else value += currChar;
            }
            else if (currChar == '"') {
                startedQuotes = true;
                value += '"';
            }
            else {
                nextChar = i < count-1 ? command.charAt(i+1) : '\0';
                if (currChar == ' ' || (currChar == '\\' && nextChar == ' ')) {
                    if (currChar == '\\') {
                        value += ' ';
                        i++;
                    }
                    else if (!value.isEmpty()) {
                        result.add(value);
                        value = "";
                    }
                }
                else {
                    value += currChar;
                    if (i == count-1) {
                        result.add(value);
                        value = "";
                    }
                }
            }
        }

        return result.toArray(new String[0]);
    }

    public static String getAffinityMaskAsHexString(String cpuList) {
        String[] values = cpuList.split(",");
        int affinityMask = 0;
        for (String value : values) {
            byte index = Byte.parseByte(value);
            affinityMask |= (int)Math.pow(2, index);
        }
        return Integer.toHexString(affinityMask);
    }

    public static int getAffinityMask(String cpuList) {
        if (cpuList == null || cpuList.isEmpty()) return 0;
        String[] values = cpuList.split(",");
        int affinityMask = 0;
        for (String value : values) {
            byte index = Byte.parseByte(value);
            affinityMask |= (int)Math.pow(2, index);
        }
        return affinityMask;
    }

    public static int getAffinityMask(boolean[] cpuList) {
        int affinityMask = 0;
        for (int i = 0; i < cpuList.length; i++) {
            if (cpuList[i]) affinityMask |= (int)Math.pow(2, i);
        }
        return affinityMask;
    }

    public static int getAffinityMask(int from, int to) {
        int affinityMask = 0;
        for (int i = from; i < to; i++) affinityMask |= (int)Math.pow(2, i);
        return affinityMask;
    }

    public static ArrayList<String> listRunningWineProcesses(){
        File proc = new File("/proc");
        String[] filters = {"wine", "exe"};
        String[] allPids;
        ArrayList<String> filteredPids = new ArrayList<String>();
        List<String> filterList = Arrays.asList(filters);
        allPids = proc.list(new FilenameFilter(){
            public boolean accept(File proc, String filename){
                return new File(proc, filename).isDirectory() && filename.matches("[0-9]+");
            }
        });

        for (int index = 0; index < allPids.length; index++){
            String data = "";
            try {
                FileInputStream fr = new FileInputStream(proc + "/" + allPids[index] + "/stat");
                BufferedReader br = new BufferedReader(new InputStreamReader(fr));
                data = br.readLine();
            }
            catch (IOException e) {}
            for (String filter : filterList) {
                if (data.contains(filter))
                    filteredPids.add(allPids[index]);
            }
        }
        return filteredPids;
    }
}
