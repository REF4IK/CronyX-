#!/usr/bin/env python3
"""Host regression of the actual rumble Java sources, using Android models.

No Gradle/APK/JNI/device execution. Generated stubs, classes and logs stay in
--work-dir (default C:/Temp/opencode/cmod-rumble-output-regression on Windows).
Run: python tools/test_cmod_rumble_output.py --java-home <JDK-17-directory>

Models pin the Android 12/14/16 InputDevice/InputReader contracts, not vendor
Bluetooth firmware. A manager is cached per InputDevice instance; its Binder
token differs from each motor token. One InputReader sequence and one evdev
FF_RUMBLE effect belong to the device, rather than to individual Java motors.
Waveform steps, natural expiry and deliberately injected driver faults run on a
virtual clock. Passing this script does not establish physical motor behavior.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


AOSP_CONTRACT = {
    "InputDevice (Android 12)": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-12.0.0_r1/core/java/android/view/InputDevice.java",
    "InputDevice (Android 14)": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/core/java/android/view/InputDevice.java",
    "InputDevice (Android 16/API36)": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/view/InputDevice.java",
    "InputDeviceVibratorManager": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/core/java/android/hardware/input/InputDeviceVibratorManager.java",
    "InputDeviceVibrator": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/core/java/android/hardware/input/InputDeviceVibrator.java",
    "InputManagerService": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/services/core/java/com/android/server/input/InputManagerService.java",
    "VibratorInputMapper": "https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-14.0.0_r1/services/inputflinger/reader/mapper/VibratorInputMapper.cpp",
    "EventHub": "https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-14.0.0_r1/services/inputflinger/reader/EventHub.cpp",
    "InputDeviceVibratorManager (Android 16/API36)": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/hardware/input/InputDeviceVibratorManager.java",
    "InputDeviceVibrator (Android 16/API36)": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/hardware/input/InputDeviceVibrator.java",
    "InputManagerService (Android 16/API36)": "https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/input/InputManagerService.java",
    "VibratorInputMapper (Android 16/API36)": "https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-16.0.0_r1/services/inputflinger/reader/mapper/VibratorInputMapper.cpp",
}


STUBS = {
    "android/annotation/TargetApi.java": "package android.annotation; public @interface TargetApi { int value(); }",
    "android/os/Build.java": "package android.os; public class Build { public static class VERSION { public static int SDK_INT=31; } public static class VERSION_CODES { public static final int S=31; } }",
    "android/os/SystemClock.java": "package android.os; public class SystemClock { public static volatile long now=10000; public static long elapsedRealtime(){return now;} public static long uptimeMillis(){return now;} }",
    "android/util/Log.java": "package android.util; public class Log { public static int d(String t,String m){return 0;} public static int w(String t,String m){return 0;} public static int w(String t,String m,Throwable e){return 0;} public static int e(String t,String m,Throwable e){return 0;} }",
    "com/winlator/cmod/BuildConfig.java": "package com.winlator.cmod; public class BuildConfig { public static final boolean DEBUG=true; }",
    "com/winlator/cmod/core/EnvVars.java": "package com.winlator.cmod.core; public class EnvVars { public void put(String k,String v){} public void put(String k,int v){} }",
    "android/content/SharedPreferences.java": "package android.content; public interface SharedPreferences { boolean getBoolean(String k,boolean v); int getInt(String k,int v); Editor edit(); interface OnSharedPreferenceChangeListener {} interface Editor { Editor putBoolean(String k,boolean v); Editor putInt(String k,int v); void apply(); } }",
    "com/winlator/cmod/core/MmkvPreferences.java": r"""
package com.winlator.cmod.core;
public class MmkvPreferences implements android.content.SharedPreferences {
    public static final java.util.Map<String,Object> values=new java.util.concurrent.ConcurrentHashMap<>();
    public java.util.Map<String,?> getAll(){return java.util.Collections.emptyMap();}
    public String getString(String k,String v){return v;}
    public java.util.Set<String> getStringSet(String k,java.util.Set<String> v){return v;}
    public boolean getBoolean(String k,boolean v){Object value=values.get(k);return value instanceof Boolean?(Boolean)value:v;}
    public int getInt(String k,int v){Object value=values.get(k);return value instanceof Integer?(Integer)value:v;}
    public long getLong(String k,long v){return v;}
    public float getFloat(String k,float v){return v;}
    public boolean contains(String k){return false;}
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){}
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){}
    public Editor edit(){return new Editor(){
        public Editor putString(String k,String v){return this;}
        public Editor putStringSet(String k,java.util.Set<String> v){return this;}
        public Editor putBoolean(String k,boolean v){values.put(k,v);return this;}
        public Editor putInt(String k,int v){values.put(k,v);return this;}
        public Editor putLong(String k,long v){return this;}
        public Editor putFloat(String k,float v){return this;}
        public Editor remove(String k){return this;}
        public Editor clear(){return this;}
        public boolean commit(){return true;}
        public void apply(){}
    };}
}
""",
    "android/content/Context.java": r"""
package android.content;
public class Context {
    public static final String VIBRATOR_SERVICE="vibrator";
    public final android.os.Vibrator phone;
    public Context(android.os.Vibrator phone){this.phone=phone;}
    public Context getApplicationContext(){return this;}
    public Object getSystemService(String name){android.os.Probe.call();return phone;}
    public java.io.File getFilesDir(){return new java.io.File("unused-host-model");}
}
""",
    "android/os/Probe.java": r"""
package android.os;
public class Probe {
    public static volatile Object session, dispatcher;
    public static final java.util.List<String> failures=new java.util.concurrent.CopyOnWriteArrayList<>();
    public static void call(){
        if(session!=null && Thread.holdsLock(session)) failures.add("Binder under Session monitor");
        if(dispatcher!=null && Thread.holdsLock(dispatcher)) failures.add("Binder under Dispatcher monitor");
        if(dispatcher!=null && !Thread.currentThread().getName().equals("GameRumble-Output")) failures.add("Binder on caller thread");
    }
}
""",
    "android/os/Looper.java": r"""
