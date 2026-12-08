package com.winlator.cmod.steam

import android.content.Context
import com.winlator.cmod.R
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.ui.theme.WinZTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Event-driven notifications; no network or timers query achievement state while a game runs. */
object SteamAchievements {
    private var watcher: AchievementWatcher? = null
    private var overlay: ComposeView? = null
    private var job: Job? = null
    @Volatile private var account = 0L
    @Volatile private var activeAppId = 0
    private var definitions: Map<String, SteamUserData.Achievement> = emptyMap()
    private var events = Channel<String>(16, BufferOverflow.DROP_OLDEST)
    private val syncing = AtomicBoolean(false)
    val syncRevision = mutableIntStateOf(0)
    private val syncAttempts = ConcurrentHashMap<Long, Long>()
    private val syncErrors = ConcurrentHashMap<String, String>()
    private val lastSyncedApp = ConcurrentHashMap<Long, Int>()
    @Volatile private var syncingAccount = 0L
    @Volatile private var syncingApp = 0
    private fun pendingKey(user: Long) = "achievement-pending-$user"
    private fun statsKey(user: Long) = "achievement-stat-pending-$user"
    private fun warningKey(user: Long, id: Int) = "achievement-source-warning-$user-$id"
    private fun syncChanged() { android.os.Handler(android.os.Looper.getMainLooper()).post { syncRevision.intValue++ } }
    internal fun needsWatcher(notifications: Boolean, upload: Boolean) = notifications || upload
    fun enabled(context: Context) = context.getSharedPreferences("steam-settings", 0).getBoolean("achievement-notifications", true)
    internal fun stats(schema: JSONObject, depth: Int = 0): JSONObject? = SteamUserData.statsSchema(schema, depth)
    /** Called before installing GSE: merge earned states and supply the schema SetAchievement needs. */
    fun seed(context: Context, shortcut: Shortcut, game: File) {
        val id = shortcut.getExtra("steamAppId").toIntOrNull()?.takeIf { it > 0 } ?: return
        val json = SteamUserData.achievementData(context, id) ?: return
        val list = SteamUserData.parseAchievements(json, id)
        val file = AchievementWatcher.gseAchievementsFile(shortcut.container.rootDir, id)
        val user = SteamUserData.accountId(context)
        val trusted = bindStore(context, file.parentFile!!, user, id)
        if (trusted && syncEnabled(context)) {
            val merged = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
            val before = earned(merged)
            mergeEarned(merged, list)
            atomic(file, merged.toString())
            // Steam-owned achievements are a baseline, not offline unlocks to upload again.
            // Keep any already queued local result intact; only add the freshly seeded keys.
            val seeded = earned(merged) - before
            val marker = File(file.parentFile, "winlator-account.json")
            val identity = runCatching { JSONObject(marker.readText()) }.getOrDefault(JSONObject())
            if (!identity.has("foreignAccounts")) {
                val excluded = identity.optJSONArray("excludedAchievements")?.let { array ->
                    (0 until array.length()).map { array.optString(it) }.toMutableSet()
                } ?: mutableSetOf()
                excluded.addAll(seeded)
                val baseline = identity.optJSONObject("baselineStats") ?: JSONObject()
                for (stat in SteamUserData.numericStats(json)) {
                    if (!safeStatName(stat.name)) continue
                    val name = stat.name.lowercase(Locale.ROOT)
                    if (!baseline.has(name)) {
                        val target = File(file.parentFile, "stats/$name")
                        if (!target.exists()) SteamUserData.atomic(target, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(stat.bits).array())
                        baseline.put(name, stat.bits)
                    }
                }
                atomic(marker, identity.put("excludedAchievements", JSONArray(excluded)).put("baselineStats", baseline).toString())
            }
        }
        val schema = stats(json.optJSONObject("schema") ?: JSONObject()) ?: return
        val entries = JSONArray()
        for (block in schema.keys()) {
            val bits = schema.optJSONObject(block)?.optJSONObject("bits") ?: continue
            for (bit in bits.keys()) bits.optJSONObject(bit)?.let { e ->
                val display = e.optJSONObject("display") ?: JSONObject()
                fun text(key: String): String = display.optJSONObject(key)?.optString("english") ?: display.optString(key)
                entries.put(JSONObject().put("name", e.optString("name")).put("displayName", text("name")).put("description", text("desc")).put("hidden", display.optString("hidden") == "1"))
            }
        }
        SteamGoldberg.settingsDirectories(game).forEach { settings ->
            settings.mkdirs()
            atomic(File(settings, "achievements.json"), entries.toString())
            if (trusted && syncEnabled(context)) {
                val statsFile = File(settings, "stats.json")
                if (!statsFile.exists()) {
                    val numeric = SteamUserData.numericStats(json).filter { safeStatName(it.name) }
                    val definitions = JSONArray()
                    for (stat in numeric) definitions.put(JSONObject()
                        .put("id", stat.id.toString()).put("default", if (stat.type == 1) stat.bits.toString() else Float.fromBits(stat.bits).toString())
                        .put("global", "0").put("name", stat.name).put("type", if (stat.type == 1) "int" else "float"))
                    if (definitions.length() > 0) atomic(statsFile, definitions.toString())
                }
            }
        }
    }
    internal fun mergeEarned(local: JSONObject, real: List<SteamUserData.Achievement>) {
        real.filter { it.unlocked }.forEach { a -> if (local.optJSONObject(a.key)?.let { it.optBoolean("earned") || it.optInt("earned") == 1 } != true)
            local.put(a.key, JSONObject().put("earned", true).put("earned_time", a.unlockedAt)) }
    }
    private fun atomic(file: File, text: String) { if (file.isFile && file.readText() == text) return; SteamUserData.atomic(file, text) }
    fun begin(context: Context, shortcut: Shortcut) {
        stop()
        val id = shortcut.getExtra("steamAppId").toInt()
        account = SteamUserData.accountId(context)
        activeAppId = id
        val cached = SteamUserData.achievementData(context, id)
        definitions = cached?.let { SteamUserData.parseAchievements(it, id).associateBy { a -> a.key } }.orEmpty()
        // Hidden metadata stays concealed in the library, but the earned toast reveals its real name.
        val names = mutableMapOf<String, String>()
        cached?.optJSONObject("schema")?.let { raw -> stats(raw) }?.let { schema ->
            for (block in schema.keys()) schema.optJSONObject(block)?.optJSONObject("bits")?.let { bits ->
                for (bit in bits.keys()) bits.optJSONObject(bit)?.let { entry ->
                    val display = entry.optJSONObject("display")
                    val title = SteamUserData.localized(display?.opt("name"))
                    if (title.isNotBlank()) names[entry.optString("name")] = title
                }
            }
        }
        definitions = definitions.mapValues { (key, value) -> value.copy(title = names[key] ?: value.title) }
        if (shortcut.getExtra("steamLaunchMode") == "Goldberg") {
            seed(context, shortcut, SteamGames.directory(context, id))
            if (needsWatcher(enabled(context), context.getSharedPreferences("steam-settings", 0).getBoolean("achievement-sync", false)))
                watcher = AchievementWatcher().apply { start(context, id, shortcut.container.rootDir, account) }
        }
        if (!enabled(context)) return
        val activity = context as? ComponentActivity ?: return
        activity.runOnUiThread {
            val root = activity.findViewById<FrameLayout>(android.R.id.content)
            job = activity.lifecycleScope.launch {
                for (message in events) {
                    val view = ComposeView(activity)
                    overlay = view
                    view.setContent { WinZTheme {
                        Surface(tonalElevation = 8.dp, shape = MaterialTheme.shapes.large, modifier = Modifier.padding(12.dp)) {
                            Text("🏆 $message", Modifier.padding(14.dp), style = MaterialTheme.typography.titleSmall)
                        }
                    } }
                    root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
                    try { delay(4000) } finally {
                        view.disposeComposition(); (view.parent as? ViewGroup)?.removeView(view)
                        if (overlay === view) overlay = null
                    }
                }
            }
        }
    }
    fun surfaceUnlockPill(context: Context, id: Int, api: String): String {
        val title = definitions[api]?.title?.takeUnless { it == "Hidden achievement" } ?: api
        if (api.isNotBlank() && enabled(context)) events.trySend(title)
        return title
    }
    @Synchronized fun queueUnlock(context: Context, id: Int, api: String) {
        if (account <= 0 || id != activeAppId || api.isBlank() || SteamUserData.accountId(context) != account || !syncEnabled(context)) return
        val prefs = context.getSharedPreferences("steam-settings", 0)
        val key = pendingKey(account)
        check(prefs.edit().putStringSet(key, prefs.getStringSet(key, emptySet()).orEmpty().toSet() + "$id:$api").commit()) { context.getString(R.string.steam_userdata_sync_save_failed) }
        syncChanged()
    }

