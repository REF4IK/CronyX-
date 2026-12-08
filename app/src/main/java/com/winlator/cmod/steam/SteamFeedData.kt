package com.winlator.cmod.steam

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Публичные ленты Steam: новости игр и календарь новинок. Без ключа и без логина. */
data class SteamNewsEntry(
    val appId: Int,
    val gid: String,
    val title: String,
    val url: String,
    val summary: String,
    val date: Long,
    val feed: String,
    val author: String,
)

data class SteamCalendarEntry(
    val appId: Int,
    val name: String,
    val image: String,
    val releaseAt: Long,
    val releaseLabel: String,
)

private fun httpJson(url: String, timeout: Int = 15000): String? {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = timeout
    connection.readTimeout = timeout
    connection.setRequestProperty("User-Agent", "WinlatorCMOD/1.0")
    connection.setRequestProperty("Accept", "application/json")
    return try {
        if (connection.responseCode != 200) null else connection.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        null
    } finally {
        connection.disconnect()
    }
}

private fun feedFile(context: Context, name: String): File = File(context.filesDir, "steam-feed/$name.json")

private fun readFeed(context: Context, name: String, maxAge: Long, requireFresh: Boolean = true): JSONObject? {
    val file = feedFile(context, name)
    if (!file.isFile) return null
    if (requireFresh && System.currentTimeMillis() - file.lastModified() > maxAge) return null
    return runCatching { JSONObject(file.readText()) }.getOrNull()
}

