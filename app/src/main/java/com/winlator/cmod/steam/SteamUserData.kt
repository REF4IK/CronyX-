package com.winlator.cmod.steam

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.mutableIntStateOf
import com.winlator.cmod.R
import com.winlator.cmod.feature.stores.steam.ludashisteam.LudashiSteamSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Account-bound, read-only Steam snapshots. Network results never follow a changed login. */
object SteamUserData {
    val revision = mutableIntStateOf(0)
    val contentRevision = mutableIntStateOf(0)
    data class Achievement(
        val key: String, val title: String, val description: String, val unlocked: Boolean,
        val unlockedAt: Long, val icon: String, val hidden: Boolean = false,
        val progress: Double? = null, val progressMax: Double? = null,
    )
    internal data class NumericStat(val id: Int, val name: String, val type: Int, val bits: Int) {
        val value: Double get() = if (type == 2) Float.fromBits(bits).toDouble() else bits.toDouble()
    }
    data class LoadState(val loading: Boolean = false, val error: String = "")
    internal const val PROFILE_TTL = 60 * 60 * 1000L
    internal const val ACHIEVEMENT_TTL = 5 * 60 * 1000L
    private val states = ConcurrentHashMap<String, LoadState>()
    private val attempts = ConcurrentHashMap<String, Long>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile var error = ""
        private set

    fun accountId(context: Context): Long = SteamCredentials.load(context)?.optLong("id")?.takeIf { it > 0 } ?: 0L
    private fun root(context: Context, account: Long) = account.takeIf { it > 0 }?.let { File(context.filesDir, "steam-user/$it") }
    private fun file(context: Context, account: Long, name: String) = root(context, account)?.resolve(name)
    private fun changed(content: Boolean = false) { main.post { revision.intValue++; if (content) contentRevision.intValue++ } }
    fun profile(context: Context, account: Long = accountId(context)): JSONObject {
        revision.intValue
        return readObject(file(context, account, "profile.json"))?.put("accountId", account) ?: JSONObject()
    }
    fun owned(context: Context, account: Long = accountId(context)): JSONArray {
        revision.intValue
        return runCatching { normalizeOwned(JSONArray(file(context, account, "owned.json")!!.readText())) }.getOrDefault(JSONArray())
    }
    internal fun normalizeOwned(games: JSONArray): JSONArray = JSONArray().apply {
        for (index in 0 until games.length()) {
            val source = games.optJSONObject(index) ?: continue
            val game = JSONObject(source.toString())
            val id = if (game.has("appId")) game.optInt("appId") else game.optInt("appid")
            if (id <= 0) continue
            fun value(canonical: String, old: String): Long = game.optLong(if (game.has(canonical)) canonical else old).coerceAtLeast(0L)
            put(game.put("appId", id).put("rtimeLastPlayed", value("rtimeLastPlayed", "rtime_last_played"))
                .put("playtimeForever", value("playtimeForever", "playtime_forever"))
                .put("playtimeTwoWeeks", value("playtimeTwoWeeks", "playtime_2weeks")))
        }
    }
    fun game(context: Context, id: Int, account: Long = accountId(context)): JSONObject? {
        val games = owned(context, account)
        return (0 until games.length()).mapNotNull { games.optJSONObject(it) }.firstOrNull { it.optInt("appId") == id }
    }
    fun achievementData(context: Context, id: Int, account: Long = accountId(context)): JSONObject? {
        revision.intValue
        return readObject(file(context, account, "achievements-$id.json"))
    }
    fun cachedAchievements(context: Context, account: Long = accountId(context)): Map<Int, List<Achievement>> {
        revision.intValue
        return root(context, account)?.listFiles().orEmpty().mapNotNull { f ->
            val id = f.name.removePrefix("achievements-").removeSuffix(".json").toIntOrNull()?.takeIf { it > 0 }
            if (!f.name.startsWith("achievements-") || !f.name.endsWith(".json") || id == null) null
            else readObject(f)?.let { id to parseAchievements(it, id) }
        }.toMap()
    }
    private fun readObject(file: File?): JSONObject? = runCatching {
        check(file != null && file.isFile && file.length() <= 16 * 1024 * 1024)
        JSONObject(file.readText())
    }.getOrNull()

    /** Service hook: call after signedIn=true; safe to repeat from the existing idle tick. */
    fun onSignedIn(context: Context) { refreshProfile(context) }

    /** Optional service hook on account/logout transitions; clears visible snapshots on the next frame. */
    fun onAccountChanged() { error = ""; changed(content = true) }

    /** Remove only the signed-out account's private profile/history files and loading state. */
    @Synchronized fun clearAccount(context: Context, account: Long) {
        if (account <= 0L) return
        File(context.filesDir, "steam-user/$account").deleteRecursively()
        states.keys.removeIf { it.startsWith("$account:") }
        attempts.keys.removeIf { it.startsWith("$account:") }
        onAccountChanged()
    }