    private fun syncEnabled(context: Context) = context.getSharedPreferences("steam-settings", 0).getBoolean("achievement-sync", false)
    private fun pendingStats(context: Context, user: Long): JSONObject = runCatching {
        JSONObject(context.getSharedPreferences("steam-settings", 0).getString(statsKey(user), "{}").orEmpty())
    }.getOrDefault(JSONObject())
    private fun marker(directory: File) = File(directory, "winlator-account.json")
    internal fun safeStatName(name: String): Boolean = name.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}")) && name != "." && name != ".."
    internal fun statBits(file: File): Int? = runCatching {
        if (!file.isFile || file.length() != 4L) return null
        ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).int
    }.getOrNull()
    internal fun earned(root: JSONObject): Set<String> = root.keys().asSequence().filter { api ->
        root.optJSONObject(api)?.let { it.optBoolean("earned") || it.optInt("earned") == 1 } == true
    }.toSet()

    /** Unidentified pre-existing values are excluded, never silently attributed to the new login. */
    @Synchronized internal fun bindStore(context: Context, directory: File, user: Long, id: Int): Boolean {
        if (user <= 0 || SteamUserData.accountId(context) != user) return false
        val target = marker(directory)
        val prefs = context.getSharedPreferences("steam-settings", 0)
        if (target.isFile) {
            val value = runCatching { JSONObject(target.readText()) }.getOrDefault(JSONObject())
            val owner = value.optLong("accountId")
            val foreign = value.optJSONArray("foreignAccounts")?.let { list -> (0 until list.length()).map { list.optLong(it) }.toSet() }.orEmpty()
            if (foreign.isNotEmpty()) {
                prefs.edit().putInt(warningKey(user, id), R.string.steam_userdata_sync_account).apply(); syncChanged()
                return false
            }
            if (owner != user) {
                if (owner > 0) atomic(target, value.put("foreignAccounts", JSONArray((foreign + owner + user).filter { it > 0 }.toSortedSet())).toString())
                prefs.edit().putInt(warningKey(user, id), R.string.steam_userdata_sync_account).apply(); syncChanged()
                return false
            }
            return true
        }
        val localFile = File(directory, "achievements.json")
        val old = if (localFile.exists()) runCatching {
            check(localFile.isFile && localFile.length() <= 4 * 1024 * 1024)
            earned(JSONObject(localFile.readText()))
        }.getOrElse {
            prefs.edit().putInt(warningKey(user, id), R.string.steam_userdata_sync_unbound).apply(); syncChanged()
            return false
        } else emptySet()
        val baseline = JSONObject()
        File(directory, "stats").listFiles().orEmpty().filter { safeStatName(it.name) }.forEach { file -> statBits(file)?.let { baseline.put(file.name.lowercase(Locale.ROOT), it) } }
        val value = JSONObject().put("accountId", user).put("excludedAchievements", JSONArray(old.toList())).put("baselineStats", baseline)
        atomic(target, value.toString())
        if (old.isNotEmpty() || baseline.length() > 0) prefs.edit().putInt(warningKey(user, id), R.string.steam_userdata_sync_unbound).apply()
        syncChanged()
        return true
    }

    /** Called at watcher start, each real file event and stop; includes older results of this account. */
    @Synchronized internal fun captureLocal(context: Context, id: Int, file: File, user: Long) {
        if (!syncEnabled(context) || user <= 0 || SteamUserData.accountId(context) != user) return
        val directory = file.parentFile ?: return
        if (!bindStore(context, directory, user, id)) return
        val identity = JSONObject(marker(directory).readText())
        val excluded = identity.optJSONArray("excludedAchievements")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
        val local = runCatching { check(file.isFile && file.length() <= 4 * 1024 * 1024); JSONObject(file.readText()) }.getOrNull()
        val nowEarned = local?.let(::earned).orEmpty()
        val seen = identity.optJSONArray("seenAchievements")?.let { array -> (0 until array.length()).map { array.optString(it) }.toMutableSet() } ?: mutableSetOf()
        if (local != null) seen.retainAll(local.keys().asSequence().toSet())
        val apis = nowEarned - excluded - seen
        val prefs = context.getSharedPreferences("steam-settings", 0)
        val previous = prefs.getStringSet(pendingKey(user), emptySet()).orEmpty().toSet()
        val next = previous + apis.map { "$id:$it" }
        val statsQueue = pendingStats(context, user)
        val oldStats = statsQueue.toString()
        val appStats = statsQueue.optJSONObject(id.toString()) ?: JSONObject()
        val schema = SteamUserData.achievementData(context, id, user)
        val baseline = identity.optJSONObject("baselineStats") ?: JSONObject()
        var changedBaseline = false
        for (stat in schema?.let { SteamUserData.numericStats(it) }.orEmpty()) {
            if (!safeStatName(stat.name)) continue
            val name = stat.name.lowercase(Locale.ROOT)
            val bits = statBits(File(directory, "stats/$name")) ?: continue
            if (stat.type == 2 && !Float.fromBits(bits).isFinite()) continue
            if (baseline.has(name)) {
                if (baseline.optInt(name) == bits) continue
            } else {
                // A stat first observed after account binding has no trusted baseline.
                baseline.put(name, bits); changedBaseline = true
                continue
            }
            appStats.put(stat.name, JSONObject().put("type", stat.type).put("bits", bits))
            baseline.put(name, bits); changedBaseline = true
        }
        seen.addAll(nowEarned - excluded)
        if (appStats.length() > 0) statsQueue.put(id.toString(), appStats)
        if (next != previous || oldStats != statsQueue.toString()) {
            if (!prefs.edit().putStringSet(pendingKey(user), next).putString(statsKey(user), statsQueue.toString()).commit()) {
                prefs.edit().putStringSet(pendingKey(user), previous).putString(statsKey(user), oldStats).commit()
                error(context.getString(R.string.steam_userdata_sync_save_failed))
            }
        }
        if (changedBaseline || seen != (identity.optJSONArray("seenAchievements")?.let { array -> (0 until array.length()).map { array.optString(it) }.toSet() } ?: emptySet<String>())) {
            atomic(marker(directory), identity.put("baselineStats", baseline).put("seenAchievements", JSONArray(seen)).toString())
        }
        if (next != previous || oldStats != statsQueue.toString() || changedBaseline) syncChanged()
    }

    data class SyncState(val enabled: Boolean, val loading: Boolean, val achievements: Int, val stats: Int, val error: String, val warning: String)
    fun syncState(context: Context, id: Int): SyncState {
        syncRevision.intValue
        val user = SteamUserData.accountId(context)
        val prefs = context.getSharedPreferences("steam-settings", 0)
        val warning = prefs.getInt(warningKey(user, id), 0)
        return SyncState(syncEnabled(context), syncing.get() && syncingAccount == user && syncingApp == id,
            prefs.getStringSet(pendingKey(user), emptySet()).orEmpty().count { it.substringBefore(':') == id.toString() },
            pendingStats(context, user).optJSONObject(id.toString())?.length() ?: 0,
            syncErrors["$user:$id"].orEmpty(), if (warning == 0) "" else runCatching { context.getString(warning) }.getOrDefault(""))
    }

    internal fun planChanges(response: JSONObject, id: Int, selected: Set<String>, numeric: JSONObject): Map<Int, Int> {
        val schema = stats(response.optJSONObject("schema") ?: return emptyMap()) ?: return emptyMap()
        val live = SteamUserData.liveStats(response)
        val changes = linkedMapOf<Int, Int>()
        for (block in schema.keys()) {
            val blockId = block.toIntOrNull() ?: continue
            val current = live[blockId] ?: continue
            val bits = schema.optJSONObject(block)?.optJSONObject("bits") ?: continue
            for (bit in bits.keys()) {
                val index = bit.toIntOrNull()?.takeIf { it in 0..31 } ?: continue
                val api = bits.optJSONObject(bit)?.optString("name") ?: continue
                if ("$id:$api" in selected && current and (1 shl index) == 0) changes[blockId] = (changes[blockId] ?: current) or (1 shl index)
            }
        }
        for (stat in SteamUserData.numericStats(response)) {
            val queued = numeric.optJSONObject(stat.name) ?: continue
            if (queued.optInt("type") != stat.type || !queued.has("bits")) continue
            val raw = queued.getInt("bits")
            val value = if (stat.type == 2) Float.fromBits(raw).toDouble() else raw.toDouble()
            val entry = schema.optJSONObject(stat.id.toString()) ?: continue
            if (!value.isFinite() || entry.optString("min").toDoubleOrNull()?.let { value < it } == true || entry.optString("max").toDoubleOrNull()?.let { value > it } == true) continue
            if (entry.optString("incrementonly") == "1" && value <= stat.value) continue
            if (raw != stat.bits) changes[stat.id] = raw
        }
        return changes
    }

    /** Default-off writeback. Confirm with a fresh read before removing any persisted result. */
    fun syncPending(context: Context, force: Boolean = false, appId: Int? = null) {
        val user = SteamUserData.accountId(context)
        val transport = SteamSession.session
        if (!syncEnabled(context) || !SteamUserData.current(context, user, transport) || SteamSession.libraryLoading) return
        val prefs = context.getSharedPreferences("steam-settings", 0)
        val queued = prefs.getStringSet(pendingKey(user), emptySet()).orEmpty().toSet()
        val allStats = pendingStats(context, user)
        val ids = (queued.mapNotNull { it.substringBefore(':').toIntOrNull()?.takeIf { app -> app > 0 } } + allStats.keys().asSequence().mapNotNull { it.toIntOrNull()?.takeIf { app -> app > 0 } }).distinct().sorted()
        val id = if (appId != null) appId.takeIf { it in ids } ?: return
            else ids.firstOrNull { it > (lastSyncedApp[user] ?: 0) } ?: ids.firstOrNull() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!SteamUserData.canAttempt(now, syncAttempts[user], force) || !syncing.compareAndSet(false, true)) return
        syncAttempts[user] = now; syncingAccount = user; syncingApp = id
        lastSyncedApp[user] = id
        val selected = queued.filter { it.substringBefore(':') == id.toString() }.take(100).toSet()
        val numeric = JSONObject()
        allStats.optJSONObject(id.toString())?.let { values -> values.keys().asSequence().take(100).forEach { numeric.put(it, values.optJSONObject(it)) } }
        syncErrors.remove("$user:$id"); syncChanged()
        val app = context.applicationContext
        SteamSession.work {
            try {
                fun connected() = syncEnabled(app) && SteamUserData.current(app, user, transport)
                check(connected()) { app.getString(R.string.steam_userdata_account_changed) }
                val s = transport!!
                val response = JSONObject(s.getUserStatsJson(id) ?: error(app.getString(R.string.steam_userdata_sync_failed)))
                check(response.optInt("eresult") == 1 && response.optJSONObject("schema") != null) { app.getString(R.string.steam_userdata_sync_failed) }
                val changes = planChanges(response, id, selected, numeric)
                check(connected()) { app.getString(R.string.steam_userdata_account_changed) }
                val confirmed = if (changes.isEmpty()) response else {
                    check(s.storeUserStatsBlocking(id, user, response.getInt("crcStats"), changes.keys.toIntArray(), changes.values.toIntArray()) == 1) { app.getString(R.string.steam_userdata_sync_failed) }
                    check(connected()) { app.getString(R.string.steam_userdata_account_changed) }
                    JSONObject(s.getUserStatsJson(id) ?: error(app.getString(R.string.steam_userdata_sync_failed)))
                }
                check(connected() && confirmed.optInt("eresult") == 1 && confirmed.optJSONObject("schema") != null) { app.getString(R.string.steam_userdata_sync_failed) }
                val unlocked = SteamUserData.parseAchievements(confirmed, id).filter { it.unlocked }.map { "$id:${it.key}" }.toSet()
                synchronized(this) {
                    check(connected()) { app.getString(R.string.steam_userdata_account_changed) }
                    val previousQueue = prefs.getStringSet(pendingKey(user), emptySet()).orEmpty().toSet()
                    val previousStats = prefs.getString(statsKey(user), "{}").orEmpty()
                    val remaining = previousQueue - (selected intersect unlocked)
                    val latest = pendingStats(app, user)
                    val latestApp = latest.optJSONObject(id.toString()) ?: JSONObject()
                    for (name in numeric.keys()) {
                        val expected = numeric.optJSONObject(name) ?: continue
                        if (confirmedNumeric(confirmed, name, expected) && latestApp.optJSONObject(name)?.toString() == expected.toString()) latestApp.remove(name)
                    }
                    if (latestApp.length() == 0) latest.remove(id.toString()) else latest.put(id.toString(), latestApp)
                    if (!prefs.edit().putStringSet(pendingKey(user), remaining).putString(statsKey(user), latest.toString()).commit()) {
                        prefs.edit().putStringSet(pendingKey(user), previousQueue).putString(statsKey(user), previousStats).commit()
                        error(app.getString(R.string.steam_userdata_sync_save_failed))
                    }
                    if (remaining.any { it.startsWith("$id:") } || latestApp.length() > 0) syncErrors["$user:$id"] = app.getString(if (changes.isEmpty()) R.string.steam_userdata_sync_schema else R.string.steam_userdata_sync_failed)
                }
                if (connected()) SteamUserData.cacheAchievements(app, user, id, confirmed)
            } catch (problem: Exception) { syncErrors["$user:$id"] = problem.message.orEmpty().ifBlank { app.getString(R.string.steam_userdata_sync_failed) } }
            catch (_: LinkageError) { syncErrors["$user:$id"] = app.getString(R.string.steam_userdata_sync_failed) }
            finally { syncing.set(false); syncingAccount = 0L; syncingApp = 0; syncChanged() }
        }
    }
    internal fun confirmedNumeric(response: JSONObject, name: String, expected: JSONObject): Boolean {
        val actual = SteamUserData.numericStats(response).firstOrNull { it.name == name } ?: return false
        if (actual.type != expected.optInt("type") || !expected.has("bits")) return false
        val bits = expected.getInt("bits")
        if (actual.bits == bits) return true
        val entry = stats(response.optJSONObject("schema") ?: return false)?.optJSONObject(actual.id.toString()) ?: return false
        val expectedValue = if (actual.type == 2) Float.fromBits(bits).toDouble() else bits.toDouble()
        return entry.optString("incrementonly") == "1" && expectedValue.isFinite() && actual.value >= expectedValue
    }
    @JvmStatic fun stop() { watcher?.stop(); watcher = null; account = 0L; activeAppId = 0; job?.cancel(); job = null; overlay?.let { view -> view.post { view.disposeComposition(); (view.parent as? ViewGroup)?.removeView(view) } }; overlay = null; events.close(); events = Channel(16, BufferOverflow.DROP_OLDEST) }
}
