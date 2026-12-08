package com.winlator.cmod.steam

import android.content.Context
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.winlator.cmod.R
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.SaveFileTransaction
import com.winlator.cmod.ui.theme.WinZTheme
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import android.os.FileObserver
import androidx.lifecycle.LifecycleEventObserver
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.WeakHashMap

/** Bridge to the bundled Valve client's AutoCloud, never a second CM connection. */
object SteamCloud {
    private val watchers = Collections.synchronizedMap(WeakHashMap<ComponentActivity, Job>())
    internal data class Report(val id: Int, val phase: String, val state: Int, val transfers: Int) {
        val synchronized get() = state == 2
    }
    internal fun parse(text: String): Report? = runCatching {
        val fields = text.lineSequence().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        Report(fields.getValue("appid").toInt().also { require(it > 0) }, fields.getValue("phase").also { require(it in listOf("launch", "exit")) },
            fields.getValue("state").toInt(), fields.getValue("transfers").toInt().also { require(it >= 0) })
    }.getOrNull()
    private fun drive(shortcut: Shortcut) = File(shortcut.container.rootDir, ".wine/drive_c")
    private fun cached(context: Context, id: Int, shortcut: Shortcut): File {
        val user = SteamCredentials.load(context)?.optLong("id") ?: 0L
        return File(context.filesDir, "steam-cloud/$user/${shortcut.container.id}-$id.txt")
    }
    fun begin(context: Context, shortcut: Shortcut) {
        val root = drive(shortcut)
        val activity = context as? ComponentActivity ?: return
        val id = shortcut.getExtra("steamAppId").toIntOrNull()?.takeIf { it > 0 } ?: return
        listOf("ludashi-steam-cloud-status.txt", "ludashi-steam-cloud-conflict.txt", "ludashi-steam-cloud-conflict-answer.txt", "ludashi-steam-shutdown-complete.txt", "ludashi-steam-launcher-ready.txt", "ludashi-launcher.shutdown")
            .forEach { File(root, it).delete() }
        val destination = cached(context, id, shortcut)
        activity.runOnUiThread {
            watchers.remove(activity)?.cancel()
            val job = activity.lifecycleScope.launch {
                val events = Channel<Unit>(Channel.CONFLATED)
                @Suppress("DEPRECATION")
                val watcher = object : FileObserver(root.path, CLOSE_WRITE or MOVED_TO) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path == "ludashi-steam-cloud-status.txt" || path == "ludashi-steam-cloud-conflict.txt") events.trySend(Unit)
                    }
                }
                val resumed = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) events.trySend(Unit) }
                watcher.startWatching()
                activity.lifecycle.addObserver(resumed)
                events.trySend(Unit)
                var previous = ""
                var persisted = ""
                var promptOpen = false
                try { for (ignored in events) {
                    val (reportText, conflict) = withContext(Dispatchers.IO) {
                        val text = runCatching { File(root, "ludashi-steam-cloud-status.txt").readText() }.getOrDefault("")
                        if (text != persisted && parse(text)?.id == id) runCatching {
                            destination.parentFile?.mkdirs()
                            destination.writeText(text)
                        }.onFailure { android.util.Log.w("SteamCloud", "Cannot cache sync result", it) }
                        text to runCatching { File(root, "ludashi-steam-cloud-conflict.txt").readLines().contains("appid=$id") }.getOrDefault(false)
                    }
                    persisted = reportText
                    if (!conflict) promptOpen = false
                    if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        if (conflict && !promptOpen) {
                            promptOpen = true
                            panel(activity, "steam-cloud-conflict") { close ->
                                fun answer(choice: String) {
                                    activity.lifecycleScope.launch {
                                        val result = withContext(Dispatchers.IO) { runCatching {
                                            val temp = File(root, "ludashi-steam-cloud-conflict-answer.tmp")
                                            temp.writeText(choice)
                                            check(temp.renameTo(File(root, "ludashi-steam-cloud-conflict-answer.txt")))
                                        } }
                                        result.onSuccess { close() }.onFailure { android.widget.Toast.makeText(activity, uiStr(R.string.steam_cloud_pending), android.widget.Toast.LENGTH_LONG).show() }
                                    }
                                }
                                AlertDialog(onDismissRequest = { answer("cancel") }, title = { Text(uiStr(R.string.steam_cloud_conflict)) },
                                    text = { Text(uiStr(R.string.steam_cloud_conflict_help)) },
                                    confirmButton = { TextButton(onClick = { answer("cloud") }) { Text(uiStr(R.string.steam_cloud_use_remote)) } },
                                    dismissButton = { TextButton(onClick = { answer("local") }) { Text(uiStr(R.string.steam_cloud_keep_local)) } })
                            }
                        }
                        if (reportText != previous && parse(reportText)?.let { it.id == id && it.phase == "launch" && it.state !in listOf(0, 2, 3, 5, 7) } == true) {
                            panel(activity, "steam-cloud-error") { close ->
                                val leave = { close(); (activity as? com.winlator.cmod.XServerDisplayActivity)?.exitSteamLaunchFailure(); Unit }
                                AlertDialog(onDismissRequest = leave, title = { Text(uiStr(R.string.steam_cloud_saves)) },
                                    text = { Text(uiStr(R.string.steam_cloud_failed)) }, confirmButton = { TextButton(onClick = leave) { Text(uiStr(R.string.ui_back)) } })
                            }
                        }
                        previous = reportText
                    }
                } } finally {
                    watcher.stopWatching()
                    activity.lifecycle.removeObserver(resumed)
                    events.close()
                    synchronized(watchers) { if (watchers[activity] === coroutineContext[Job]) watchers.remove(activity) }
                }
            }
            watchers[activity] = job
        }
    }
    /** Called on a worker BEFORE Wine/network/audio are torn down. Bound all waits. */
    @JvmStatic fun awaitShutdown(context: Context, shortcut: Shortcut?): SteamCloudShutdown.Result {
        if (shortcut == null || shortcut.getExtra("steamLaunchMode") != "RealSteam") return SteamCloudShutdown.skipped()
        val id = shortcut.getExtra("steamAppId").toIntOrNull()?.takeIf { it > 0 } ?: return SteamCloudShutdown.skipped()
        if (!File(drive(shortcut), "ludashi-steam-launcher-ready.txt").isFile) return SteamCloudShutdown.skipped()
        val result = SteamCloudShutdown.await(drive(shortcut), id, 75000)
        if (result.report.isNotBlank()) runCatching {
            val target = cached(context, id, shortcut)
            target.parentFile?.mkdirs()
            val tmp = Files.createTempFile(target.parentFile!!.toPath(), ".cloud-result-", ".tmp").toFile()
            try {
                tmp.writeText(result.report)
                SaveFileTransaction.publish(tmp, target)
            } finally { tmp.delete() }
        }.onFailure { android.util.Log.w("SteamCloud", "Cannot cache guest shutdown outcome", it) }
        result.failure?.let { android.util.Log.w("SteamCloud", "Guest shutdown was not confirmed", it) }
        return result
    }

    /** Shown after Wine cleanup, before returning to the library. No competing sync is started. */
    @JvmStatic fun showExitOutcome(activity: ComponentActivity, result: SteamCloudShutdown.Result, backupError: String?, complete: Runnable) {
        if ((!result.needsAttention() && backupError.isNullOrBlank()) || activity.isDestroyed || activity.isFinishing) { complete.run(); return }
        val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
        panel(activity, "steam-cloud-exit-result") { close ->
            val leave = { if (delivered.compareAndSet(false, true)) { close(); complete.run() }; Unit }
            AlertDialog(onDismissRequest = leave, title = { Text(uiStr(if (result.needsAttention()) R.string.steam_cloud_exit_title else R.string.ui_backup)) },
                text = { Column {
                    if (result.needsAttention()) Text(uiStr(if (result.state == SteamCloudShutdown.State.TIMED_OUT) R.string.steam_cloud_exit_timeout else R.string.steam_cloud_exit_unconfirmed))
                    if (!backupError.isNullOrBlank()) Text(uiStr(R.string.steam_cloud_auto_backup_failed, backupError))
                } },
                confirmButton = { TextButton(onClick = leave) { Text(uiStr(R.string.steam_cloud_exit_continue)) } })
        }
    }
    private fun panel(activity: ComponentActivity, tag: String, content: @Composable (() -> Unit) -> Unit) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        if (root.findViewWithTag<android.view.View>(tag) != null) return
        val view = ComposeView(activity).apply { this.tag = tag; setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed) }
        val close = { view.disposeComposition(); root.removeView(view) }
        view.setContent { WinZTheme { content(close) } }
        root.addView(view)
    }
}