package android.os;
public class Looper {
    private final java.util.concurrent.BlockingQueue<Runnable> queue=new java.util.concurrent.LinkedBlockingQueue<>();
    private record Delayed(Runnable task,long at,long order) {}
    private final java.util.List<Delayed> delayed=new java.util.ArrayList<>();
    private final java.util.Map<Runnable,Integer> queuedPosts=new java.util.IdentityHashMap<>();
    private int pendingPosts;
    private long order;
    private final Runnable quit=()->{};
    private volatile java.util.concurrent.CountDownLatch gate=new java.util.concurrent.CountDownLatch(0);
    public final java.util.concurrent.atomic.AtomicInteger posts=new java.util.concurrent.atomic.AtomicInteger();
    public final java.util.concurrent.atomic.AtomicInteger maxPending=new java.util.concurrent.atomic.AtomicInteger();
    public void hold(){gate=new java.util.concurrent.CountDownLatch(1);}
    public void release(){gate.countDown();}
    public boolean post(Runnable task){
        // Count actual Handler.post work; test barriers and due expiry
        // messages are separate entries, not additional scheduled drains.
        synchronized(queue){queue.add(task);queuedPosts.merge(task,1,Integer::sum);pendingPosts++;posts.incrementAndGet();maxPending.accumulateAndGet(pendingPosts,Math::max);}
        return true;
    }
    public boolean postDelayed(Runnable task,long delay){synchronized(delayed){delayed.add(new Delayed(task,SystemClock.now+Math.max(0,delay),order++));}return true;}
    public void removeCallbacks(Runnable task){synchronized(delayed){delayed.removeIf(e->e.task()==task);}synchronized(queue){queue.removeIf(e->e==task);Integer count=queuedPosts.remove(task);if(count!=null)pendingPosts-=count;}}
    public void dispatchDue(){synchronized(delayed){delayed.sort(java.util.Comparator.comparingLong(Delayed::at).thenComparingLong(Delayed::order));var it=delayed.iterator();while(it.hasNext()){var e=it.next();if(e.at()<=SystemClock.now){queue.add(e.task());it.remove();}}}}
    public int due(){synchronized(delayed){return (int)delayed.stream().filter(e->e.at()<=SystemClock.now).count();}}
    public int delayedCount(){synchronized(delayed){return delayed.size();}}
    public void barrier()throws Exception{var done=new java.util.concurrent.CountDownLatch(1);queue.add(done::countDown);if(!done.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("Looper barrier timed out");}
    void loop(){try{for(;;){Runnable task=queue.take();synchronized(queue){Integer count=queuedPosts.get(task);if(count!=null){pendingPosts--;if(count==1)queuedPosts.remove(task);else queuedPosts.put(task,count-1);}}gate.await();if(task==quit)return;task.run();}}catch(InterruptedException e){throw new AssertionError(e);}}
    boolean quitSafely(){queue.add(quit);return true;}
}
""",
    "android/os/HandlerThread.java": r"""
package android.os;
public class HandlerThread extends Thread {
    private final Looper looper=new Looper();
    public static volatile boolean holdNew;
    public HandlerThread(String name){super(name);setDaemon(true);if(holdNew)looper.hold();}
    public Looper getLooper(){return looper;}
    public void run(){looper.loop();}
    public boolean quitSafely(){return looper.quitSafely();}
}
""",
    "android/os/Handler.java": "package android.os; public class Handler { private final Looper looper; public Handler(Looper looper){this.looper=looper;} public boolean post(Runnable task){return looper.post(task);} public boolean postDelayed(Runnable task,long delay){return looper.postDelayed(task,delay);} public void removeCallbacks(Runnable task){looper.removeCallbacks(task);} }",
    "android/os/VibrationEffect.java": r"""
package android.os;
public class VibrationEffect {
    public static final int DEFAULT_AMPLITUDE=-1;
    public final long duration;
    public final int amplitude;
    public final long[] timings;
    public final int[] amplitudes;
    public final int repeat;
    private VibrationEffect(long d,int a){duration=d;amplitude=a;timings=new long[]{d};amplitudes=new int[]{a};repeat=-1;}
    private VibrationEffect(long[] t,int[] a,int r){timings=t.clone();amplitudes=a.clone();repeat=r;duration=java.util.Arrays.stream(t).sum();amplitude=a[0];}
    public static VibrationEffect createOneShot(long d,int a){
        if(d<1 || a==0 || a < -1 || a>255)throw new IllegalArgumentException();
        return new VibrationEffect(d,a);
    }
    public static VibrationEffect createWaveform(long[] t,int[] a,int r){
        if(t.length==0||t.length!=a.length||r < -1||r>=t.length)throw new IllegalArgumentException();
        long total=0;for(int i=0;i<t.length;i++){if(t[i]<0||a[i]<-1||a[i]>255)throw new IllegalArgumentException();total+=t[i];}
        if(total==0)throw new IllegalArgumentException();return new VibrationEffect(t,a,r);
    }
}
""",
    "android/os/Vibrator.java": r"""
package android.os;
public class Vibrator {
    public volatile boolean present=true, amplitudeControl=true, failPlay,ignoreExpiry,dropNextCancel;
    public volatile int plays,cancels;
    public volatile long until;
    public volatile VibrationEffect last;
    public volatile java.util.concurrent.CountDownLatch entered,release,cancelEntered,cancelRelease;
    public boolean hasVibrator(){Probe.call();return present;}
    public boolean hasAmplitudeControl(){Probe.call();return amplitudeControl;}
    DeviceFF device;
    int channel=-1;
    public final Object token=new Object();
    public int amplitude(){return device==null?(active()&&last!=null?sample(last,SystemClock.now-started):0):device.amplitude(channel);}
    private volatile long started;
    public boolean active(){return device==null?until>SystemClock.now:device.amplitude(channel)!=0;}
    static int sample(VibrationEffect effect,long elapsed){
        if(elapsed<0)return 0;
        if(elapsed>=effect.duration){if(effect.repeat<0)return 0;long prefix=0;for(int i=0;i<effect.repeat;i++)prefix+=effect.timings[i];elapsed=prefix+(elapsed-prefix)%(effect.duration-prefix);}
        for(int i=0;i<effect.timings.length;i++){if(elapsed<effect.timings[i])return effect.amplitudes[i];elapsed-=effect.timings[i];}return 0;
    }
    void played(VibrationEffect effect){
        plays++;last=effect;started=SystemClock.now;long elapsed=0,lastOn=0;for(int i=0;i<effect.timings.length;i++){elapsed+=effect.timings[i];if(effect.amplitudes[i]!=0)lastOn=elapsed;}
        until=lastOn==0?0:(ignoreExpiry&&effect.amplitudes[effect.amplitudes.length-1]!=0?Long.MAX_VALUE:SystemClock.now+lastOn);
    }
    public void vibrate(VibrationEffect effect){
        Probe.call();
        java.util.concurrent.CountDownLatch signal=entered,wait=release;
        if(signal!=null){entered=null;signal.countDown();try{if(!wait.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("Binder gate timeout");}catch(InterruptedException e){throw new AssertionError(e);}}
        if(device!=null)device.playMono(token,effect);else played(effect);
        if(failPlay)throw new IllegalStateException("Failed after starting hardware");
    }
    public void cancel(){
        Probe.call();
        var signal=cancelEntered;var wait=cancelRelease;
        if(signal!=null){cancelEntered=null;signal.countDown();try{if(!wait.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("cancel gate timeout");}catch(InterruptedException e){throw new AssertionError(e);}}
        cancels++;if(device!=null){device.cancel(token);return;}if(dropNextCancel){dropNextCancel=false;return;}until=0;
    }
}
""",
    "android/os/DeviceFF.java": r"""
package android.os;
/** AOSP: one device sequence, owner token and FF effect. No per-token timers.
 * Wrong-token cancel is a no-op. Replacing the sequence invalidates ALL old
 * waveform steps even when a new InputDevice instance uses a different token.
 * ignoreExpiry/dropNextCancel emulate vendor faults, not AOSP guarantees.
 */
public class DeviceFF {
    public final java.util.Map<Integer,Vibrator> motors=new java.util.LinkedHashMap<>();
    public final java.util.List<String> trace=new java.util.ArrayList<>();
    private java.util.Map<Integer,VibrationEffect> sequence=java.util.Map.of();
    private final java.util.Map<Integer,Integer> hardware=new java.util.HashMap<>();
    public Object owner;
    private long until,nextStep,generation;
    private long[] pattern=new long[0];
    private int index,repeat;
    private boolean vibrating,ffPlaying;
    public boolean connected=true,deferTimeouts;
    public int wrongCancels,starts,stops;
    public void bind(int id,Vibrator motor){motors.put(id,motor);motor.device=this;motor.channel=id;}
    private void log(String message){trace.add(SystemClock.now+" "+message);if(trace.size()>100)trace.remove(0);}
    public synchronized void play(Object token,java.util.Map<Integer,VibrationEffect> effects){
        settle();if(!connected)return;
        // InputManagerService.vibrateCombined takes the first channel's
        // timing pattern (SparseArray order) for every channel. It does not
        // independently schedule asymmetric per-channel durations.
        effects=new java.util.TreeMap<>(effects);
        if(effects.size()>1){VibrationEffect first=effects.values().iterator().next();var normalized=new java.util.LinkedHashMap<Integer,VibrationEffect>();
            for(var e:effects.entrySet()){
                if(e.getValue().amplitudes.length!=first.timings.length)throw new IllegalArgumentException("AOSP native pattern/amplitude length mismatch");
                normalized.put(e.getKey(),VibrationEffect.createWaveform(first.timings,e.getValue().amplitudes,first.repeat));
            }effects=normalized;}
        sequence=new java.util.LinkedHashMap<>(effects);owner=token;generation++;vibrating=true;starts++;
        VibrationEffect first=effects.values().iterator().next();pattern=first.timings;repeat=first.repeat;index=-1;
        until=repeat>=0?Long.MAX_VALUE:SystemClock.now+first.duration;
        // A mono InputDeviceVibrator API addresses the whole FF device. The
        // Java vibrator id does not give it an independent native FF effect.
        for(var entry:motors.entrySet()){
            VibrationEffect effect=effects.get(entry.getKey());
            if(effect!=null){long previous=entry.getValue().until;entry.getValue().played(effect);entry.getValue().until=previous;}
        }
        step();
        log("play generation="+generation+" owner="+System.identityHashCode(token)+" channels="+effects.keySet()+" until="+until);
    }
    public synchronized void playMono(Object token,VibrationEffect effect){var values=new java.util.LinkedHashMap<Integer,VibrationEffect>();for(int id:motors.keySet())values.put(id,effect);play(token,values);}
    public synchronized void cancel(Object token){
        settle();if(!vibrating||owner!=token){wrongCancels++;log("ignored cancel owner="+System.identityHashCode(token));return;}
        vibrating=false;generation++;hardwareStop();log("cancel generation="+generation);
    }
    private void hardwareStop(){
        // EventHub clears ffEffectPlaying before writing EV_FF=0. A vendor
        // may drop that write; subsequent ordinary cancel has no effect until
        // a new nonzero FF upload starts another effect (the DS4 workaround).
        if(!ffPlaying)return;ffPlaying=false;stops++;boolean dropped=false;
        for(var motor:motors.values()){if(motor.dropNextCancel){motor.dropNextCancel=false;dropped=true;}else motor.until=0;}
        log("EV_FF stop dropped="+dropped);
    }
    private void step(){
        index++;if(index>=pattern.length){if(repeat<0){vibrating=false;hardwareStop();log("natural expiry generation="+generation);return;}index=repeat;}
        boolean on=false;for(var e:sequence.values())if(e.amplitudes[index]!=0)on=true;
        if(on){
            ffPlaying=true;for(var entry:motors.entrySet()){
                VibrationEffect effect=sequence.get(entry.getKey());int value=effect==null?0:effect.amplitudes[index];hardware.put(entry.getKey(),value);
                Vibrator motor=entry.getValue();motor.until=value==0?0:(motor.ignoreExpiry?Long.MAX_VALUE:SystemClock.now+pattern[index]);
            }
        }else hardwareStop();
        // InputReader schedules the next step relative to processing time.
        // Late callbacks do not replay every old token's missed steps.
        nextStep=SystemClock.now+pattern[index];
    }
    private void settle(){
        int guard=0;while(vibrating&&!deferTimeouts&&SystemClock.now>=nextStep){if(++guard>1000)throw new AssertionError("zero-duration waveform loop");step();}
    }
    public synchronized int amplitude(int id){
        settle();Vibrator motor=motors.get(id);if(!connected||motor==null)return 0;
        return motor.until>SystemClock.now?hardware.getOrDefault(id,0):0;
    }
    public synchronized void disconnect(){connected=false;vibrating=false;generation++;motors.values().forEach(m->m.until=0);log("disconnect");}
    public synchronized String describe(){return "owner="+System.identityHashCode(owner)+" generation="+generation+" motors="+motors.keySet()+" trace="+trace;}
}
""",
    "android/os/CombinedVibration.java": r"""
package android.os;
public class CombinedVibration {
    public final java.util.Map<Integer,VibrationEffect> effects;
    private CombinedVibration(java.util.Map<Integer,VibrationEffect> v){effects=new java.util.LinkedHashMap<>(v);}
    public static ParallelCombination startParallel(){return new ParallelCombination();}
    public static class ParallelCombination {
        private final java.util.Map<Integer,VibrationEffect> values=new java.util.LinkedHashMap<>();
        public ParallelCombination addVibrator(int id,VibrationEffect value){values.put(id,value);return this;}
        public CombinedVibration combine(){if(values.isEmpty())throw new IllegalArgumentException();return new CombinedVibration(values);}
    }
}
""",
    "android/os/VibratorManager.java": r"""
package android.os;
public class VibratorManager {
    public final java.util.Map<Integer,Vibrator> motors=new java.util.LinkedHashMap<>();
    public final Object token=new Object();
    public DeviceFF ff=new DeviceFF();
    public volatile int plays,cancels;
    public boolean failCancel,failPlay,failCancelAfter;
    public volatile java.util.concurrent.CountDownLatch entered,release,cancelEntered,cancelRelease;
    public int[] explicitIds;
    public CombinedVibration last;
    public Vibrator fallback;
    public int[] getVibratorIds(){Probe.call();return explicitIds!=null?explicitIds:motors.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();}
    public Vibrator getVibrator(int id){Probe.call();return motors.get(id);}
    public Vibrator getDefaultVibrator(){Probe.call();return fallback!=null?fallback:(motors.isEmpty()?null:motors.get(motors.keySet().stream().min(Integer::compare).orElseThrow()));}
    public void bind(){for(var e:motors.entrySet())ff.bind(e.getKey(),e.getValue());}
    public static void gate(java.util.concurrent.CountDownLatch signal,java.util.concurrent.CountDownLatch release){if(signal==null)return;signal.countDown();try{if(!release.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("manager Binder gate timeout");}catch(InterruptedException e){throw new AssertionError(e);}}
    public void vibrate(CombinedVibration value){Probe.call();var signal=entered;entered=null;gate(signal,release);plays++;last=value;ff.play(token,value.effects);if(failPlay)throw new IllegalStateException("play failed after starting device");}
    public void cancel(){Probe.call();var signal=cancelEntered;cancelEntered=null;gate(signal,cancelRelease);cancels++;if(failCancel)throw new IllegalStateException("cancel failed before delivery");ff.cancel(token);if(failCancelAfter)throw new IllegalStateException("cancel reply failed after delivery");}
}
""",
    "android/view/InputDevice.java": r"""
package android.view;
public class InputDevice {
    public static final int SOURCE_GAMEPAD=0x401,SOURCE_JOYSTICK=0x1000010;
    public static final java.util.Map<Integer,InputDevice> devices=new java.util.concurrent.ConcurrentHashMap<>();
    public boolean virtual;
    public int sources=SOURCE_GAMEPAD;
    public int vendor,product,id=42,generation=1;
    public android.os.Vibrator vibrator;
    public android.os.VibratorManager manager;
    public static InputDevice getDevice(int id){android.os.Probe.call();return devices.get(id);}
    public int getId(){return id;}
    public int getGeneration(){return generation;}
    public String getDescriptor(){return "host-controller-"+id;}
    public boolean isVirtual(){return virtual;}
    public int getVendorId(){return vendor;}
    public int getProductId(){return product;}
    public boolean supportsSource(int s){return (sources&s)==s;}
    public android.os.Vibrator getVibrator(){android.os.Probe.call();return vibrator;}
    public android.os.VibratorManager getVibratorManager(){android.os.Probe.call();if(android.os.Build.VERSION.SDK_INT<31)throw new AssertionError("API31 on old Android");return manager;}
}
""",
}


REGRESSION = r"""
import android.content.Context;
import android.os.*;
import android.view.InputDevice;
import com.winlator.cmod.inputcontrols.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

public class RumbleRegression {
    static int checks,failures;
    static boolean verbose;
    static final java.util.List<String> failed=new java.util.ArrayList<>();
    static long time=10000;
    static void check(boolean value,String name){checks++;if(!value){failures++;failed.add(name);System.out.println("FAIL "+name);}else if(verbose)System.out.println("PASS "+name);}
    static void require(boolean value,String name){if(!value)throw new AssertionError(name);}
    interface Case {void run()throws Exception;}
    static void suite(String name,Case task){int before=checks,bad=failures;try{task.run();}catch(Throwable e){failures++;failed.add(name+": "+e);System.out.println("FAIL suite="+name+" exception="+e);e.printStackTrace(System.out);}System.out.println("SUITE "+name+" checks="+(checks-before)+" failures="+(failures-bad));}
    static void await(BooleanSupplier ready,String name)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!ready.getAsBoolean()){if(System.nanoTime()>end)throw new AssertionError(name);Thread.sleep(1);}
    }
    static Object field(Object value,String name)throws Exception{Field f=value.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(value);}
    static void set(Object value,String name,Object next)throws Exception{Field f=value.getClass().getDeclaredField(name);f.setAccessible(true);f.set(value,next);}
    static void invoke(Object value,String name,Class<?>[] types,Object... args)throws Exception{
        Method m=value.getClass().getDeclaredMethod(name,types);m.setAccessible(true);
        synchronized(value){try{m.invoke(value,args);}catch(InvocationTargetException e){throw new AssertionError(e.getCause());}}
    }
    static class Fixture implements AutoCloseable {
        final Vibrator phone,low=new Vibrator(),high=new Vibrator(),legacy=new Vibrator();
        final VibratorManager manager=new VibratorManager();
        final InputDevice device=new InputDevice();
        final Context context;
        GameRumbleDispatcher actor;
        GameRumbleSession session;
        Fixture(int api){this(api,new Vibrator());}
        Fixture(int api,Vibrator phone){
            this.phone=phone;context=new Context(phone);
            com.winlator.cmod.core.MmkvPreferences.values.clear();
            Probe.session=Probe.dispatcher=null;Build.VERSION.SDK_INT=api;SystemClock.now=(time+=10000);
            InputDevice.devices.clear();manager.motors.put(7,low);manager.motors.put(13,high);
            manager.bind();device.manager=manager;device.vibrator=legacy;InputDevice.devices.put(42,device);
        }
        GameRumbleDispatcher actor()throws Exception{
            actor=new GameRumbleDispatcher(context);Probe.dispatcher=actor;
            actor.setTarget(GameRumbleOutput.TARGET_BOTH);actor.setControllerDeviceId(42);return actor;
        }
        GameRumbleSession session()throws Exception{
            GameRumbleSession value=sessionForDevice(42);
            // The existing mixed-output scenarios explicitly request both devices.
            value.setTarget(GameRumbleOutput.TARGET_BOTH);return value;
        }
        GameRumbleSession sessionForDevice(int deviceId)throws Exception{
            session=new GameRumbleSession(context);actor=(GameRumbleDispatcher)field(session,"output");
            Probe.session=session;Probe.dispatcher=actor;session.updateInput(new GamepadState(),true,deviceId,true);return session;
        }
        HandlerThread worker()throws Exception{return (HandlerThread)field(actor,"thread");}
        void flush()throws Exception{
            if(!(Boolean)field(actor,"closed")){for(int i=0;i<20;i++){worker().getLooper().dispatchDue();worker().getLooper().barrier();if(worker().getLooper().due()==0)break;}}
            await(()->{try{synchronized(actor){return !(Boolean)field(actor,"scheduled");}}catch(Exception e){throw new AssertionError(e);}},"actor did not drain");
        }
        void hold()throws Exception{worker().getLooper().hold();}
        void release()throws Exception{worker().getLooper().release();}
        boolean silent(){return !phone.active()&&!low.active()&&!high.active()&&!legacy.active();}
        public void close()throws Exception{
            HandlerThread.holdNew=false;
            if(phone.release!=null)phone.release.countDown();
            if(phone.cancelRelease!=null)phone.cancelRelease.countDown();
            if(manager.release!=null)manager.release.countDown();
            if(manager.cancelRelease!=null)manager.cancelRelease.countDown();
            if(actor!=null){release();if(session!=null)session.close();else actor.close();worker().join(5000);check(!worker().isAlive(),"worker quits after final close");}
            Probe.session=Probe.dispatcher=null;
        }
    }
    static void tick(GameRumbleSession s,long now)throws Exception{SystemClock.now=now;invoke(s,"dispatchLocked",new Class<?>[]{long.class},now);}
    static void packet(GameRumbleSession s,int seq,int low,int high,int duration,long now)throws Exception{
        SystemClock.now=now;ByteBuffer b=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(GameRumbleProtocol.MAGIC).putShort((short)1).put((byte)2).put((byte)0).putLong(123).putInt(1000).putInt(seq).putShort((short)low).putShort((short)high).putShort((short)duration).putShort((short)1);
        var value=GameRumbleProtocol.decode(b.array(),32,123);if(value==null)throw new AssertionError("invalid fixture packet");
        invoke(s,"acceptPacketLocked",new Class<?>[]{GameRumbleProtocol.Packet.class,int.class,long.class},value,40000,now);tick(s,now);
    }
    static void engineCases()throws Exception{
        for(int api:new int[]{26,30,31})try(Fixture f=new Fixture(api)){
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setControllerDeviceId(42);o.test();check(f.silent(),"engine defaults OFF API"+api);
            o.setTarget(3);o.play(32768,65535,Integer.MAX_VALUE);check(f.phone.last.amplitude==255&&f.phone.last.duration==3000,"engine clamps and blends phone API"+api);
            if(api==31){check(f.low.last.amplitude==128&&f.high.last.amplitude==255,"independent motors");o.play(0,65535,100);check(!f.low.active()&&f.high.active(),"zero low cancels old motor");o.play(65535,0,100);check(f.low.active()&&!f.high.active(),"zero high cancels old motor");}
            else check(f.legacy.active()&&f.legacy.last.amplitude==255,"legacy max fallback API"+api);
             o.play(0,0,100);check(f.silent(),"engine exact zero API"+api);o.test();o.setIntensity(0);check(f.silent(),"intensity zero API"+api);
            o.setIntensity(1);o.play(0,1,1);Vibrator motor=api==31?f.high:f.legacy;check(motor.last.amplitude==1,"positive amplitude survives scaling API"+api);
            o.stop();o.setTarget(2);int phonePlays=f.phone.plays;o.setControllerDeviceId(-1);o.test();check(f.phone.plays==phonePlays&&f.silent(),"controller only never redirects API"+api);
            o.touchPhone();check(f.phone.last.duration==50&&f.phone.last.amplitude==-1,"touch uses phone default amplitude API"+api);
            o.close();o.test();o.touchPhone();check(f.silent(),"closed engine rejects touch/play API"+api);
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setControllerDeviceId(42);o.setTarget(2);o.play(50000,10000,1500);
            int plays=f.manager.plays,cancels=f.manager.cancels;o.touchPhone();
            check(f.low.active()&&f.high.active()&&f.manager.plays==plays&&f.manager.cancels==cancels,"engine touch leaves controller uninterrupted");
            o.play(50000,10000,100);check(!f.phone.active(),"touch does not change game target");o.close();check(f.silent(),"close cancels tracked phone touch and controller");
            o=new GameRumbleOutput(f.context);o.setTarget(3);o.setControllerDeviceId(42);f.low.amplitudeControl=f.high.amplitudeControl=false;o.test();check(f.low.last.amplitude==-1&&f.high.last.amplitude==-1,"per-motor DEFAULT_AMPLITUDE");
            f.manager.failCancel=true;o.stop();check(f.silent(),"undelivered manager cancel is recovered through the owner manager, not per-motor tokens");o.close();
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setControllerDeviceId(42);o.setTarget(2);
            o.play(50000,10000,1500);int cancels=f.manager.cancels;
            for(int i=0;i<120;i++)o.play(30000+i,10000+i,1500);
            check(f.manager.cancels==cancels,"rapid controller refresh replaces a full effect without cancel/start flood");
            o.play(0,65535,1500);
            check(f.manager.last.effects.size()==2&&f.low.last.amplitude==0&&!f.low.active()&&f.high.active(),"zero low is explicit in replacement stereo effect");
            check(java.util.Arrays.equals(f.manager.last.effects.get(7).timings,f.manager.last.effects.get(13).timings),"zero/nonzero channels use the same stereo timing, required by InputManagerService");
            o.play(65535,0,1500);
            check(f.manager.last.effects.size()==2&&f.high.last.amplitude==0&&!f.high.active()&&f.low.active(),"zero high is explicit in replacement stereo effect");
            check(java.util.Arrays.equals(f.manager.last.effects.get(7).timings,f.manager.last.effects.get(13).timings),"nonzero/zero channels use the same stereo timing, required by InputManagerService");
            int plays=f.manager.plays;o.stop();check(f.silent()&&f.manager.plays==plays,"ordinary controller stop adds no reset pulse");o.close();
        }
        for(int product:new int[]{0x05c4,0x09cc})try(Fixture f=new Fixture(31)){
            f.device.vendor=0x054c;f.device.product=product;f.low.ignoreExpiry=f.high.ignoreExpiry=true;
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setControllerDeviceId(42);o.setTarget(2);o.play(50000,20000,1500);
            f.low.dropNextCancel=f.high.dropNextCancel=true;o.stop();
            check(f.manager.last.effects.size()==2&&f.low.last.repeat==-1&&f.high.last.repeat==-1
                    &&java.util.Arrays.equals(f.low.last.timings,new long[]{1,20})
                    &&java.util.Arrays.equals(f.low.last.amplitudes,new int[]{1,0}),"DS4 terminal reset is bounded and covers both motors product="+product);
            SystemClock.now+=2;check(f.silent(),"DS4 reset clears modeled stuck hardware after a dropped cancel product="+product);
            o.play(10000,0,1500);check(f.low.active()&&!f.high.active(),"fresh DS4 play replaces reset without a stale delayed cancellation product="+product);
            o.close();SystemClock.now+=2;check(f.silent(),"DS4 close also resets motors product="+product);
        }
    }
    static void dispatcherCases()throws Exception{
        try(Fixture f=new Fixture(31)){
            GameRumbleDispatcher a=f.actor();f.flush();long start=SystemClock.now;
            // Fault injection: both the kernel duration and native InputReader
            // timeout are stalled. A normal InputReader natural expiry would
            // already cancel hardware before the Java Handler expiry runs.
            f.low.ignoreExpiry=f.high.ignoreExpiry=true;f.manager.ff.deferTimeouts=true;a.play(50000,20000,100);f.flush();int cancels=f.manager.cancels;
            SystemClock.now=start+101;f.flush();
            check(f.silent()&&f.manager.cancels>cancels,"expiry explicitly cancels a controller that ignores hardware duration without any RX tick");
            start=SystemClock.now;a.play(50000,20000,100);f.flush();SystemClock.now=start+50;a.play(40000,10000,100);f.flush();
            SystemClock.now=start+110;f.flush();check(f.low.active()&&f.high.active(),"old expiry cannot cancel a renewed controller lease");
            SystemClock.now=start+150;f.flush();check(f.silent(),"renewed lease explicitly stops at its own deadline");
        }
        try(Fixture f=new Fixture(31)){
            HandlerThread.holdNew=true;GameRumbleDispatcher a=f.actor();HandlerThread.holdNew=false;
            long start=SystemClock.now;a.play(50000,0,100);SystemClock.now=start+101;f.release();f.flush();
            check(f.silent()&&f.phone.plays==0&&f.manager.plays==0,"expired queued play never starts");
            f.hold();SystemClock.now=start+200;a.play(50000,0,1500);SystemClock.now=start+700;f.release();f.flush();
            check(f.phone.last.duration==1000&&f.phone.until==start+1700,"queue delay is subtracted from absolute expiry");
            f.hold();int cancels=f.phone.cancels;a.stop();a.play(65535,0,1500);f.release();f.flush();
            check(f.phone.cancels>cancels&&f.phone.active(),"stop latch survives a later coalesced play");
            f.hold();a.play(65535,65535,1500);a.play(0,0,1500);f.release();f.flush();check(f.silent(),"latest zero cancels coalesced play");
            f.hold();for(int i=0;i<20000;i++)a.play(i,65535,1500);a.setTarget(1);a.setTarget(2);a.setIntensity(75);a.play(65535,0,1500);f.release();f.flush();
            check(!f.phone.active()&&f.low.active()&&f.low.last.amplitude==191,"latest configuration wins queued burst");
            check(f.worker().getLooper().maxPending.get()<=1,"at most one pending Runnable during burst");
            f.hold();a.play(65535,65535,1500);a.close();a.test();a.touchPhone();f.release();f.flush();
            check(f.silent()&&(Boolean)field(field(a,"engine"),"closed"),"close discards play/touch and closes engine");
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleDispatcher a=f.actor();f.flush();a.play(65535,0,1500);f.flush();int phone=f.phone.plays,controller=f.manager.plays;
            a.touchPhone();f.flush();check(f.phone.plays==phone&&f.manager.plays==controller,"game phone suppresses touch on worker");
            a.stop();f.flush();a.test();f.flush();phone=f.phone.plays;a.touchPhone();f.flush();check(f.phone.plays==phone,"test phone suppresses touch");
            a.setTarget(2);a.play(65535,0,1500);f.flush();controller=f.manager.plays;int cancel=f.manager.cancels;a.touchPhone();f.flush();
            check(f.phone.active()&&f.manager.plays==controller&&f.manager.cancels==cancel,"controller-only game permits independent phone touch");
            a.setTarget(0);f.flush();a.touchPhone();f.flush();check(f.phone.active()&&!f.low.active(),"TARGET_OFF still permits ordinary touch");
            f.hold();phone=f.phone.plays;a.touchPhone();a.play(65535,0,1500);f.release();f.flush();check(f.phone.plays==phone,"game play cancels older pending touch even when target OFF");
            a.setTarget(1);f.flush();f.hold();a.touchPhone();a.stop();f.release();f.flush();check(f.silent(),"zero discards pending touch");
            f.hold();a.touchPhone();SystemClock.now+=51;f.release();f.flush();check(f.silent(),"delayed stale touch is dropped");
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleDispatcher a=f.actor();f.flush();a.play(65535,0,1500);f.flush();
            CountDownLatch entered=new CountDownLatch(1);f.phone.cancelEntered=entered;f.phone.cancelRelease=new CountDownLatch(1);
            f.hold();a.stop();a.play(20000,0,1500);f.release();
            check(entered.await(5,TimeUnit.SECONDS),"worker cancellation is in flight before a newer touch");
            a.touchPhone();f.phone.cancelRelease.countDown();f.flush();
            check(f.phone.active()&&f.phone.last.amplitude==78&&f.phone.last.duration==1500,"newer touch cannot consume in-flight pending game play");
            check(f.worker().getLooper().maxPending.get()<=1,"in-flight updates still use one pending Runnable");
        }
    }
    static void sessionCases()throws Exception{
        try(Fixture f=new Fixture(31)){
            GameRumbleSession s=f.session();f.flush();check(!s.isClosed(),"new Session reports open");long start=SystemClock.now;
            packet(s,1,40000,0,100,start);f.flush();packet(s,2,40000,0,100,start+50);f.flush();tick(s,start+110);f.flush();
            check(f.phone.active()&&f.phone.until==start+150&&f.phone.plays==2,"short lease extends hardware before 500ms");
            tick(s,start+150);f.flush();check(f.silent(),"short lease expiry stops output");
            packet(s,3,40000,0,1500,start+200);f.flush();int count=f.phone.plays;
            packet(s,4,40000,0,1500,start+300);f.flush();check(f.phone.plays==count,"normal 1500ms lease retains 500ms dedup");
            packet(s,5,40000,0,1500,start+700);f.flush();check(f.phone.plays==count+1,"normal 500ms refresh dispatches");
            packet(s,6,0,0,0,start+701);f.flush();check(f.silent(),"explicit game zero stops");
            s.test();f.flush();long test=SystemClock.now;check(s.isPhoneRumbling(),"hardware test updates phone status");tick(s,test+200);f.flush();check(f.phone.active(),"idle RX tick does not cut 250ms test");
            packet(s,7,0,0,0,test+201);f.flush();check(f.silent()&&!(Boolean)field(s,"testing")&&!s.isPhoneRumbling(),"explicit zero cancels test and bookkeeping");
            s.test();f.flush();packet(s,8,10000,0,1500,SystemClock.now+1);f.flush();check(!(Boolean)field(s,"testing")&&f.phone.last.duration==1500,"fresh game command replaces hardware test");
            s.test();f.flush();packet(s,8,10000,0,1500,SystemClock.now+1);f.flush();check((Boolean)field(s,"testing"),"replayed command cannot cancel a newer test");
            s.setPaused(true);f.flush();int phone=f.phone.plays;s.test();s.touchHaptic();f.flush();check(f.silent()&&f.phone.plays==phone,"paused Session rejects test and touch");
            s.setPaused(false);f.flush();s.test();f.flush();s.setTarget(0);f.flush();check(f.silent()&&!(Boolean)field(s,"testing"),"TARGET_OFF cancels current test");
            s.touchHaptic();f.flush();check(f.phone.active(),"Session touch works with game rumble OFF");
            s.setTarget(3);f.flush();packet(s,9,50000,0,1500,SystemClock.now+1);f.flush();s.setIntensity(0);f.flush();check(f.silent(),"Session intensity zero stops");
            s.setIntensity(100);f.flush();s.test();f.flush();s.setPaused(true);f.flush();check(f.silent(),"pause cancels active hardware test");
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleSession s=f.session();f.flush();long start=SystemClock.now;packet(s,1,50000,0,1500,start);f.flush();
            InputDevice next=new InputDevice();Vibrator replacement=new Vibrator();next.vibrator=replacement;InputDevice.devices.put(88,next);
            s.updateInput(new GamepadState(),true,88,true);f.flush();tick(s,start+200);f.flush();
            check(f.silent()&&!replacement.active()&&s.getReceivedCommandCount()==0,"controller ID change clears old lease and stops before replacement");
            packet(s,2,50000,0,1500,start+201);f.flush();check(replacement.active()&&!f.low.active(),"replacement requires fresh game packet");
            s.updateInput(null,false,-1,true);f.flush();check(f.silent()&&!replacement.active(),"controller detach stops both outputs");
            s.updateInput(new GamepadState(),true,42,true);packet(s,3,50000,0,1500,start+202);f.flush();s.updateInput(new GamepadState(),true,42,false);f.flush();check(f.silent(),"input disable clears output");
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleSession s=f.session();f.flush();long start=SystemClock.now;
            packet(s,1,40000,0,100,start);f.flush();packet(s,2,40000,0,1500,start+50);f.flush();
            check(f.phone.plays==2&&f.phone.until==start+1550,"short-to-long lease renewal does not wait for 500ms");
            packet(s,3,40000,0,1500,start+100);f.flush();check(f.phone.plays==2,"long lease dedup resumes after short-to-long transition");
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleSession s=f.session();f.flush();CountDownLatch entered=new CountDownLatch(1);f.phone.entered=entered;f.phone.release=new CountDownLatch(1);
            packet(s,1,50000,0,1500,SystemClock.now);check(entered.await(5,TimeUnit.SECONDS),"worker entered modeled Binder");
            long before=System.nanoTime();s.updateInput(new GamepadState(),true,42,true);s.setPaused(true);s.close();
            check(System.nanoTime()-before<TimeUnit.MILLISECONDS.toNanos(250),"publish/pause/close do not wait for Binder");
            check(s.isClosed(),"isClosed is visible before hardware worker finishes closing");
            SystemClock.now+=2000;f.phone.release.countDown();f.flush();check(f.silent(),"late Binder completion cannot leave expired shot active");
        }
        try(Fixture f=new Fixture(31)){
            GameRumbleSession s=f.session();f.flush();packet(s,1,50000,0,1500,SystemClock.now);f.flush();
            DatagramSocket failed=new DatagramSocket((SocketAddress)null){public void receive(DatagramPacket p)throws java.io.IOException{throw new java.io.IOException("modeled failure");}};
            set(s,"socket",failed);int generation=(Integer)field(s,"generation");
            // Invoke without holding the Session monitor: receive owns its own locking.
            Method rx=GameRumbleSession.class.getDeclaredMethod("receive",DatagramSocket.class,long.class,int.class);rx.setAccessible(true);rx.invoke(s,failed,123L,generation);f.flush();
            check((Boolean)field(s,"connected")&&(Boolean)field(s,"inputEnabled")&&failed.isClosed()&&s.getPreparationError()!=null&&f.silent(),"RX IOException preserves pad state and stops rumble");
            s.setTarget(3);f.flush();check(f.silent(),"RX failure cannot resurrect a cached lease through settings");
            s.setPreparationError("fixture");check("fixture".equals(s.getPreparationError()),"preparation error API survives");
            check(GameRumbleSession.class.getMethod("prepare",com.winlator.cmod.core.EnvVars.class,java.io.File.class,String.class)!=null,"guest-directory prepare overload survives");
        }
        try(Fixture f=new Fixture(36)){
            GameRumbleSession s=f.session();f.flush();packet(s,1,50000,15000,1500,SystemClock.now);f.flush();
            int plays=f.manager.plays,cancels=f.manager.cancels,phone=f.phone.plays;
            for(int i=0;i<64;i++){SystemClock.now++;s.setTarget(3);s.setIntensity(100);f.flush();}
            check(f.manager.plays==plays&&f.manager.cancels==cancels&&f.phone.plays==phone,"reapplying current Session target/intensity does not stop/restart an active effect");
            vector(f,3,100,50000,15000,"active Session vector survives repeated identical settings");
            s.setTarget(0);f.flush();s.touchHaptic();f.flush();s.setTarget(0);f.flush();check(f.silent(),"reapplying TARGET_OFF still performs an explicit stop");
            s.setIntensity(0);f.flush();s.touchHaptic();f.flush();s.setIntensity(0);f.flush();check(f.silent(),"reapplying intensity zero still performs an explicit stop");
        }
    }
    static void routingCases()throws Exception{
        for(int api:new int[]{26,31,36})try(Fixture f=new Fixture(api)){
            GameRumbleSession s=f.sessionForDevice(-1);f.flush();
            check(s.getTarget()==GameRumbleOutput.TARGET_PHONE,"screen controls default to phone API"+api);
            packet(s,1,50000,17000,1500,SystemClock.now);f.flush();
            vector(f,1,100,50000,17000,"phone receives game vibration without a controller API"+api);
            s.updateInput(new GamepadState(),true,42,true);f.flush();
            check(s.getTarget()==GameRumbleOutput.TARGET_CONTROLLER&&f.silent(),"connecting a controller selects it and stops old output API"+api);
            packet(s,2,50000,17000,1500,SystemClock.now+1);f.flush();
            vector(f,2,100,50000,17000,"controller connection routes actual game vibration away from phone API"+api);
            check(!s.isPhoneRumbling(),"phone bookkeeping follows automatic controller routing API"+api);
            s.setTarget(GameRumbleOutput.TARGET_BOTH);f.flush();
            vector(f,3,100,50000,17000,"manual both overrides automatic controller choice API"+api);
            int phone=f.phone.plays,controller=f.manager.plays,legacy=f.legacy.plays;
            for(int i=0;i<100;i++)s.updateInput(new GamepadState(),true,42,true);
            f.flush();check(s.getTarget()==GameRumbleOutput.TARGET_BOTH&&f.phone.plays==phone
                    &&f.manager.plays==controller&&f.legacy.plays==legacy,"ordinary input preserves manual routing and active effect API"+api);
            s.updateInput(new GamepadState(),true,-1,true);f.flush();
            check(s.getTarget()==GameRumbleOutput.TARGET_PHONE&&f.silent(),"disconnect selects phone and clears the previous controller lease API"+api);
            tick(s,SystemClock.now+1);f.flush();check(f.silent(),"disconnect cannot replay old vibration on phone API"+api);
            packet(s,3,50000,17000,1500,SystemClock.now+1);f.flush();
            vector(f,1,100,50000,17000,"fresh game command reaches phone after disconnect API"+api);
            s.updateInput(new GamepadState(),true,42,true);f.flush();
            check(s.getTarget()==GameRumbleOutput.TARGET_CONTROLLER,"reconnect selects external controller again API"+api);
            check(com.winlator.cmod.core.MmkvPreferences.values.get(GameRumbleSession.PREF_TARGET).equals(3),
                    "automatic hotplug routing does not overwrite the saved manual preference API"+api);
            s.setTarget(GameRumbleOutput.TARGET_PHONE);f.flush();
            s.updateInput(null,false,-1,false);s.updateInput(new GamepadState(),true,42,true);f.flush();
            check(s.getTarget()==GameRumbleOutput.TARGET_PHONE,"temporary input disable preserves manual phone selection API"+api);
            s.setTarget(GameRumbleOutput.TARGET_OFF);f.flush();
            s.updateInput(new GamepadState(),true,-1,true);s.updateInput(new GamepadState(),true,42,true);
            packet(s,4,65535,65535,1500,SystemClock.now+1);f.flush();s.test();f.flush();
            check(s.getTarget()==GameRumbleOutput.TARGET_OFF&&f.silent(),"hotplug never re-enables explicit Off API"+api);
        }
        for(int saved:new int[]{0,1,2,3})for(int device:new int[]{-1,42})try(Fixture f=new Fixture(36)){
            com.winlator.cmod.core.MmkvPreferences.values.put(GameRumbleSession.PREF_TARGET,saved);
            GameRumbleSession s=f.sessionForDevice(device);f.flush();
            int expected=saved==0?0:device<0?1:2;
            check(s.getTarget()==expected,"startup routes by actual device, including former Both default saved="+saved+" device="+device);
            s.test();f.flush();
            vector(f,expected,100,65535,65535,"test uses the automatically selected device saved="+saved+" device="+device);
            check(s.getReceivedCommandCount()==0,"automatic selection and test do not invent game commands saved="+saved+" device="+device);
        }
    }
    static CombinedVibration stereo(VibrationEffect low,VibrationEffect high){return CombinedVibration.startParallel().addVibrator(7,low).addVibrator(13,high).combine();}
    static VibrationEffect pulse(int amplitude,int duration){return amplitude==0?VibrationEffect.createWaveform(new long[]{duration},new int[]{0},-1):VibrationEffect.createOneShot(duration,amplitude);}
    static String state(Fixture f){return "phone="+f.phone.amplitude()+" low="+f.low.amplitude()+" high="+f.high.amplitude()+" "+f.manager.ff.describe();}
    static int amp(int strength,int intensity){return strength<=0||intensity<=0?0:Math.max(1,(int)Math.round(Math.min(65535,strength)*255.0*Math.min(100,intensity)/65535/100));}
    static void vector(Fixture f,int target,int intensity,int low,int high,String name){
        int left=amp(low,intensity),right=amp(high,intensity);int phone=(target&1)==0?0:Math.max(left,right);
        int actualLow=Build.VERSION.SDK_INT>=31?f.low.amplitude():f.legacy.amplitude();
        int actualHigh=Build.VERSION.SDK_INT>=31?f.high.amplitude():f.legacy.amplitude();
        int wantLow=(target&2)==0?0:(Build.VERSION.SDK_INT>=31?left:Math.max(left,right));
        int wantHigh=(target&2)==0?0:(Build.VERSION.SDK_INT>=31?right:Math.max(left,right));
        check(f.phone.amplitude()==phone&&actualLow==wantLow&&actualHigh==wantHigh,name+(f.phone.amplitude()==phone&&actualLow==wantLow&&actualHigh==wantHigh?"":" expected="+phone+","+wantLow+","+wantHigh+" actual="+state(f)));
    }
    static void modelCases()throws Exception{
        try(Fixture f=new Fixture(36)){
            check(f.device.getVibratorManager()==f.device.getVibratorManager()&&InputDevice.getDevice(42)==f.device,"MODEL cached InputDevice keeps manager identity, not a new manager per getter");
            check(f.manager.token!=f.low.token&&f.manager.token!=f.high.token&&f.low.token!=f.high.token,"MODEL manager and each motor have independent tokens");
            f.manager.vibrate(stereo(pulse(180,100),pulse(70,100)));f.low.cancel();f.high.cancel();
            check(f.low.amplitude()==180&&f.high.amplitude()==70&&f.manager.ff.wrongCancels==2,"MODEL per-motor cancel cannot cancel a manager-owned FF effect");
            f.high.vibrate(pulse(90,30));f.manager.cancel();
            check(f.low.amplitude()==90&&f.high.amplitude()==90,"MODEL motor mono play replaces the shared device effect; old manager token cannot cancel it");
            f.high.cancel();check(!f.low.active()&&!f.high.active(),"MODEL owner motor cancel stops both FF channels");
            f.manager.vibrate(stereo(pulse(180,5),pulse(70,50)));SystemClock.now+=6;
            check(!f.low.active()&&!f.high.active(),"MODEL AOSP stereo uses first sorted channel timing, not independent asymmetric lifetimes");
            f.manager.vibrate(stereo(pulse(0,50),pulse(70,5)));SystemClock.now+=6;
            check(!f.low.active()&&f.high.amplitude()==70,"MODEL explicit zero low carries the common timing for nonzero high");
            SystemClock.now+=44;check(!f.low.active()&&!f.high.active(),"MODEL common stereo deadline expires naturally");
            VibrationEffect reset=VibrationEffect.createWaveform(new long[]{1,20},new int[]{1,0},-1);
            f.manager.vibrate(stereo(reset,reset));SystemClock.now++;check(!f.low.active()&&!f.high.active(),"MODEL waveform zero step occurs after 1ms, before final expiry");
            f.manager.vibrate(stereo(reset,reset));f.manager.vibrate(stereo(pulse(170,100),pulse(60,100)));SystemClock.now+=21;
            check(f.low.amplitude()==170&&f.high.amplitude()==60,"MODEL fresh same-token play invalidates old reset zero/expiry steps");
            VibratorManager next=new VibratorManager();next.ff=f.manager.ff;next.motors.put(7,new Vibrator());next.motors.put(13,new Vibrator());next.bind();
            f.manager.vibrate(stereo(reset,reset));next.vibrate(stereo(pulse(150,100),pulse(0,100)));f.manager.cancel();SystemClock.now+=21;
            check(f.low.amplitude()==150&&!f.high.active(),"MODEL new-token play also replaces old sequence; old-token cancel is ignored");
            next.cancel();check(!f.low.active()&&!f.high.active(),"MODEL current manager token stops shared effect");
        }
        try(Fixture f=new Fixture(31)){
            f.manager.vibrate(stereo(pulse(200,100),pulse(100,100)));f.manager.failCancelAfter=true;
            try{f.manager.cancel();}catch(IllegalStateException expected){}
            check(!f.low.active()&&!f.high.active(),"MODEL cancel delivered before a Binder reply exception is distinct from undelivered cancel");
        }
        try(Fixture f=new Fixture(36)){
            f.low.ignoreExpiry=f.high.ignoreExpiry=true;f.manager.vibrate(stereo(pulse(200,100),pulse(100,100)));SystemClock.now+=101;
            check(!f.low.active()&&!f.high.active()&&f.manager.ff.stops>0,"MODEL InputReader natural stop still works when only kernel replay expiry is ignored");
            f.manager.ff.deferTimeouts=true;f.manager.vibrate(stereo(pulse(200,100),pulse(100,100)));SystemClock.now+=101;
            check(f.low.active()&&f.high.active(),"MODEL native timeout stall plus ignored kernel replay genuinely leaves hardware running past deadline");
            f.manager.cancel();check(!f.low.active()&&!f.high.active(),"MODEL explicit owner cancel can stop that stalled native sequence");
            f.manager.ff.deferTimeouts=false;f.manager.vibrate(stereo(pulse(200,100),pulse(100,100)));f.low.dropNextCancel=f.high.dropNextCancel=true;SystemClock.now+=101;
            check(f.low.active()&&f.high.active(),"MODEL dropped native stop and ignored kernel replay are distinct injected vendor faults");
            f.manager.cancel();check(f.low.active()&&f.high.active(),"MODEL InputReader/EventHub already stopped: another ordinary cancel cannot repair a dropped native stop");
            VibrationEffect reset=VibrationEffect.createWaveform(new long[]{1,20},new int[]{1,0},-1);f.manager.vibrate(stereo(reset,reset));SystemClock.now+=2;
            check(!f.low.active()&&!f.high.active(),"MODEL reset creates a new FF effect and a new zero step after a dropped stop");
        }
    }
    static void fastOutputCases()throws Exception{
        int rows=0;
        for(int api:new int[]{26,30,31,36})for(int product:new int[]{0,0x05c4,0x09cc})for(int target:new int[]{1,2,3})for(int gap:new int[]{0,1,2,5,20,21,22})try(Fixture f=new Fixture(api)){
            f.device.vendor=product==0?0:0x054c;f.device.product=product;
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setTarget(target);o.setControllerDeviceId(42);
            String row="api="+api+" product="+product+" target="+target+" gap="+gap;
            o.play(0,0,0);o.play(47000,17000,1500);SystemClock.now++;
            o.play(0,0,0);SystemClock.now+=gap;o.play(47000,17000,1500);
            vector(f,target,100,47000,17000,"fast 0/on/0/same-on "+row);
            SystemClock.now+=22;vector(f,target,100,47000,17000,"fast play survives former reset deadline "+row);
            o.play(0,47000,1500);vector(f,target,100,0,47000,"channel swap high only "+row);
            o.play(47000,0,1500);vector(f,target,100,47000,0,"channel swap low only "+row);
            o.close();SystemClock.now+=22;check(f.silent(),"fast close eventually silent "+row);rows++;
        }
        System.out.println("TABLE fast-output rows="+rows+" gaps=0,1,2,5,20,21,22 api=26,30,31,36 products=ordinary,DS4v1,DS4v2");
        for(int product:new int[]{0,0x05c4,0x09cc})try(Fixture f=new Fixture(36)){
            f.device.vendor=product==0?0:0x054c;f.device.product=product;
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setTarget(2);o.setControllerDeviceId(42);
            for(int i=0;i<2000;i++){
                o.play(50000,23000,1500);SystemClock.now+=499;
                vector(f,2,100,50000,23000,"long Output hold product="+product+" renewal="+i);
            }
            SystemClock.now+=1000;vector(f,2,100,50000,23000,"long Output final lease at t=1499 product="+product);
            SystemClock.now++;check(f.silent(),"long Output natural expiry at t=1500 product="+product);o.close();
        }
    }
    static void fastDispatcherCases()throws Exception{
        for(int product:new int[]{0,0x05c4,0x09cc})for(int gap:new int[]{0,1,2,5,20,21,22})try(Fixture f=new Fixture(36)){
            f.device.vendor=product==0?0:0x054c;f.device.product=product;
            GameRumbleDispatcher a=f.actor();a.setTarget(2);f.flush();
            for(int i=0;i<50;i++){
                a.play(52000,12000,100);f.flush();a.stop();f.flush();SystemClock.now+=gap;a.play(52000,12000,100);f.flush();SystemClock.now+=22;f.flush();
                vector(f,2,100,52000,12000,"Dispatcher repeated release/press product="+product+" gap="+gap+" cycle="+i);
            }
            a.stop();f.flush();SystemClock.now+=22;f.flush();check(f.silent(),"Dispatcher stop after stress product="+product+" gap="+gap);
            check(f.worker().getLooper().delayedCount()<=1,"Dispatcher cancels stale expiry callbacks product="+product+" gap="+gap);
        }
        for(int product:new int[]{0,0x05c4,0x09cc})try(Fixture f=new Fixture(36)){
            f.device.vendor=product==0?0:0x054c;f.device.product=product;
            GameRumbleDispatcher a=f.actor();a.setTarget(2);f.flush();
            long start=SystemClock.now;
            a.play(55000,0,100);f.flush();SystemClock.now=start+99;a.play(0,55000,100);f.flush();
            SystemClock.now=start+101;f.flush();vector(f,2,100,0,55000,"expiry renewal and channel swap product="+product);
            SystemClock.now=start+198;f.flush();vector(f,2,100,0,55000,"renewed pulse last millisecond product="+product);
            SystemClock.now=start+199;f.flush();SystemClock.now=start+221;f.flush();check(f.silent(),"renewed pulse expiry plus DS4 reset bound product="+product);
        }
    }
    static void binderCases()throws Exception{
        for(boolean cancel:new boolean[]{false,true})for(int action=0;action<5;action++)try(Fixture f=new Fixture(36)){
            f.device.vendor=0x054c;f.device.product=0x09cc;GameRumbleDispatcher a=f.actor();a.setTarget(2);f.flush();
            CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
            if(cancel){a.play(50000,10000,1500);f.flush();f.manager.cancelEntered=entered;f.manager.cancelRelease=release;a.stop();}
            else{f.manager.entered=entered;f.manager.release=release;a.play(50000,10000,1500);}
            require(entered.await(5,TimeUnit.SECONDS),"manager Binder entered cancel="+cancel+" action="+action);
            long before=System.nanoTime();
            switch(action){
                case 0:a.stop();a.play(40000,0,1500);break;
                case 1:a.setTarget(1);a.play(0,40000,1500);break;
                case 2:a.setIntensity(25);a.play(40000,0,1500);break;
                case 3:a.setControllerDeviceId(-1);a.touchPhone();break;
                case 4:a.close();break;
            }
            check(System.nanoTime()-before<TimeUnit.MILLISECONDS.toNanos(250),"caller stays responsive under manager Binder cancel="+cancel+" action="+action);
            SystemClock.now+=2;release.countDown();f.flush();SystemClock.now+=22;f.flush();
            if(action==0)vector(f,2,100,40000,0,"latest play survives blocked Binder cancel="+cancel);
            if(action==1)vector(f,1,100,0,40000,"new target survives blocked Binder cancel="+cancel);
            if(action==2)vector(f,2,25,40000,0,"new intensity survives blocked Binder cancel="+cancel);
            if(action==3)check(f.phone.active()&&!f.low.active()&&!f.high.active(),"detach plus touch while Binder blocked cancel="+cancel+" "+state(f));
            if(action==4)check(f.silent(),"close while Binder blocked cancel="+cancel+" "+state(f));
        }
        try(Fixture f=new Fixture(36)){
            f.device.vendor=0x054c;f.device.product=0x09cc;GameRumbleDispatcher a=f.actor();a.setTarget(2);f.flush();
            CountDownLatch entered=new CountDownLatch(1);f.manager.entered=entered;f.manager.release=new CountDownLatch(1);a.play(50000,10000,100);
            require(entered.await(5,TimeUnit.SECONDS),"late controller Binder entered");SystemClock.now+=2000;f.manager.release.countDown();f.flush();SystemClock.now+=22;f.flush();
            check(!f.low.active()&&!f.high.active(),"manager Binder completion after deadline cannot leave a fresh full-duration pulse");
            a.play(0,50000,100);f.flush();SystemClock.now+=22;f.flush();vector(f,2,100,0,50000,"fresh controller play recovers after late Binder completion");
        }
    }
    static class BusyPhone extends Vibrator {
        volatile Runnable after;
        @Override public void vibrate(VibrationEffect effect){super.vibrate(effect);if(after!=null)after.run();}
    }
    static void busyDispatcherCases()throws Exception{
        for(int product:new int[]{0,0x05c4,0x09cc}){
            BusyPhone phone=new BusyPhone();try(Fixture f=new Fixture(36,phone)){
                f.device.vendor=product==0?0:0x054c;f.device.product=product;GameRumbleDispatcher a=f.actor();a.setTarget(2);f.flush();
                // Isolate Java expiry from native and kernel fallback. These
                // are explicit injected faults, not normal Android semantics.
                f.manager.ff.deferTimeouts=true;f.low.ignoreExpiry=f.high.ignoreExpiry=true;
                long start=SystemClock.now;a.play(50000,10000,100);f.flush();var touches=new java.util.concurrent.atomic.AtomicInteger();var late=new java.util.concurrent.atomic.AtomicInteger();
                phone.after=()->{
                    if(SystemClock.now>=start+100&&(f.low.amplitude()>1||f.high.amplitude()>1))late.incrementAndGet();
                    SystemClock.now+=20;if(touches.incrementAndGet()<50)a.touchPhone();
                };
                a.touchPhone();f.flush();phone.after=null;
                check(touches.get()==50,"continuous slow Binder touch drain preserves all independent touches product="+product);
                check(late.get()==0,"game lease expires inside continuous drain, before delayed Runnable can run product="+product+" late="+late+" "+state(f));
                f.manager.ff.deferTimeouts=false;SystemClock.now+=2;f.flush();check(!f.low.active()&&!f.high.active(),"DS4 reset finishes when injected native stall ends product="+product);
                check(f.worker().getLooper().maxPending.get()<=1,"continuous touch drain keeps one pending Runnable product="+product);
            }finally{phone.after=null;}
        }
        for(int target:new int[]{1,2,3})try(Fixture f=new Fixture(36)){
            f.device.vendor=0x054c;f.device.product=0x09cc;GameRumbleDispatcher a=f.actor();a.setTarget(target);f.flush();long start=SystemClock.now;
            a.play(50000,10000,100);f.flush();int before=f.phone.plays;
            SystemClock.now=start+101;a.touchPhone();f.flush();
            check(f.phone.active()&&f.phone.plays==before+1,"fresh independent touch survives expiry of game lease target="+target+" "+state(f));
            SystemClock.now+=2;check(!f.low.active()&&!f.high.active(),"expired game stays silent while fresh touch continues target="+target);
        }
    }
    static void lifecycleCases()throws Exception{
        for(int product:new int[]{0,0x05c4,0x09cc})try(Fixture f=new Fixture(36)){
            f.device.vendor=product==0?0:0x054c;f.device.product=product;
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setTarget(2);o.setControllerDeviceId(42);o.play(50000,10000,1500);
            InputDevice changed=new InputDevice();changed.generation=2;changed.vendor=f.device.vendor;changed.product=product;
            VibratorManager next=new VibratorManager();next.ff=f.manager.ff;Vibrator left=new Vibrator(),right=new Vibrator();next.motors.put(5,left);next.motors.put(21,right);
            // Hardware reconfiguration changes valid FF channel IDs. Old Java
            // motor handles cannot restore those old IDs by being called.
            next.ff.motors.clear();next.bind();changed.manager=next;changed.vibrator=f.legacy;InputDevice.devices.put(42,changed);
            o.play(10000,50000,1500);SystemClock.now+=22;
            check(next.plays==1&&next.last!=null&&next.last.effects.keySet().equals(java.util.Set.of(5,21))
                    &&left.amplitude()==amp(10000,100)&&right.amplitude()==amp(50000,100),"same device ID with changed motor IDs uses current snapshot product="+product+" "+next.ff.describe());
            o.close();SystemClock.now+=22;check(!left.active()&&!right.active(),"new motor IDs are cancelled on close product="+product);
        }
        for(boolean virtual:new boolean[]{false,true})try(Fixture f=new Fixture(36)){
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setTarget(2);o.setControllerDeviceId(42);o.play(50000,10000,1500);
            InputDevice changed=new InputDevice();changed.generation=2;changed.virtual=virtual;changed.sources=virtual?InputDevice.SOURCE_GAMEPAD:0x101;
            changed.manager=f.manager;changed.vibrator=f.legacy;InputDevice.devices.put(42,changed);int plays=f.manager.plays;
            o.play(50000,10000,1500);
            check(f.silent()&&f.manager.plays==plays,"current snapshot is "+(virtual?"virtual":"non-gamepad/non-joystick")+"; cached output stops and no new play occurs");o.close();
        }
        for(boolean single:new boolean[]{false,true})try(Fixture f=new Fixture(36)){
            if(single){f.manager.motors.remove(13);f.manager.ff.motors.remove(13);}
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setTarget(2);o.setControllerDeviceId(42);o.play(15000,55000,1500);
            check(f.manager.ff.owner==f.manager.token&&f.manager.ff.owner!=f.low.token,"cancel-fault fixture uses actual manager owner token single="+single);
            f.manager.failCancel=true;int wrong=f.manager.ff.wrongCancels;o.stop();
            boolean zero=f.manager.last.effects.size()==(single?1:2)&&f.manager.last.effects.values().stream().allMatch(e->java.util.Arrays.stream(e.amplitudes).allMatch(a->a==0));
            check(f.silent()&&zero&&f.manager.ff.owner==f.manager.token&&f.manager.ff.wrongCancels==wrong,"undelivered cancel writes complete exact zero through same manager token single="+single+" "+state(f));
            o.play(0,55000,100);check(f.low.amplitude()==(single?amp(55000,100):0)&&(!single||f.manager.last.effects.size()==1),"cancel recovery permits next same vector single="+single);
            f.manager.failCancel=false;o.close();
        }
        for(int api:new int[]{31,36})for(boolean amplitudeControl:new boolean[]{false,true})try(Fixture f=new Fixture(api)){
            f.manager.motors.remove(13);f.manager.ff.motors.remove(13);f.low.amplitudeControl=amplitudeControl;
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setTarget(2);o.setControllerDeviceId(42);
            for(int[] channels:new int[][]{{55000,10000},{0,55000},{55000,0}}){
                o.play(channels[0],channels[1],100);
                check(f.manager.last.effects.size()==1&&f.manager.last.effects.containsKey(7)&&f.low.amplitude()==(amplitudeControl?amp(55000,100):-1)
                        &&!f.phone.active()&&!f.legacy.active(),"single motor manager blends both channels API"+api+" amplitudeControl="+amplitudeControl+" channels="+java.util.Arrays.toString(channels));
            }
            o.play(0,0,100);check(f.silent(),"single motor manager exact stop API"+api+" amplitudeControl="+amplitudeControl);o.close();
        }
        for(int product:new int[]{0,0x05c4,0x09cc})try(Fixture f=new Fixture(36)){
            f.device.vendor=product==0?0:0x054c;f.device.product=product;
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setControllerDeviceId(42);o.setTarget(2);o.play(50000,10000,1500);o.stop();
            InputDevice replacement=new InputDevice();replacement.generation=2;replacement.vendor=f.device.vendor;replacement.product=product;
            VibratorManager next=new VibratorManager();next.ff=f.manager.ff;next.motors.put(7,new Vibrator());next.motors.put(13,new Vibrator());next.bind();
            replacement.manager=next;replacement.vibrator=f.legacy;InputDevice.devices.put(42,replacement);
            o.play(0,50000,1500);SystemClock.now+=22;
            check(!f.low.active()&&f.high.amplitude()==amp(50000,100),"new InputDevice generation resets old waveform, even with different manager token product="+product+" "+state(f));
            o.close();SystemClock.now+=22;check(f.silent(),"generation replacement close product="+product);
        }
        for(int product:new int[]{0,0x05c4,0x09cc})try(Fixture f=new Fixture(36)){
            f.device.vendor=product==0?0:0x054c;f.device.product=product;
            GameRumbleOutput o=new GameRumbleOutput(f.context);o.setTarget(2);o.setControllerDeviceId(42);o.play(45000,12000,1500);
            int oldPlays=f.manager.plays;InputDevice changed=new InputDevice();changed.generation=2;changed.vendor=f.device.vendor;changed.product=product;
            VibratorManager next=new VibratorManager();next.ff=f.manager.ff;Vibrator left=new Vibrator(),right=new Vibrator();left.amplitudeControl=right.amplitudeControl=false;
            next.motors.put(7,left);next.motors.put(13,right);next.bind();changed.manager=next;changed.vibrator=f.legacy;InputDevice.devices.put(42,changed);
            o.play(0,45000,1500);SystemClock.now+=22;
            check(next.plays==1&&f.manager.plays<=oldPlays+(product==0?0:1)&&left.amplitude()==0&&right.amplitude()==-1,"active same-ID generation change refreshes manager and motor capabilities product="+product+" "+state(f));
            InputDevice.devices.remove(42);o.play(45000,12000,1500);SystemClock.now+=22;
            check(!left.active()&&!right.active(),"missing selected device stops cached output product="+product+" "+state(f));
            InputDevice.devices.put(42,changed);o.play(45000,0,1500);SystemClock.now+=22;
            check(left.amplitude()==-1&&!right.active(),"same-ID reconnect accepts a fresh play product="+product+" "+state(f));o.close();
        }
        for(int target=0;target<=3;target++)for(int intensity:new int[]{0,1,25,100})try(Fixture f=new Fixture(36)){
            GameRumbleSession s=f.session();s.setTarget(target);s.setIntensity(intensity);f.flush();long start=SystemClock.now;
            packet(s,1,50000,18000,1500,start);f.flush();int phone=f.phone.plays,controller=f.manager.plays;
            s.touchHaptic();f.flush();
            boolean phoneGame=(target&1)!=0&&intensity>0;
            check(phoneGame?f.phone.plays==phone:f.phone.plays==phone+1,"touch priority target="+target+" intensity="+intensity);
            check(f.manager.plays==controller,"touch keeps controller effect target="+target+" intensity="+intensity);
            s.setPaused(true);f.flush();SystemClock.now+=22;f.flush();check(f.silent(),"pause with game/touch target="+target+" intensity="+intensity);
            s.setPaused(false);f.flush();s.updateInput(null,false,-1,true);f.flush();SystemClock.now+=22;f.flush();check(f.silent(),"detach target="+target+" intensity="+intensity);
        }
    }
    static void longSessionCases()throws Exception{
        for(int api:new int[]{26,31,36})try(Fixture f=new Fixture(api)){
            GameRumbleSession s=f.session();f.flush();long start=SystemClock.now;int seq=1;
            for(int i=0;i<600;i++){
                long now=start+i*500L;packet(s,seq++,50000,21000,1500,now);f.flush();
                SystemClock.now=now+499;f.flush();vector(f,3,100,50000,21000,"Session long hold API"+api+" heartbeat="+i);
            }
            SystemClock.now+=1000;f.flush();vector(f,3,100,50000,21000,"Session final heartbeat t=1499 API"+api);
            SystemClock.now++;f.flush();check(f.silent(),"Session output expires without RX tick after final heartbeat API"+api);
            check(s.getReceivedCommandCount()==600,"Session counts actual renewals API"+api);
        }
        for(int duration:new int[]{2,20,100,249,499,500,501,600,650,699,700,701,1000,1500})try(Fixture f=new Fixture(36)){
            GameRumbleSession s=f.session();f.flush();long start=SystemClock.now,renew=start+Math.min(499,duration-1),probe=start+duration;
            packet(s,1,44000,11000,duration,start);f.flush();packet(s,2,44000,11000,duration,renew);f.flush();
            // A healthy receive loop may take 200ms after the last datagram.
            // Sample hardware at the old expiry, before that next timeout if
            // it has not arrived. This exposes 500..699ms dedup gaps.
            for(long rx=renew+200;rx<=probe;rx+=200){tick(s,rx);f.flush();}
            SystemClock.now=probe;f.flush();vector(f,3,100,44000,11000,"Session lease-boundary renewal duration="+duration+" renewed-at="+(renew-start));
            tick(s,renew+duration);f.flush();check(f.silent(),"Session renewed absolute deadline duration="+duration);
        }
        // Different sources need independent deadlines. The independently
        // calculated observable vector must lose the stronger expired source
        // while a weaker source remains active.
        try(Fixture f=new Fixture(36)){
            GameRumbleSession s=f.session();f.flush();long now=SystemClock.now;
            peerPacket(s,1000,40000,1,1,60000,0,100,now);f.flush();
            peerPacket(s,2000,40001,2,1,10000,50000,1500,now);f.flush();
            tick(s,now+101);f.flush();vector(f,3,100,10000,50000,"short strong source expires while long weak source remains");
            tick(s,now+1500);f.flush();check(f.silent(),"all mixed source leases expire");
        }
    }
    static void peerPacket(GameRumbleSession s,int pid,int port,int source,int seq,int low,int high,int duration,long now)throws Exception{
        SystemClock.now=now;ByteBuffer b=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(GameRumbleProtocol.MAGIC).putShort((short)1).put((byte)2).put((byte)0).putLong(123).putInt(pid).putInt(seq).putShort((short)low).putShort((short)high).putShort((short)duration).putShort((short)source);
        var value=GameRumbleProtocol.decode(b.array(),32,123);require(value!=null,"valid peer fixture");invoke(s,"acceptPacketLocked",new Class<?>[]{GameRumbleProtocol.Packet.class,int.class,long.class},value,port,now);tick(s,now);
    }
    static void randomCases(long seed)throws Exception{
        // Oracle keeps only the requested vector and absolute deadline. It
        // knows nothing about Output handles, tokens, dedup, worker revisions
        // or model waveform implementation. Every command drains, so the
        // random sequence checks state semantics; gates separately test races.
        for(int api:new int[]{26,31,36})try(Fixture f=new Fixture(api)){
            java.util.Random r=new java.util.Random(seed+api);GameRumbleDispatcher a=f.actor();f.flush();int target=3,intensity=100,device=42,low=0,high=0;long deadline=0;boolean touch=false;long touchUntil=0;
            for(int i=0;i<3000;i++){
                int op=r.nextInt(8);String desc;
                switch(op){
                    case 0:case 1:low=r.nextBoolean()?r.nextInt(65535)+1:0;high=r.nextBoolean()?r.nextInt(65535)+1:0;int duration=r.nextInt(1500)+1;a.play(low,high,duration);deadline=(low|high)==0?0:SystemClock.now+duration;touch=false;desc="play "+low+","+high+","+duration;break;
                    case 2:a.stop();low=high=0;deadline=0;touch=false;desc="stop";break;
                    case 3:int nextTarget=r.nextInt(4);a.setTarget(nextTarget);if(nextTarget!=target||nextTarget==0){low=high=0;deadline=0;touch=false;}target=nextTarget;desc="target "+target;break;
                    case 4:int nextIntensity=r.nextInt(101);a.setIntensity(nextIntensity);if(nextIntensity!=intensity||nextIntensity==0){low=high=0;deadline=0;touch=false;}intensity=nextIntensity;desc="intensity "+intensity;break;
                    case 5:int nextDevice=r.nextBoolean()?42:-1;a.setControllerDeviceId(nextDevice);if(device!=nextDevice){low=high=0;deadline=0;touch=false;}device=nextDevice;desc="device "+device;break;
                    case 6:a.touchPhone();if(!((target&1)!=0&&intensity>0&&(low|high)!=0&&deadline>SystemClock.now)){touch=true;touchUntil=SystemClock.now+50;}desc="touch";break;
                    default:SystemClock.now+=r.nextInt(1600);desc="advance";break;
                }
                f.flush();if(deadline!=0&&SystemClock.now>=deadline){low=high=0;deadline=0;touch=false;}
                int left=amp(low,intensity),right=amp(high,intensity);int phone=(target&1)!=0&&deadline>SystemClock.now?Math.max(left,right):0;
                if(touch&&SystemClock.now<touchUntil)phone=-1;
                int expectedLow=device<0||(target&2)==0||deadline<=SystemClock.now?0:(api>=31?left:Math.max(left,right));
                int expectedHigh=device<0||(target&2)==0||deadline<=SystemClock.now?0:(api>=31?right:Math.max(left,right));
                int actualLow=api>=31?f.low.amplitude():f.legacy.amplitude(),actualHigh=api>=31?f.high.amplitude():f.legacy.amplitude();
                boolean ok=f.phone.amplitude()==phone&&actualLow==expectedLow&&actualHigh==expectedHigh;
                check(ok,"random seed="+seed+" api="+api+" step="+i+" op="+desc+(ok?"":" expected="+phone+","+expectedLow+","+expectedHigh+" actual="+state(f)));
                if(!ok)break;
            }
        }
    }
    public static void main(String[]args)throws Exception{
        String selected=args.length==0?"all":args[0];long seed=args.length>1?Long.parseLong(args[1]):0x434d4f44L;verbose=args.length>2&&Boolean.parseBoolean(args[2]);
        java.util.Map<String,Case> suites=new java.util.LinkedHashMap<>();
        suites.put("baseline-engine",RumbleRegression::engineCases);suites.put("baseline-dispatcher",RumbleRegression::dispatcherCases);suites.put("baseline-session",RumbleRegression::sessionCases);
        suites.put("model",RumbleRegression::modelCases);suites.put("fast-output",RumbleRegression::fastOutputCases);suites.put("fast-dispatcher",RumbleRegression::fastDispatcherCases);
        suites.put("binder",RumbleRegression::binderCases);suites.put("lifecycle",RumbleRegression::lifecycleCases);suites.put("long-session",RumbleRegression::longSessionCases);suites.put("random",()->randomCases(seed));
        suites.put("busy-dispatcher",RumbleRegression::busyDispatcherCases);
        suites.put("routing",RumbleRegression::routingCases);
        if(!selected.equals("all")&&!suites.containsKey(selected))throw new IllegalArgumentException("unknown suite "+selected);
        for(var entry:suites.entrySet())if(selected.equals("all")||selected.equals(entry.getKey()))suite(entry.getKey(),entry.getValue());
        check(Probe.failures.isEmpty(),"all actor Binder calls outside Session/actor monitors and on worker: "+Probe.failures);
        System.out.println("RESULT checks="+checks+" failures="+failures+" seed="+seed+" suite="+selected);
        System.out.println("Actual Output/Dispatcher/Session/Protocol/Mixer/GamepadState; Android models only, no JNI/device/firmware claims");
        if(failures>0)System.exit(1);
    }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--work-dir", type=Path)
    parser.add_argument("--android-jar", type=Path, help="Also compile against a real Android SDK android.jar")
    parser.add_argument("--production-dir", type=Path, help="Optional flat directory containing the six Java sources (e.g. a baseline snapshot)")
    parser.add_argument("--suite", default="all", choices=("all", "baseline-engine", "baseline-dispatcher", "baseline-session", "model", "fast-output", "fast-dispatcher", "binder", "lifecycle", "long-session", "random", "busy-dispatcher", "routing"))
    parser.add_argument("--seed", type=lambda value: int(value, 0), default=0x434D4F44)
    parser.add_argument("--verbose", action="store_true", help="Print every passing assertion, including stress iterations")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    candidates = [args.java_home, Path(os.environ["JAVA_HOME"]) if "JAVA_HOME" in os.environ else None,
                  root.parent / "sdkkkk/jdk-17.0.2", root / "jdk-17.0.2"]
    suffix = ".exe" if os.name == "nt" else ""
    java_home = next((p for p in candidates if p and (p / "bin" / ("javac" + suffix)).is_file()), None)
    javac = str(java_home / "bin" / ("javac" + suffix)) if java_home else shutil.which("javac")
    java = str(java_home / "bin" / ("java" + suffix)) if java_home else shutil.which("java")
    if not javac or not java:
        parser.error("JDK 17 is required; pass --java-home")
    default = Path("C:/Temp/opencode") if os.name == "nt" else Path(tempfile.gettempdir())
    work = (args.work_dir or default / "cmod-rumble-output-regression").resolve()
    source_dir, classes = work / "src", work / "classes"
    classes.mkdir(parents=True, exist_ok=True)
    files = []
    for relative, source in {**STUBS, "RumbleRegression.java": REGRESSION}.items():
        path = source_dir / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source, encoding="utf-8")
        files.append(path)
    production = args.production_dir.resolve() if args.production_dir else root / "app/src/main/java/com/winlator/cmod/inputcontrols"
    originals = [production / (name + ".java") for name in (
        "GameRumbleOutput", "GameRumbleDispatcher", "GameRumbleSession",
        "GameRumbleProtocol", "GameRumbleMixer", "GamepadState")]
    manifest, snapshots = {}, []
    # Compile the exact bytes that are hashed. Other sessions may update the
    # shared production sources while this independent host run is executing.
    for original in originals:
        content = original.read_bytes()
        snapshot = work / "production-src" / original.name
        snapshot.parent.mkdir(parents=True, exist_ok=True)
        snapshot.write_bytes(content)
        snapshots.append(snapshot)
        manifest[str(original)] = hashlib.sha256(content).hexdigest()
    (work / "sources.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    (work / "aosp-contract.json").write_text(json.dumps(AOSP_CONTRACT, indent=2) + "\n", encoding="utf-8")
    if args.android_jar:
        android_classes = work / "android-classes"
        android_classes.mkdir(parents=True, exist_ok=True)
        support = [source_dir / p for p in STUBS if p.startswith("com/")]
        sdk_result = subprocess.run([javac, "-encoding", "UTF-8", "--release", "17", "-proc:none", "-classpath", str(args.android_jar.resolve()),
                                     "-d", str(android_classes), *map(str, support + snapshots)], capture_output=True, text=True, encoding="utf-8", errors="replace")
        (work / "android-compile.log").write_text(sdk_result.stdout + sdk_result.stderr, encoding="utf-8")
        if sdk_result.returncode:
            print(sdk_result.stdout + sdk_result.stderr)
            raise SystemExit(sdk_result.returncode)
        print(f"PASS: actual production sources compile against {args.android_jar}")
    compile_result = subprocess.run([javac, "-encoding", "UTF-8", "--release", "17", "-proc:none", "-d", str(classes),
                                     *map(str, files + snapshots)], capture_output=True, text=True, encoding="utf-8", errors="replace")
    (work / "compile.log").write_text(compile_result.stdout + compile_result.stderr, encoding="utf-8")
    if compile_result.returncode:
        print(compile_result.stdout + compile_result.stderr)
        raise SystemExit(compile_result.returncode)
    result = subprocess.run([java, "-cp", str(classes), "RumbleRegression", args.suite, str(args.seed), str(args.verbose).lower()], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)
    (work / "run.log").write_text(result.stdout + result.stderr, encoding="utf-8")
    result_line = next((line for line in result.stdout.splitlines() if line.startswith("RESULT ")), None)
    summary = {"suite": args.suite, "seed": args.seed, "exit_code": result.returncode,
               "result": result_line, "failure_lines": [line for line in result.stdout.splitlines() if line.startswith("FAIL ")],
               "limits": "Host Android API/FF model; no real Binder/kernel/Bluetooth/physical motor evidence",
               "production_hashes": manifest}
    (work / "result.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(result.stdout + result.stderr, end="")
    print(f"Harness: {Path(__file__).resolve()}\nLogs and source hashes: {work}")
    raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