    fun capturePersona(context: Context, raw: String?, account: Long = accountId(context), transport: LudashiSteamSession? = SteamSession.session) {
        if (raw == null || account <= 0 || !current(context, account, transport)) return
        val persona = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val target = file(context, account, "profile.json") ?: return
        val old = readObject(target) ?: JSONObject()
        val name = persona.optString("playerName").ifBlank { old.optString("playerName") }
        if (name.isBlank()) return
        val hash = persona.optString("avatarHash").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) && it.any { char -> char != '0' } }
            ?: old.optString("avatarHash")
        val value = old.put("playerName", name).put("avatarHash", hash).put("accountId", account).toString()
        if (current(context, account, transport)) save(target, value)
    }

    internal fun atomic(file: File, text: String) {
        atomic(file, text.toByteArray(Charsets.UTF_8))
    }
    internal fun atomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val temporary = File.createTempFile(file.name, ".tmp", file.parentFile)
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            try { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        } finally { temporary.delete() }
    }
    private fun save(file: File, text: String) {
        if (file.isFile && runCatching { file.readText() == text }.getOrDefault(false)) return
        atomic(file, text); changed(content = true)
    }
    fun state(context: Context, key: String): LoadState { revision.intValue; return states["${accountId(context)}:$key"] ?: LoadState() }
    fun busy(key: String? = null): Boolean {
        revision.intValue
        return states.any { (name, state) -> state.loading && (key == null || name.substringAfter(':') == key) }
    }
    internal fun fresh(now: Long, timestamp: Long, ttl: Long): Boolean = timestamp > 0 && now >= timestamp && now - timestamp < ttl
    internal fun canAttempt(now: Long, previous: Long?, force: Boolean): Boolean = previous == null || now < previous || now - previous >= if (force) 5_000L else 60_000L
    internal fun current(context: Context, account: Long, transport: LudashiSteamSession?): Boolean =
        account > 0 && SteamSession.signedIn && !SteamSession.gameActive && SteamSession.session === transport && transport != null &&
            accountId(context) == account && transport.steamId() == account

    fun refreshProfile(context: Context, force: Boolean = false) {
        val account = accountId(context)
        val timestamp = file(context, account, "profile-updated")?.let { runCatching { it.readText().toLong() }.getOrNull() } ?: 0L
        if (!force && fresh(System.currentTimeMillis(), timestamp, PROFILE_TTL) && file(context, account, "owned.json")?.isFile == true && profile(context, account).optString("playerName").isNotBlank()) return
        request(context, account, "profile", force) { session, destination ->
            capturePersona(context, session.getSelfPersona(), account, session)
            session.requestUserPersona()
            val raw = session.getOwnedGames(account) ?: error(context.getString(R.string.steam_userdata_profile_failed))
            val games = normalizeOwned(JSONArray(raw))
            // A malformed response must leave the last useful history intact.
            check(games.length() == JSONArray(raw).length()) { context.getString(R.string.steam_userdata_profile_failed) }
            check(current(context, account, session)) { context.getString(R.string.steam_userdata_account_changed) }
            save(destination.resolve("owned.json"), games.toString())
            atomic(destination.resolve("profile-updated"), System.currentTimeMillis().toString())
            capturePersona(context, session.getSelfPersona(), account, session)
        }
    }
    fun refreshAchievements(context: Context, id: Int, force: Boolean = false) {
        if (id <= 0) return
        val account = accountId(context)
        val cached = file(context, account, "achievements-$id.json")
        if (!force && cached != null && fresh(System.currentTimeMillis(), cached.lastModified(), ACHIEVEMENT_TTL) && achievementData(context, id, account) != null) return
        request(context, account, "achievements-$id", force) { session, destination ->
            val raw = session.getUserStatsJson(id) ?: error(context.getString(R.string.steam_userdata_achievements_failed))
            val json = JSONObject(raw)
            check(json.optInt("eresult") == 1 && json.optJSONObject("schema") != null) { context.getString(R.string.steam_userdata_achievements_unavailable) }
            check(current(context, account, session)) { context.getString(R.string.steam_userdata_account_changed) }
            cacheAchievements(context, account, id, json)
            destination.resolve("achievements-$id.json").setLastModified(System.currentTimeMillis())
        }
    }
    internal fun cacheAchievements(context: Context, account: Long, id: Int, json: JSONObject) {
        file(context, account, "achievements-$id.json")?.let { save(it, json.toString()) }
    }
    @Synchronized private fun request(context: Context, account: Long, key: String, force: Boolean, action: (LudashiSteamSession, File) -> Unit) {
        val transport = SteamSession.session
        if (!current(context, account, transport)) return
        val name = "$account:$key"
        val now = SystemClock.elapsedRealtime()
        if (states[name]?.loading == true || !canAttempt(now, attempts[name], force)) return
        val destination = root(context, account) ?: return
        attempts[name] = now; states[name] = LoadState(loading = true); error = ""; changed()
        val app = context.applicationContext
        SteamSession.work {
            var failure = ""
            try {
                check(current(app, account, transport)) { app.getString(R.string.steam_userdata_account_changed) }
                destination.mkdirs(); action(transport!!, destination)
            } catch (problem: Exception) { failure = problem.message.orEmpty().ifBlank { app.getString(R.string.steam_userdata_load_failed) } }
            catch (_: LinkageError) { failure = app.getString(R.string.steam_userdata_load_failed) }
            finally {
                states[name] = LoadState(error = failure)
                if (accountId(app) == account) error = failure
                changed()
            }
        }
    }

    internal fun statsSchema(node: JSONObject, depth: Int = 0): JSONObject? {
        node.optJSONObject("stats")?.let { return it }
        if (depth >= 8) return null
        for (key in node.keys()) node.optJSONObject(key)?.let { statsSchema(it, depth + 1)?.let { found -> return found } }
        return null
    }
    internal fun localized(value: Any?): String = when (value) {
        is JSONObject -> value.optString(if (Locale.getDefault().language == "ru") "russian" else "english")
            .ifBlank { value.optString("english") }.ifBlank { value.keys().asSequence().map { value.optString(it) }.firstOrNull { it.isNotBlank() }.orEmpty() }
        is String -> value
        else -> ""
    }
    internal fun liveStats(json: JSONObject): Map<Int, Int> {
        val values = json.optJSONArray("stats") ?: return emptyMap()
        return (0 until values.length()).mapNotNull { index ->
            val entry = values.optJSONObject(index) ?: return@mapNotNull null
            val id = entry.optString("id").toIntOrNull() ?: return@mapNotNull null
            val bits = entry.optString("value").toLongOrNull()?.takeIf { it in Int.MIN_VALUE.toLong()..0xffffffffL } ?: return@mapNotNull null
            id to bits.toInt()
        }.toMap()
    }
    internal fun numericStats(json: JSONObject): List<NumericStat> {
        val schema = statsSchema(json.optJSONObject("schema") ?: return emptyList()) ?: return emptyList()
        val live = liveStats(json)
        return schema.keys().asSequence().mapNotNull { key ->
            val id = key.toIntOrNull() ?: return@mapNotNull null
            val entry = schema.optJSONObject(key) ?: return@mapNotNull null
            val type = entry.optInt("type")
            val name = entry.optString("name")
            val bits = live[id] ?: return@mapNotNull null
            if (type !in 1..2 || entry.has("bits") || name.isBlank()) null
            else NumericStat(id, name, type, bits).takeIf { it.value.isFinite() }
        }.toList()
    }
    fun parseAchievements(json: JSONObject, id: Int): List<Achievement> {
        val schema = statsSchema(json.optJSONObject("schema") ?: return emptyList()) ?: return emptyList()
        val live = liveStats(json)
        val blocks = json.optJSONArray("achievementBlocks") ?: JSONArray()
        val times = (0 until blocks.length()).mapNotNull { blocks.optJSONObject(it) }.associate { it.optInt("achievementId") to it.optJSONArray("unlockTimes") }
        val numeric = numericStats(json).associateBy { it.name.lowercase(Locale.ROOT) }
        return buildList {
            for (blockKey in schema.keys()) {
                val blockId = blockKey.toIntOrNull() ?: continue
                val bits = schema.optJSONObject(blockKey)?.optJSONObject("bits") ?: continue
                for (bitKey in bits.keys()) {
                    val bit = bitKey.toIntOrNull()?.takeIf { it in 0..31 } ?: continue
                    val entry = bits.optJSONObject(bitKey) ?: continue
                    val display = entry.optJSONObject("display") ?: JSONObject()
                    val unlocked = ((live[blockId] ?: 0) and (1 shl bit)) != 0
                    val hidden = display.optString("hidden") in setOf("1", "true")
                    val key = entry.optString("name").ifBlank { "$blockKey-$bitKey" }
                    val icon = display.optString(if (unlocked) "icon" else "icon_gray").ifBlank { display.optString("icon") }
                    val progress = entry.optJSONObject("progress") ?: display.optJSONObject("progress")
                    val operation = progress?.optJSONObject("value")
                    val stat = if (operation?.optString("operation")?.equals("statvalue", true) == true)
                        numeric[operation.optString("operand1").lowercase(Locale.ROOT)] else null
                    val maximum = progress?.optString("max_val")?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
                    val concealed = hidden && !unlocked
                    val iconUrl = when {
                        icon.isBlank() -> ""
                        icon.startsWith("https://") -> icon
                        icon.matches(Regex("[a-fA-F0-9]+(?:\\.[a-zA-Z0-9]+)?")) -> "https://cdn.akamai.steamstatic.com/steamcommunity/public/images/apps/$id/$icon"
                        else -> ""
                    }
                    add(Achievement(key,
                        if (concealed) "Hidden achievement" else localized(display.opt("name")).ifBlank { key },
                        if (concealed) "Unlock to reveal" else localized(display.opt("desc")), unlocked,
                        if (unlocked) times[blockId]?.optLong(bit)?.coerceAtLeast(0) ?: 0L else 0L,
                        iconUrl, concealed,
                        if (!concealed && maximum != null) stat?.value else null,
                        if (!concealed && stat != null) maximum else null))
                }
            }
        }.distinctBy { it.key }.sortedWith(compareByDescending<Achievement> { it.unlocked }.thenBy { it.title })
    }
}