private fun writeFeed(context: Context, name: String, value: JSONObject) {
    runCatching {
        val file = feedFile(context, name)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(value.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

private fun plain(text: String): String = text
    .replace("\\", " ")
    .replace(Regex("\\\\[rnt]"), " ")
    .replace(Regex("<[^>]*>"), " ")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
    .replace("&lt;", "<").replace("&gt;", ">")
    .replace(Regex("\\s+"), " ")
    .trim()

private fun SteamNewsEntry.toJson(): JSONObject = JSONObject()
    .put("appId", appId).put("gid", gid).put("title", title).put("url", url)
    .put("summary", summary).put("date", date).put("feed", feed).put("author", author)

private fun newsFrom(o: JSONObject): SteamNewsEntry? {
    val appId = o.optInt("appId")
    val title = o.optString("title")
    if (appId <= 0 || title.isBlank()) return null
    return SteamNewsEntry(
        appId = appId,
        gid = o.optString("gid"),
        title = title,
        url = o.optString("url"),
        summary = o.optString("summary"),
        date = o.optLong("date"),
        feed = o.optString("feed"),
        author = o.optString("author"),
    )
}

object SteamNews {
    private const val TTL = 30 * 60 * 1000L
    private val lock = Any()

    @Synchronized
    fun fetch(context: Context, appIds: List<Int>, language: String, force: Boolean = false): List<SteamNewsEntry> {
        val ids = appIds.distinct().take(10)
        if (ids.isEmpty()) return emptyList()
        val key = "news-$language-${ids.sorted().joinToString("-").hashCode()}"
        val cached = if (!force) readFeed(context, key, TTL) else null
        if (cached != null) {
            val cachedIds = cached.optJSONArray("apps")?.let { array -> (0 until array.length()).map { array.optInt(it) }.sorted() }.orEmpty()
            if (cachedIds == ids.sorted()) return cached.optJSONArray("items").toNews()
        }
        val items = mutableListOf<SteamNewsEntry>()
        val pool = Executors.newFixedThreadPool(minOf(4, ids.size))
        try {
            val futures = ids.map { id ->
                pool.submit(Callable {
                    val result = mutableListOf<SteamNewsEntry>()
                    val body = httpJson("https://api.steampowered.com/ISteamNews/GetNewsForApp/v2/?appid=$id&count=3&maxlength=360&format=json&l=$language") ?: return@Callable result
                    val news = runCatching { JSONObject(body).optJSONObject("appnews")?.optJSONArray("newsitems") }.getOrNull() ?: return@Callable result
                    for (index in 0 until news.length()) {
                        val entry = news.optJSONObject(index) ?: continue
                        result += SteamNewsEntry(
                            appId = id,
                            gid = entry.optString("gid"),
                            title = plain(entry.optString("title")),
                            url = entry.optString("url"),
                            summary = plain(entry.optString("contents")).take(340),
                            date = entry.optLong("date"),
                            feed = entry.optString("feedlabel"),
                            author = entry.optString("author"),
                        )
                    }
                    result
                })
            }
            futures.forEach { items += runCatching { it.get() }.getOrDefault(emptyList()) }
        } finally {
            pool.shutdown()
        }
        val unique = items.distinctBy { it.gid.ifBlank { "${it.appId}-${it.title}-${it.date}" } }
            .sortedByDescending { it.date }
            .take(24)
        if (unique.isEmpty()) return readFeed(context, key, Long.MAX_VALUE, requireFresh = false)?.optJSONArray("items").toNews().orEmpty()
        writeFeed(context, key, JSONObject()
            .put("apps", JSONArray(ids))
            .put("items", JSONArray(unique.map { it.toJson() })))
        return unique
    }

    fun cached(context: Context, appIds: List<Int>, language: String): List<SteamNewsEntry> {
        val ids = appIds.distinct().take(10)
        if (ids.isEmpty()) return emptyList()
        val key = "news-$language-${ids.sorted().joinToString("-").hashCode()}"
        return readFeed(context, key, Long.MAX_VALUE, requireFresh = false)?.optJSONArray("items").toNews().orEmpty()
    }
}

private fun JSONArray?.toNews(): List<SteamNewsEntry> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { newsFrom(optJSONObject(it) ?: return@mapNotNull null) }
}

object SteamFeatured {
    private const val TTL = 6 * 60 * 60 * 1000L
    private val months = mapOf(
        "янв" to 1, "фев" to 2, "мар" to 3, "апр" to 4, "май" to 5, "мая" to 5, "июн" to 6,
        "июл" to 7, "авг" to 8, "сен" to 9, "сент" to 9, "окт" to 10, "ноя" to 11, "дек" to 12,
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )

    @Synchronized
    fun fetch(context: Context, language: String, force: Boolean = false): List<SteamCalendarEntry> {
        val key = "featured-$language"
        val cached = if (!force) readFeed(context, key, TTL) else null
        if (cached != null) return cached.optJSONArray("items").toCalendar()
        val cc = if (language == "russian") "ru" else "us"
        val body = httpJson("https://store.steampowered.com/api/featuredcategories?cc=$cc&l=$language")
            ?: return readFeed(context, key, Long.MAX_VALUE, requireFresh = false)?.optJSONArray("items").toCalendar().orEmpty()
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val items = mutableListOf<Pair<Int, JSONObject>>()
        for (shelf in listOf("new_releases", "coming_soon")) {
            val array = root.optJSONObject(shelf)?.optJSONArray("items") ?: continue
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optInt("id")
                if (id > 0) items += id to item
            }
        }
        val targets = items.distinctBy { it.first }.take(20)
        val result = mutableListOf<SteamCalendarEntry>()
        val pool = Executors.newFixedThreadPool(minOf(4, maxOf(1, targets.size)))
        try {
            val futures = targets.map { (id, item) ->
                pool.submit(Callable<SteamCalendarEntry?> {
                    val details = httpJson("https://store.steampowered.com/api/appdetails?appids=$id&filters=release_date&cc=$cc&l=$language")
                    val release = runCatching {
                        JSONObject(details.orEmpty()).optJSONObject(id.toString())?.optJSONObject("data")?.optJSONObject("release_date")
                    }.getOrNull()
                    val label = release?.optString("date").orEmpty()
                    val at = parseRelease(label) ?: return@Callable null
                    SteamCalendarEntry(
                        appId = id,
                        name = item.optString("name").ifBlank { "App $id" },
                        image = item.optString("large_capsule_image").ifBlank { item.optString("header_image") },
                        releaseAt = at,
                        releaseLabel = label,
                    )
                })
            }
            futures.forEach { future -> runCatching { future.get() }.getOrNull()?.let { result += it } }
        } finally {
            pool.shutdown()
        }
        val sorted = result.distinctBy { it.appId }.sortedBy { it.releaseAt }.take(20)
        if (sorted.isEmpty()) return emptyList()
        writeFeed(context, key, JSONObject().put("items", JSONArray(sorted.map {
            JSONObject().put("appId", it.appId).put("name", it.name).put("image", it.image)
                .put("releaseAt", it.releaseAt).put("releaseLabel", it.releaseLabel)
        })))
        return sorted
    }

    private fun JSONArray?.toCalendar(): List<SteamCalendarEntry> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index ->
            val o = optJSONObject(index) ?: return@mapNotNull null
            val id = o.optInt("appId")
            if (id <= 0) return@mapNotNull null
            SteamCalendarEntry(id, o.optString("name"), o.optString("image"), o.optLong("releaseAt"), o.optString("releaseLabel"))
        }
    }

    fun parseRelease(label: String): Long? {
        val text = label.lowercase(Locale.getDefault())
        val dayFirst = Regex("(\\d{1,2})\\s+([\\p{L}]{3,})\\.?\\s+(\\d{4})").find(text)
        if (dayFirst != null) {
            val day = dayFirst.groupValues[1].toIntOrNull() ?: return null
            val month = months[dayFirst.groupValues[2].take(3)] ?: return null
            val year = dayFirst.groupValues[3].toIntOrNull() ?: return null
            return calendar(year, month, day)
        }
        val monthFirst = Regex("([\\p{L}]{3,})\\.?\\s+(\\d{1,2}),?\\s+(\\d{4})").find(text)
        if (monthFirst != null) {
            val month = months[monthFirst.groupValues[1].take(3)] ?: return null
            val day = monthFirst.groupValues[2].toIntOrNull() ?: return null
            val year = monthFirst.groupValues[3].toIntOrNull() ?: return null
            return calendar(year, month, day)
        }
        return null
    }

    private fun calendar(year: Int, month: Int, day: Int): Long = Calendar.getInstance().apply {
        clear()
        set(year, month - 1, day, 12, 0, 0)
    }.timeInMillis
}

