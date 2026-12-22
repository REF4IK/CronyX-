package com.winlator.cmod

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Process
import android.util.Log
import com.winlator.cmod.ui.UiStrings
import com.winlator.cmod.utils.NetworkMonitor
import org.bouncycastle.jce.provider.BouncyCastleProvider
import timber.log.Timber
import java.security.Security
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import android.os.Build.VERSION.SDK_INT
import java.io.File
import java.io.FileInputStream
import com.tencent.mmkv.MMKV

class PluviaApp : Application(), ImageLoaderFactory {
    override fun newImageLoader(): ImageLoader {
        // :steamcore has no UI/image pipeline; never build the main-process network loader there.
        if (isNativeCoreProcess()) return ImageLoader.Builder(this).build()
        val cacheDir = File(filesDir, "steam_image_cache")
        if (!cacheDir.exists()) cacheDir.mkdirs()

        return ImageLoader.Builder(this)
            .okHttpClient {
                com.winlator.cmod.core.DohOkHttp.get().newBuilder()
                    .cache(okhttp3.Cache(cacheDir, 512L * 1024 * 1024))
                    .addNetworkInterceptor { chain ->
                        val response = chain.proceed(chain.request())
                        val cacheControl = response.header("Cache-Control")
                        if (cacheControl != null && (cacheControl.contains("no-store") || cacheControl.contains("no-cache") || cacheControl.contains("max-age=0"))) {
                            response.newBuilder()
                                .removeHeader("Cache-Control")
                                .removeHeader("Pragma")
                                .header("Cache-Control", "public, max-age=604800, stale-while-revalidate=2592000")
                                .build()
                        } else if (cacheControl == null) {
                            response.newBuilder()
                                .header("Cache-Control", "public, max-age=604800, stale-while-revalidate=2592000")
                                .build()
                        } else {
                            response
                        }
                    }
                    .build()
            }
            .components {
                if (SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .crossfade(true)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // The dedicated native core must not initialize account, network or UI singletons.
        if (isNativeCoreProcess()) return
        com.winlator.cmod.core.LaunchReportManager.initialize(this)

        MMKV.initialize(this)
        MMKV.defaultMMKV(MMKV.MULTI_PROCESS_MODE, null)

        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())

        UiStrings.install(this)
        if (Timber.forest().isEmpty()) {
            Timber.plant(Timber.DebugTree())
        }

        NetworkMonitor.init(this)

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

            override fun onActivityStarted(activity: Activity) = Unit

            override fun onActivityResumed(activity: Activity) {
                currentForegroundActivity = activity
            }

            override fun onActivityPaused(activity: Activity) {
                if (currentForegroundActivity === activity) {
                    currentForegroundActivity = null
                }
            }

            override fun onActivityStopped(activity: Activity) = Unit

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) {
                if (currentForegroundActivity === activity) {
                    currentForegroundActivity = null
                }
            }
        })

        val androidCrashHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            com.winlator.cmod.core.LaunchReportManager.recordCrash(thread, throwable)
            Log.e("PluviaApp", "CRASH in thread ${thread.name}", throwable)
            if (androidCrashHandler != null) {
                androidCrashHandler.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun isNativeCoreProcess(): Boolean {
        val processName = if (SDK_INT >= 28) {
            Application.getProcessName()
        } else {
            val manager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            manager?.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName
                ?: runCatching {
                    FileInputStream("/proc/self/cmdline").use { input ->
                        val bytes = ByteArray(256)
                        val count = input.read(bytes)
                        if (count <= 0) "" else {
                            val end = (0 until count).firstOrNull { bytes[it] == 0.toByte() } ?: count
                            String(bytes, 0, end, Charsets.UTF_8)
                        }
                    }
                }.getOrDefault("")
        }
        // :steamclient hosts SteamClientCoreService (native adapter path);
        // it must skip MMKV/UI/account init exactly like :steamcore —
        // opening DefaultMMKV here crashes (mode mismatch vs main process).
        return processName == "$packageName:steamcore" ||
            processName == "$packageName:steamclient"
    }

    companion object {
        lateinit var instance: PluviaApp
            private set

        @Volatile
        var currentForegroundActivity: Activity? = null
            private set
    }
}
