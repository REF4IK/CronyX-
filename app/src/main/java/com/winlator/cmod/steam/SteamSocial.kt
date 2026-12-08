package com.winlator.cmod.steam

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.winlator.cmod.R
import com.winlator.cmod.core.EnvVars
import com.winlator.cmod.feature.stores.steam.ludashisteam.LudashiSteamSession
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Uses the existing app connection, or the resident Steam relay while a game owns Steam. */
object SteamSocial {
    data class Friend(
        val id: Long, val name: String, val state: Int, val app: Int, val avatarHash: String = "",
        val relationship: Int = 3, val gameName: String = "", val connect: String = "",
        val rp: Map<String, String> = emptyMap(), val gameId: Long = 0,
    )
    data class Message(val key: String, val text: String, val self: Boolean, val time: Long)
    data class Persona(val desired: Int = 1, val actual: Int? = null, val connected: Boolean = false)
    private data class Delivery(val text: String, val complete: (Boolean) -> Unit)

    private val _friends = MutableStateFlow<List<Friend>>(emptyList())
    val friends = _friends.asStateFlow()
    private val _messages = MutableStateFlow<Map<Long, List<Message>>>(emptyMap())
    val messages = _messages.asStateFlow()
    private val _unread = MutableStateFlow<Map<Long, Int>>(emptyMap())
    val unread = _unread.asStateFlow()
    private val _recent = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val recentChats = _recent.asStateFlow()
    private val _persona = MutableStateFlow(Persona())
    val persona = _persona.asStateFlow()
    private val _relayConnected = MutableStateFlow(false)
    val relayConnected = _relayConnected.asStateFlow()
    /** True only while this game owns a Steam-enabled friends relay; safe for menu visibility gating. */
    @Volatile var gameChatAvailable: Boolean = false
        private set
    private val _typing = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val typing = _typing.asStateFlow()
    val status = MutableStateFlow("")
    private val queued = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "SteamSocialIO").apply { isDaemon = true } }
    private var requestedPersonas: LudashiSteamSession? = null
    private var requestedIds = emptySet<Long>()
    @Volatile private var appliedPersona: Pair<LudashiSteamSession, Int>? = null
    private var personaAppliedAt = 0L
    private val histories = ConcurrentHashMap.newKeySet<Long>()
    private val lastTyping = ConcurrentHashMap<Long, Long>()
    private val activeConversations = mutableMapOf<Long, Int>()
    private var accountEpoch = 0
    private val pending = mutableMapOf<Long, java.util.ArrayDeque<Delivery>>()
    @Volatile private var app: Context? = null
    @Volatile private var accountId = 0L
    @Volatile private var server: ServerSocket? = null
    @Volatile private var socket: Socket? = null
    private val poll = object : Runnable {
        override fun run() {
            val context = app ?: return
            if (enabled(context) && SteamSession.signedIn && !SteamSession.gameActive) appEvent(context)
        }
    }

    fun enabled(context: Context) = SteamSettings.enabled(context) && context.getSharedPreferences("steam-settings", 0).getBoolean("social", false)
    fun canManage(context: Context) = enabled(context) && SteamSession.signedIn && !SteamSession.gameActive && SteamSession.session != null
    fun canChat(context: Context) = enabled(context) && if (SteamSession.gameActive) _relayConnected.value else SteamSession.signedIn

    fun savedPersona(context: Context): Int {
        val prefs = context.getSharedPreferences("steam-settings", 0)
        val id = SteamCredentials.load(context)?.optLong("id") ?: 0L
        return when (prefs.getString("account-status-$id", prefs.getString("account-status", "online"))) {
            "offline" -> 0; "busy" -> 2; "away" -> 3; "snooze" -> 4; "invisible" -> 7; else -> 1
        }
    }

    fun setPersona(context: Context, state: Int) {
        require(state in setOf(0, 1, 2, 3, 4, 7))
        val id = SteamCredentials.load(context)?.optLong("id") ?: 0L
        val key = when (state) { 0 -> "offline"; 2 -> "busy"; 3 -> "away"; 4 -> "snooze"; 7 -> "invisible"; else -> "online" }
        context.getSharedPreferences("steam-settings", 0).edit().putString("account-status-$id", key).apply()
        _persona.value = _persona.value.copy(desired = state)
        appliedPersona = null
        appEvent(context)
    }

    /** Called by the existing login/message observer; never creates a session or starts a service. */
    fun appEvent(context: Context) {
        app = context.applicationContext
        if (SteamSession.gameActive || !SteamSession.signedIn || !SteamSettings.enabled(context)) {
            _persona.value = Persona(savedPersona(context))
            return
        }
        if (!queued.compareAndSet(false, true)) return
        val transport = SteamSession.session
        SteamSession.work {
            try {
                val s = transport ?: return@work
                if (!current(s)) return@work
                bindAccount(context, s.steamId())
                val desired = savedPersona(context)
                val target = if (enabled(context)) desired else 0
                val self = s.getSelfPersona()?.let(::JSONObject)
                val actual = self?.takeIf { it.has("personaState") }?.optInt("personaState")
                if (appliedPersona != (s to target) || (actual != null && actual != target && SystemClock.elapsedRealtime() - personaAppliedAt >= 5000)) {
                    s.setPersonaState(target)
                    s.requestUserPersona()
                    appliedPersona = s to target
                    personaAppliedAt = SystemClock.elapsedRealtime()
                }
                _persona.value = Persona(desired, actual, true)
                if (!enabled(context)) return@work
                val mutual = s.getFriendsList().toSet()
                val rels = JSONArray(s.getFriendRelationships())
                val relationships = (0 until rels.length()).mapNotNull { rels.optJSONObject(it) }.associate { it.optLong("sid") to it.optInt("rel") }
                val ids = mutual + relationships.filterValues { it in 2..4 }.keys
                if (requestedPersonas !== s || requestedIds != ids) {
                    requestedPersonas = s; requestedIds = ids
                    // Steam's full persona-state mask includes game name/connect/rich-presence keys.
                    s.requestFriendPersonas(ids.toLongArray(), 0xffff)
                }
                val roster = roster(JSONArray(s.getFriendPersonas()), ids, relationships)
                if (!current(s)) return@work
                _friends.value = roster
                val incoming = JSONArray(s.drainFriendMessages())
                for (i in 0 until incoming.length()) incoming.optJSONObject(i)?.let { message ->
                    val id = message.optLong("friendId")
                    when (message.optInt("type", 1)) {
                        1 -> append(context, id, message.optString("message"), message.optBoolean("fromSelf"), message.optLong("timestamp"), message.optString("ordinal"), live = true)
                        2 -> _typing.value = _typing.value + (id to SystemClock.elapsedRealtime())
                    }
                }
            } catch (_: Exception) { status.value = uiStr(R.string.steam_social_action_failed) }
            finally {
                queued.set(false)
                main.removeCallbacks(poll)
                if (enabled(context) && SteamSession.signedIn && !SteamSession.gameActive) main.postDelayed(poll, 3000)
            }
        }
    }

    private fun current(s: LudashiSteamSession) = !SteamSession.gameActive && SteamSession.signedIn && SteamSession.session === s

    internal fun roster(personas: JSONArray, ids: Set<Long>, relationships: Map<Long, Int> = emptyMap()): List<Friend> {
        val known = (0 until personas.length()).mapNotNull { friend(personas.optJSONObject(it)) }.associateBy { it.id }
        return ids.filter { it > 0 }.map { id ->
            (known[id] ?: Friend(id, id.toString(), 0, 0)).copy(relationship = relationships[id] ?: 3)
        }.sortedBy { it.name.lowercase() }
    }

    internal fun friend(o: JSONObject?, previous: Friend? = null): Friend? {
        val id = o?.optString("sid")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val app = if (o.has("app")) o.optInt("app") else previous?.app ?: 0
        val sameGame = previous?.app == app
        val rp = if (o.has("rp")) {
            o.optJSONObject("rp")?.let { json -> json.keys().asSequence().associateWith { json.optString(it) } }.orEmpty()
        } else if (sameGame) previous?.rp.orEmpty() else emptyMap()
        return Friend(
            id, o.optString("name").ifBlank { previous?.name ?: id.toString() },
            if (o.has("state")) o.optInt("state") else previous?.state ?: 0, app,
            o.optString("avatarHash").ifBlank { previous?.avatarHash.orEmpty() },
            if (o.has("rel")) o.optInt("rel") else previous?.relationship ?: 3,
            if (o.has("gameName")) o.optString("gameName").take(512) else if (sameGame) previous?.gameName.orEmpty() else "",
            (if (o.has("connect")) o.optString("connect").ifBlank { rp["connect"].orEmpty() } else rp["connect"] ?: if (sameGame && !o.has("rp")) previous?.connect.orEmpty() else "")
                .take(1024).filterNot { it.isISOControl() }, rp,
            if (o.has("gameId")) o.optLong("gameId") else if (sameGame) previous?.gameId ?: 0 else 0,
        )
    }

    @Synchronized private fun bindAccount(context: Context, id: Long) {
        if (id <= 0 || id == accountId) return
        _unread.value.keys.forEach { SteamSocialNotifications.cancel(context, it) }
        _friends.value = emptyList(); _messages.value = emptyMap(); activeConversations.clear(); accountEpoch++
        accountId = id
        val saved = runCatching { JSONObject(context.getSharedPreferences("steam-settings", 0).getString("social-conversations-$id", "{}")!!) }.getOrDefault(JSONObject())
        _recent.value = saved.optJSONObject("recent")?.let { json -> json.keys().asSequence().mapNotNull { key -> key.toLongOrNull()?.let { it to json.optLong(key) } }.toMap() }.orEmpty()
        _unread.value = saved.optJSONObject("unread")?.let { json -> json.keys().asSequence().mapNotNull { key -> key.toLongOrNull()?.let { it to json.optInt(key).coerceIn(0, 999) } }.toMap() }.orEmpty()
        _typing.value = emptyMap()
    }

    private fun saveConversations(context: Context) {
        if (accountId <= 0) return
        val recent = JSONObject(); _recent.value.forEach { (id, time) -> recent.put(id.toString(), time) }
        val unread = JSONObject(); _unread.value.forEach { (id, count) -> unread.put(id.toString(), count) }
        context.getSharedPreferences("steam-settings", 0).edit().putString("social-conversations-$accountId", JSONObject().put("recent", recent).put("unread", unread).toString()).apply()
    }

    @Synchronized private fun touch(context: Context, id: Long, time: Long) {
        _recent.value = (_recent.value + (id to maxOf(time, _recent.value[id] ?: 0))).entries.sortedByDescending { it.value }.take(50).associate { it.toPair() }
        _unread.value = _unread.value.filterKeys { it in _recent.value }
        saveConversations(context)
    }

    fun conversation(context: Context, id: Long): AutoCloseable {
        bindAccount(context, SteamCredentials.load(context)?.optLong("id") ?: 0)
        val epoch = synchronized(this) {
            activeConversations[id] = (activeConversations[id] ?: 0) + 1
            _unread.value = _unread.value - id
            touch(context, id, System.currentTimeMillis() / 1000)
            accountEpoch
        }
        SteamSocialNotifications.cancel(context, id)
        val closed = AtomicBoolean(false)
        return AutoCloseable { if (closed.compareAndSet(false, true)) synchronized(this) {
            if (epoch == accountEpoch) {
                val remaining = (activeConversations[id] ?: 1) - 1
                if (remaining > 0) activeConversations[id] = remaining else activeConversations.remove(id)
            }
        } }
    }

    @Synchronized private fun append(context: Context, id: Long, text: String, self: Boolean, time: Long, ordinal: String = "", live: Boolean = false, image: Boolean = false) {
        if (id <= 0 || text.isBlank()) return
        val key = if (image) "image:${UUID.randomUUID()}" else "$time:$ordinal:$self:$text"
        var old = _messages.value[id].orEmpty()
        if (old.any { it.key == key }) return
        if (self) SteamChatContent.imageUrl(text)?.let { url ->
            val duplicate = old.firstOrNull { it.self && it.key.startsWith("image:") && SteamChatContent.imageUrl(it.text) == url }
            if (duplicate != null) old = old - duplicate
        }
        val all = _messages.value.toMutableMap()
        all[id] = (old + Message(key, text.take(16384), self, time)).sortedWith(compareBy<Message> { it.time }.thenBy { it.key.substringAfter(':').substringBefore(':').toLongOrNull() ?: 0 }).takeLast(200)
        if (all.size > 50) all.remove(all.keys.first { it != id })
        _messages.value = all
        if (live && !self && id !in activeConversations) _unread.value = _unread.value + (id to ((_unread.value[id] ?: 0) + 1).coerceAtMost(999))
        touch(context, id, time)
        if (live && !self && id !in activeConversations && enabled(context)) {
            SteamSocialNotifications.incoming(context, id, _friends.value.firstOrNull { it.id == id }?.name ?: id.toString(), text, _unread.value[id] ?: 1)
        }
    }

    fun history(context: Context, id: Long) {
        if (!canManage(context) || id <= 0 || !histories.add(id)) return
        val transport = SteamSession.session ?: run { histories.remove(id); return }
        SteamSession.work {
            try {
                if (!current(transport)) return@work
                val a = JSONArray(transport.getRecentMessages(id))
                if (!current(transport)) return@work
                for (i in 0 until a.length()) a.optJSONObject(i)?.let { append(context, id, it.optString("message"), it.optBoolean("fromSelf"), it.optLong("timestamp"), it.optString("ordinal")) }
            } catch (_: Exception) { status.value = uiStr(R.string.steam_social_action_failed) }
            finally { histories.remove(id) }
        }
    }

    fun send(context: Context, id: Long, text: String, onComplete: (Boolean) -> Unit = {}): Boolean {
        if (!canChat(context) || id <= 0 || text.isBlank() || text.length > 2048) return false
        if (SteamSession.gameActive) {
            val peer = socket ?: return false
            val delivery = Delivery(text, onComplete)
            synchronized(this) {
                if (pending.values.sumOf { it.size } >= 64) { status.value = uiStr(R.string.steam_social_wait_pending); return false }
                pending.getOrPut(id) { java.util.ArrayDeque() }.addLast(delivery)
            }
            io.execute { runCatching { check(socket === peer); command(peer, JSONObject().put("cmd", "chat_send").put("sid", id.toString()).put("text", text)) }.onFailure { closeGuest() } }
            main.postDelayed({ synchronized(this) { if (pending[id]?.contains(delivery) == true) closeGuest() } }, 30000)
        } else {
            val transport = SteamSession.session ?: return false
            SteamSession.work {
                val ok = runCatching {
                    check(current(transport))
                    val result = JSONObject(transport.sendFriendMessage(id, text) ?: error("send failed"))
                    check(current(transport) && result.has("serverTimestamp"))
                    append(context, id, text, true, result.optLong("serverTimestamp"), result.optString("ordinal"))
                }.isSuccess
                if (!ok) status.value = uiStr(R.string.steam_social_message_failed)
                main.post { onComplete(ok) }
            }
        }
        return true
    }

    fun sendImage(context: Context, id: Long, uri: Uri, onComplete: (Boolean) -> Unit) {
        nativeAction(context, R.string.steam_social_image_failed, onComplete) { transport ->
            val data = ByteArrayOutputStream()
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    check(data.size() + count <= 10 * 1024 * 1024) { "image size" }
                    data.write(buffer, 0, count)
                }
            } ?: error("image unavailable")
            val bytes = data.toByteArray()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val ext = when (bounds.outMimeType) { "image/png" -> "png"; "image/jpeg" -> "jpg"; "image/gif" -> "gif"; "image/webp" -> "webp"; else -> error("image format") }
            check(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 36_000_000)
            val saved = SteamCredentials.load(context) ?: error("signed out")
            check(saved.optLong("id") == accountId && current(transport))
            val url = transport.sendChatImage(id, saved.getString("token"), bytes, "image.$ext") ?: error("upload failed")
            check(current(transport) && SteamChatContent.webUrl(url) != null)
            // Steam commitfileupload sends to friend_steamid; do not send a second text message.
            append(context, id, "[img]$url[/img]", true, System.currentTimeMillis() / 1000, image = true)
            true
        }
    }

    fun addFriend(context: Context, id: Long, onComplete: (Boolean) -> Unit = {}) = nativeAction(context, onComplete = onComplete) { it.addFriend(id) }
    fun removeFriend(context: Context, id: Long, onComplete: (Boolean) -> Unit = {}) = nativeAction(context, onComplete = onComplete) { it.removeFriend(id) }
    fun inviteLink(context: Context, onComplete: (String?) -> Unit) {
        var link: String? = null
        nativeAction(context, onComplete = { onComplete(if (it) link else null) }) { transport ->
            val token = transport.createFriendInviteToken()?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{3,256}")) } ?: return@nativeAction false
            link = "https://s.team/p/$token"; true
        }
    }

    fun sendTyping(context: Context, id: Long) {
        if (!canManage(context)) return
        val now = SystemClock.elapsedRealtime()
        if (now - (lastTyping[id] ?: -5000) < 4000) return
        lastTyping[id] = now
        nativeAction(context) { it.sendFriendTyping(id) }
    }

    private fun nativeAction(context: Context, error: Int = R.string.steam_social_action_failed, onComplete: (Boolean) -> Unit = {}, action: (LudashiSteamSession) -> Boolean) {
        val transport = SteamSession.session
        if (!canManage(context) || transport == null) {
            status.value = uiStr(R.string.steam_social_connect_first); main.post { onComplete(false) }; return
        }
        SteamSession.work {
            val ok = runCatching { current(transport) && action(transport) && current(transport) }.getOrDefault(false)
            if (!ok) status.value = uiStr(error)
            main.post { onComplete(ok) }
            if (ok) appEvent(context)
        }
    }

    @Synchronized private fun command(peer: Socket, o: JSONObject) { val out = peer.getOutputStream(); out.write((o.toString() + "\n").toByteArray()); out.flush() }

    fun beginGuest(context: Context, env: EnvVars, appId: Int) {
        closeGuest()
        app = context.applicationContext
        bindAccount(context, SteamCredentials.load(context)?.optLong("id") ?: 0)
        _persona.value = Persona(savedPersona(context))
        val nonce = UUID.randomUUID().toString()
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 120000 }
        server = listener
        gameChatAvailable = false
        env.put("LUDASHI_AGENT_PORT", listener.localPort); env.put("LUDASHI_AGENT_NONCE", nonce)
        env.put("LUDASHI_AGENT_FRIENDS", if (enabled(context)) "1" else "0")
        status.value = uiStr(R.string.steam_social_relay_connecting)
        Thread({
            try {
                while (server === listener) {
                    val peer = listener.accept().apply { soTimeout = 3000 }
                    val input = peer.getInputStream().bufferedReader()
                    val hello = runCatching { JSONObject(readBounded(input) ?: "{}") }.getOrDefault(JSONObject())
                    if (hello.optString("ev") != "hello" || hello.optString("nonce") != nonce) { peer.close(); continue }
                    socket = peer; peer.soTimeout = 0; listener.close(); _relayConnected.value = enabled(context)
                    gameChatAvailable = enabled(context)
                    while (!peer.isClosed) {
                        val line = readBounded(input) ?: break
                        if (server !== listener) break
                        runCatching { event(context, appId, JSONObject(line)) }
                    }
                    break
                }
            } catch (_: Exception) { } finally {
                runCatching { listener.close() }
                if (server === listener) { closeGuest(); status.value = uiStr(R.string.steam_social_relay_disconnected) }
            }
        }, "SteamGuestEvents").apply { isDaemon = true }.start()
    }

    private fun readBounded(input: java.io.Reader): String? {
        val out = StringBuilder()
        while (out.length < 262144) { val c = input.read(); if (c < 0) return null; if (c == 10) return out.toString(); out.append(c.toChar()) }
        error("Oversized relay event")
    }

    private fun event(context: Context, appId: Int, o: JSONObject) {
        if (o.optString("ev") == "achievement") { SteamAchievements.surfaceUnlockPill(context, appId, o.optString("api")); return }
        if (!enabled(context)) return
        when (o.optString("ev")) {
            "friends" -> {
                val a = o.optJSONArray("list") ?: JSONArray(); val previous = _friends.value.associateBy { it.id }
                _friends.value = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { json -> friend(json, previous[json.optLong("sid")]) } }.sortedBy { it.name.lowercase() }
                status.value = ""
            }
            "persona" -> o.optJSONObject("friend")?.let { json -> friend(json, _friends.value.firstOrNull { it.id == json.optLong("sid") }) }?.let { friend ->
                _friends.value = (_friends.value.filter { it.id != friend.id } + friend).sortedBy { it.name.lowercase() }
            }
            "friends_relay" -> {
                _relayConnected.value = o.optString("state") == "live"
                gameChatAvailable = _relayConnected.value
                status.value = if (_relayConnected.value) "" else uiStr(R.string.steam_social_relay_unavailable)
            }
            "chat_in" -> append(context, o.optLong("sid"), o.optString("text"), false, o.optLong("ts"), live = true)
            "chat_sent" -> {
                val id = o.optLong("sid")
                val delivery = synchronized(this) { pending[id]?.pollFirst().also { if (pending[id]?.isEmpty() == true) pending.remove(id) } }
                val ok = o.optBoolean("ok") && delivery != null
                if (ok) append(context, id, delivery!!.text, true, o.optLong("ts", System.currentTimeMillis() / 1000)) else status.value = uiStr(R.string.steam_social_message_failed)
                delivery?.let { main.post { it.complete(ok) } }
            }
        }
    }

    @Synchronized fun reset() {
        closeGuest(); main.removeCallbacks(poll)
        app?.let { context -> _unread.value.keys.forEach { SteamSocialNotifications.cancel(context, it) } }
        _friends.value = emptyList(); _messages.value = emptyMap(); _unread.value = emptyMap(); _recent.value = emptyMap(); _typing.value = emptyMap()
        activeConversations.clear(); lastTyping.clear(); histories.clear(); accountId = 0; accountEpoch++
        requestedPersonas = null; requestedIds = emptySet(); appliedPersona = null; _persona.value = Persona(); status.value = ""
    }

    /** Forget transient state and account-specific social preferences on explicit logout. */
    @Synchronized fun clearAccount(context: Context, id: Long) {
        reset()
        if (id > 0) context.getSharedPreferences("steam-settings", 0).edit()
            .remove("account-status-$id").remove("social-conversations-$id").apply()
    }

    @JvmStatic @Synchronized fun closeGuest() {
        val old = server; server = null; gameChatAvailable = false; _relayConnected.value = false
        runCatching { socket?.close(); old?.close() }; socket = null
        pending.values.flatMap { it.toList() }.forEach { main.post { it.complete(false) } }; pending.clear()
    }
}