/** Собственный журнал активности: запуски пользователя и смены игр у друзей. */
data class SteamFeedActivity(
    val key: String,
    val self: Boolean,
    val actorId: Long,
    val actorName: String,
    val avatarHash: String,
    val appId: Int,
    val appName: String,
    val first: Boolean,
    val time: Long,
)

object SteamActivityLog {
    val revision = mutableIntStateOf(0)
    private fun file(context: Context, id: Long = SteamUserData.accountId(context)): File? {
        if (id <= 0) return null
        return File(context.filesDir, "steam-user/$id/activity.json")
    }

    private fun read(context: Context, account: Long = SteamUserData.accountId(context)): JSONObject {
        val file = file(context, account) ?: return JSONObject()
        return runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
    }

    private fun write(context: Context, value: JSONObject, account: Long) {
        val file = file(context, account) ?: return
        if (SteamUserData.accountId(context) != account) return
        runCatching { SteamUserData.atomic(file, value.toString()) }.onSuccess {
            android.os.Handler(android.os.Looper.getMainLooper()).post { revision.intValue++ }
        }
    }

    @Synchronized
    fun entries(context: Context): List<SteamFeedActivity> {
        val array = read(context).optJSONArray("items") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val o = array.optJSONObject(index) ?: return@mapNotNull null
            val appId = o.optInt("appId")
            if (appId <= 0) return@mapNotNull null
            SteamFeedActivity(
                key = o.optString("key"),
                self = o.optBoolean("self"),
                actorId = o.optLong("actorId"),
                actorName = o.optString("actorName").ifBlank { "Steam" },
                avatarHash = o.optString("avatarHash"),
                appId = appId,
                appName = o.optString("appName").ifBlank { "Steam app $appId" },
                first = o.optBoolean("first"),
                time = o.optLong("time"),
            )
        }.sortedByDescending { it.time }
    }

    @Synchronized
    fun seedSelf(context: Context, games: Collection<JSONObject>, profile: JSONObject) {
        val id = SteamUserData.accountId(context)
        if (id <= 0 || profile.optLong("accountId") != id) return
        val root = read(context, id)
        if (root.optInt("ownedSeedVersion") == 1) return
        val recent = games.filter { it.optInt("appId") > 0 && it.optLong("rtimeLastPlayed") > 0 }
        // A new account's empty cache is not the final owned-games response. Let the
        // account-bound snapshot refresh arrive before setting the one-time history marker.
        if (recent.isEmpty()) return
        val history = mutableListOf<JSONObject>()
        val name = profile.optString("playerName")
        if (name.isBlank()) return
        val hash = profile.optString("avatarHash")
        recent.sortedByDescending { it.optLong("rtimeLastPlayed") }
            .filter { it.optLong("rtimeLastPlayed") > 0 && it.optInt("appId") > 0 }
            .take(6)
            .forEach { game ->
                val appId = game.optInt("appId")
                if (appId <= 0) return@forEach
                history += JSONObject()
                    .put("key", "self-$appId-${game.optLong("rtimeLastPlayed")}")
                    .put("self", true).put("actorId", id).put("actorName", name).put("avatarHash", hash)
                    .put("appId", appId).put("appName", game.optString("name").ifBlank { "Steam app $appId" })
                    .put("first", game.optLong("playtimeForever") <= 60)
                    .put("time", game.optLong("rtimeLastPlayed") * 1000L)
            }
        val existing = root.optJSONArray("items")?.let { array -> (0 until array.length()).mapNotNull { array.optJSONObject(it) } }.orEmpty()
        val merged = (existing + history).distinctBy { it.optString("key") }
            .sortedByDescending { it.optLong("time") }.take(30)
        root.put("seeded", true).put("ownedSeedVersion", 1).put("items", JSONArray(merged))
        write(context, root, id)
    }

    @Synchronized
    fun recordSelf(context: Context, appId: Int, appName: String) {
        if (appId <= 0) return
        val id = SteamUserData.accountId(context)
        if (id <= 0) return
        val root = read(context, id)
        val items = root.optJSONArray("items") ?: JSONArray()
        val now = System.currentTimeMillis()
        val recent = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
            .firstOrNull { it.optBoolean("self") && it.optInt("appId") == appId && now - it.optLong("time") < 30 * 60 * 1000L }
        if (recent != null) return
        val profile = SteamUserData.profile(context, id)
        val first = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
            .none { it.optBoolean("self") && it.optInt("appId") == appId }
        val next = JSONArray()
        next.put(JSONObject()
            .put("key", "self-$appId-$now").put("self", true).put("actorId", id)
            .put("actorName", profile.optString("playerName")).put("avatarHash", profile.optString("avatarHash"))
            .put("appId", appId).put("appName", appName).put("first", first).put("time", now))
        for (index in 0 until items.length()) {
            next.put(items.optJSONObject(index))
            if (next.length() >= 200) break
        }
        root.put("items", next)
        write(context, root, id)
    }

    @Synchronized
    fun syncFriends(context: Context, friends: List<SteamSocial.Friend>, names: Map<Int, String>) {
        val id = SteamUserData.accountId(context)
        if (id <= 0) return
        val prefs = context.getSharedPreferences("steam-settings", 0)
        val previous = runCatching { JSONObject(prefs.getString("activity-friend-apps-$id", "{}").orEmpty()) }.getOrDefault(JSONObject())
        val current = JSONObject()
        val root = read(context, id)
        val items = root.optJSONArray("items") ?: JSONArray()
        val now = System.currentTimeMillis()
        var changed = false
        for (friend in friends) {
            if (friend.app <= 0) continue
            current.put(friend.id.toString(), friend.app)
            if (previous.optInt(friend.id.toString(), -1) == friend.app) continue
            val first = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
                .none { !it.optBoolean("self") && it.optLong("actorId") == friend.id && it.optInt("appId") == friend.app }
            items.put(JSONObject()
                .put("key", "friend-${friend.id}-${friend.app}-$now").put("self", false)
                .put("actorId", friend.id).put("actorName", friend.name).put("avatarHash", friend.avatarHash)
                .put("appId", friend.app).put("appName", names[friend.app] ?: "Steam app ${friend.app}")
                .put("first", first).put("time", now))
            changed = true
        }
        if (SteamUserData.accountId(context) != id) return
        prefs.edit().putString("activity-friend-apps-$id", current.toString()).apply()
        if (!changed) return
        val next = JSONArray()
        for (index in items.length() - 1 downTo 0) {
            if (next.length() >= 200) break
            next.put(items.optJSONObject(index))
        }
        root.put("items", next)
        write(context, root, id)
    }

    fun dateKey(time: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))
}
