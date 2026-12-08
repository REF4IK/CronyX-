package com.winlator.cmod.steam

import android.app.*
import android.content.*
import android.os.*
import com.winlator.cmod.R
import com.winlator.cmod.feature.stores.steam.ludashisteam.*
import com.winlator.cmod.ui.uiStr
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Owns the native session so navigation and screen rotation do not interrupt a download. */
class SteamService : Service() {
    private var ownerEpoch = 0L
    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        if (!SteamSettings.enabled(this)) { stopSelf(); return }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("steam", "Steam", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, SteamActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(NOTIFICATION_ID, Notification.Builder(this, "steam").setSmallIcon(R.drawable.logo)
            .setContentTitle("Steam").setContentText("Steam session active").setContentIntent(open).build())
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(SteamService::class.java) {
            val epoch = intent?.getLongExtra(OWNER_EPOCH, 0L) ?: 0L
            if (!SteamSettings.enabled(this) || epoch == 0L || epoch != requestedEpoch) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ownerEpoch = epoch
            SteamSession.open(applicationContext)
        }
        return START_NOT_STICKY
    }
    override fun onTaskRemoved(rootIntent: Intent?) {
        synchronized(SteamService::class.java) {
            if (ownerEpoch != 0L && ownerEpoch == requestedEpoch) shutdown(this)
        }
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        // stopService may finish after a new start request. Only its owner can close Steam.
        synchronized(SteamService::class.java) {
            if (ownerEpoch != 0L && ownerEpoch == requestedEpoch) {
                requestedEpoch = epochs.incrementAndGet()
                stopForeground(STOP_FOREGROUND_REMOVE)
                getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                SteamSession.close()
            }
        }
        super.onDestroy()
    }
    companion object {
        const val NOTIFICATION_ID = 310
        private const val OWNER_EPOCH = "steam_owner_epoch"
        private val epochs = java.util.concurrent.atomic.AtomicLong()
        @Volatile private var requestedEpoch = 0L
        @JvmStatic fun start(context: Context) {
            synchronized(SteamService::class.java) {
                if (!SteamSettings.enabled(context)) return
                val epoch = epochs.incrementAndGet()
                requestedEpoch = epoch
                context.startForegroundService(Intent(context, SteamService::class.java).putExtra(OWNER_EPOCH, epoch))
            }
        }
        @JvmStatic fun shutdown(context: Context) {
            synchronized(SteamService::class.java) {
                requestedEpoch = epochs.incrementAndGet()
                // Remove the visible notification before app exit can kill the process.
                context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                context.stopService(Intent(context, SteamService::class.java))
                SteamSession.close()
            }
        }
    }
}

object SteamSession {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile var session: LudashiSteamSession? = null
        private set
    @Volatile var status = "Connecting…"
        private set
    @Volatile var qrUrl = ""
        private set
    @Volatile var authRemoteInteraction = false
        private set
    @Volatile var library = "{}"
        private set
    @Volatile var downloading = false
        private set
    val guard = SteamGuardPrompt()
    @Volatile var connected = false
        private set
    @Volatile var signedIn = false
        private set
    @Volatile var signingIn = false
        private set
    @Volatile var downloadId = 0
        private set
    @Volatile var downloadName = ""
        private set
    @Volatile private var downloadMeter: SteamDownloadMeter? = null
    private val downloadQueue = SteamDownloadQueue()
    private val downloadGate = Any()
    private val downloadStopLock = java.util.concurrent.locks.ReentrantLock()
    private val downloadStopped = downloadStopLock.newCondition()
    private class GameHandoff(val generation: Int, val transport: LudashiSteamSession?) {
        var pending = true
        var completed = false
    }
    private var gameHandoff: GameHandoff? = null
    private var downloadQueueLoaded = false
    @Volatile private var activeDownloadSession: LudashiSteamSession? = null
    private val downloadWake = Runnable { work { pumpDownloads() } }
    internal fun downloadReading() = downloadMeter?.read(SystemClock.elapsedRealtime())
    @Volatile var downloadDone = 0L
        private set
    @Volatile var downloadTotal = 0L
        private set
    @Volatile private var authAttempt = 0
    private var ca = ""
    @Volatile private var activeCmUrl = ""
    private var app: Context? = null
    @Volatile var gameActive = false
        private set
    @Volatile private var generation = 0
    @Volatile private var sessionGeneration = 0
    @Volatile private var closing = true
    private val recovery = SteamSessionRecovery()
    @Volatile private var restoreDeadline = 0L
    @Volatile private var restoreStage = "Connecting to Steam"
    private val restoreWatch = object : Runnable {
        override fun run() {
            if (closing || gameActive || !restoring || restoreDeadline == 0L) return
            val remaining = (restoreDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            if (remaining == 0L) {
                recoveryBlocked = true; restoring = false
                status = "Steam restoration timed out. Retry connection."
                val timedOut = session
                work { if (session === timedOut) { session = null; timedOut?.setStateObserver(null); timedOut?.disconnect(); timedOut?.close(); connected = false; signedIn = false } }
                return
            }
            status = "$restoreStage • ${remaining / 1000}s remaining"
            main.postDelayed(this, 1000)
        }
    }
    private fun startRestoreDeadline() {
        restoreDeadline = SystemClock.elapsedRealtime() + 45_000
        main.removeCallbacks(restoreWatch); main.post(restoreWatch)
    }
    private fun ensurePolling() { main.removeCallbacks(poll); main.post(poll) }
    private fun restoreFailure(error: Exception) {
        restoring = false; recoveryBlocked = true
        status = "Steam connection failed: ${error.message ?: "unknown error"}. Retry connection."
    }
    @Volatile var savedAccount = false
        private set
    @Volatile var restoring = false
        private set
    @Volatile var authError = ""
        private set
    @Volatile private var recoveryBlocked = false
    private var nextTokenCheck = 0L
    private val librarySync = SteamLibrarySync()
    private val polling = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var licensesReceived = false
    @Volatile var libraryProgress = 0
        private set
    @Volatile var libraryLoading = true
        private set
    @Volatile var libraryError = ""
        private set
    private val poll = object : Runnable {
        override fun run() {
            if (closing || gameActive || app?.let { !SteamSettings.enabled(it) } == true) return
            if (polling.compareAndSet(false, true)) work {
                try {
                    if (closing || gameActive) return@work
                    var s = session
                    if (s != null && savedAccount && !recoveryBlocked) {
                        val now = SystemClock.elapsedRealtime()
                        recovery.observe(if (signedIn) 3 else if (connected) 2 else 0, now)
                        if (!signedIn && recovery.shouldRetry(now)) {
                            try { replaceSession(app ?: return@work) } catch (error: Exception) { restoreFailure(error) }
                            s = session
                        } else if (!signedIn && recovery.exhausted(now)) {
                            restoring = false
                            status = "Steam session could not be restored. Reconnect to try again."
                        }
                    }
                    if (s != null && signedIn) {
                        if (!downloading && !signingIn) maybeRenewRefreshToken(app ?: return@work, s)
                        SteamAchievements.syncPending(app ?: return@work)
                        val active = s
                        val wasLibraryLoading = libraryLoading
                        librarySync.step(object : SteamLibrarySync.Gateway {
                            override fun snapshot() = active.getLibrarySnapshotJson()
                            override fun packages(ids: List<Int>, tokens: List<Long>): Boolean {
                                if (!downloading) status = librarySync.message
                                return active.getPicsPackageInfo(ids, tokens)?.let { org.json.JSONArray(it).length() > 0 } ?: false
                            }
                            override fun apps(ids: List<Int>, tokens: List<Long>): Boolean {
                                if (!downloading) status = librarySync.message
                                return active.getPicsAppProductInfo(ids, tokens)?.let { org.json.JSONArray(it).length() > 0 } ?: false
                            }
                            override fun tokens(ids: List<Int>): Map<Int, Long> {
                                val json = active.getPicsAccessTokens(ids, emptyList()) ?: error("Steam access-token request timed out. Try again.")
                                val tokens = JSONObject(json).optJSONObject("appTokens") ?: return emptyMap()
                                return ids.mapNotNull { id -> tokens.optString(id.toString()).toULongOrNull()?.toLong()?.let { id to it } }.toMap()
                            }
                        }, licensesReceived, SystemClock.elapsedRealtime())
                        libraryProgress = librarySync.progress; libraryLoading = librarySync.loading; libraryError = librarySync.error
                        if (!downloading) status = librarySync.message
                        val snapshot = active.getLibrarySnapshotJson()
                        if (wasLibraryLoading && snapshot != library) {
                            val parsed = SteamLibrary.items(app ?: return@work, snapshot)
                            if (parsed.isNotEmpty() || (library == "{}" && !libraryLoading && libraryError.isEmpty())) {
                                library = snapshot
                                app?.let { File(it.filesDir, "steam-library-cache.json").writeText(snapshot) }
                            }
                        }
                    }
                } finally { polling.set(false) }
            }
            main.postDelayed(this, 3000)
        }
    }
    fun message(text: String) { status = text }
    fun work(action: () -> Unit) { worker.execute { try { action() } catch (e: Exception) { status = e.message ?: "Steam operation failed" } catch (e: LinkageError) { status = "Steam native library unavailable" } } }
    @Synchronized fun open(context: Context) {
        if (!SteamSettings.enabled(context) || gameActive) return
        app = context.applicationContext
        if (session != null && sessionGeneration == generation && !closing) { ensurePolling(); return }
        closing = false
        val current = ++generation
        work {
            if (current != generation || closing || gameActive) return@work
            recovery.reset(); recoveryBlocked = false; restoreDeadline = 0L
            ensurePolling()
            try {
                replaceSession(context.applicationContext)
                if (current == generation && !closing) downloadQueueSessionReady(context.applicationContext)
            } catch (error: Exception) { if (current == generation && !closing) restoreFailure(error) }
        }
    }
    // Always destroy the previous transport before another auth attempt. Keep the library cache.
    private fun replaceSession(context: Context, restoreSaved: Boolean = true) {
        val current = generation
        if (closing || gameActive) return
        if (!restoreSaved) recoveryBlocked = false
        val saved = if (restoreSaved) SteamCredentials.load(context) else null
        savedAccount = saved != null; restoring = savedAccount
        restoreStage = "Closing previous Steam connection"
        if (restoring && (restoreDeadline == 0L || recoveryBlocked)) startRestoreDeadline()
        val previous = session
        session = null
        pauseDownloadsForSessionChange()
        nextAuthAttempt(); guard.cancel(); signingIn = false; qrUrl = ""; authRemoteInteraction = false; connected = false; signedIn = false
        previous?.let { it.setStateObserver(null); it.cancelDownload(); it.cancelLogin(); it.disconnect(); it.close() }
        if (current != generation || closing || gameActive) return
        if (downloading) status = "Pausing download after session loss…"
        licensesReceived = false
        restoreStage = "Finding a Steam server"
        val libraryCache = File(context.filesDir, "steam-library-cache.json")
        if (saved != null && library == "{}") library = runCatching { libraryCache.readText() }.getOrDefault("{}")
        val cacheUsable = library != "{}" && runCatching { SteamLibrary.items(context, library).isNotEmpty() }.getOrDefault(false)
        val cacheFresh = cacheUsable && libraryCache.isFile &&
                System.currentTimeMillis() - libraryCache.lastModified() < 12L * 60 * 60 * 1000
        if (cacheFresh) {
            librarySync.markCached()
            libraryLoading = false; libraryProgress = 100; libraryError = ""
        } else {
            librarySync.reset()
            libraryLoading = true; libraryProgress = 0; libraryError = ""
        }
        ca = CaBundleExtractor.ensureBundle(context)
        check(ca.isNotEmpty()) { "No trusted CA bundle available" }
        if (current != generation || closing || gameActive) return
        val s = LudashiSteamSession()
        sessionGeneration = current
        session = s
        if (saved != null) recovery.began(SystemClock.elapsedRealtime())
        // appEvent applies the account's saved persona after logon, including Invisible.
        s.setAutoPersonaOnline(false)
        s.setCaBundlePath(ca)
        val connectionGate = SteamConnectionGate()
        s.setStateObserver(object : LudashiSteamStateObserver {
            override fun onStateChanged(state: Int) {
                connectionGate.observe(state)
                if (session !== s || current != generation || closing || recoveryBlocked || gameActive) return
                connected = state >= 2; signedIn = state == 3
                if (signedIn) {
                    SteamSocial.appEvent(context)
                    SteamUserData.onSignedIn(context)
                    signingIn = false; restoring = false; authError = ""; restoreDeadline = 0L
                    context.getSharedPreferences("steam-settings", 0).edit().putString("last-cm-url", activeCmUrl).apply()
                    downloadQueueSessionReady(context)
                }
                else if (savedAccount && !recoveryBlocked) restoring = true
                restoreStage = if (state >= 2) "Authenticating saved Steam account" else "Connecting to Steam server"
                status = if (!signedIn && savedAccount) restoreStage else
                    arrayOf("Disconnected", "Connecting…", "Connected — sign in to Steam", "Signed in — loading library…").getOrElse(state) { "Steam" }
            }
            override fun onClientMessage(emsg: Int, eresult: Int, body: ByteArray) {
                if (session !== s || current != generation || closing) return
                if (emsg in listOf(766, 767, 146, 147, 152)) SteamSocial.appEvent(context)
                if (emsg == 766) work { if (session === s && !gameActive) SteamUserData.capturePersona(context, s.getSelfPersona()) }
                if (emsg == 780) licensesReceived = true
                if (emsg == 751 || emsg == 757 || emsg == 5500) {
                    val code = SteamLogonResult.code(body, eresult)
                    if (code != null && code != 1) {
                        status = "Steam ended/refused the session (code $code)."
                        if (SteamLogonResult.requiresNewLogin(code)) {
                            recoveryBlocked = true; restoring = false; savedAccount = false; signedIn = false
                            authError = "Steam rejected the saved login (code $code). Sign in again."
                            work { if (session === s) { SteamCredentials.clear(context); replaceSession(context, false) } }
                        } else if (code == 84) {
                            recoveryBlocked = true; restoring = false
                            status = "Steam is limiting sign-in attempts. Wait before reconnecting."
                        }
                    }
                }
            }
        })
        val cachedUrl = context.getSharedPreferences("steam-settings", 0).getString("last-cm-url", "").orEmpty()
        val url = if (recovery.attemptNumber == 1 && cachedUrl.startsWith("wss://")) cachedUrl else LudashiSteamSession.pickCmUrl(ca)
        if (current != generation || closing || gameActive || recoveryBlocked) {
            if (session === s) session = null
            s.setStateObserver(null); s.cancelLogin(); s.disconnect(); s.close()
            return
        }
        activeCmUrl = url
        restoreStage = "Connecting to Steam server"
        check(url.startsWith("wss://")) { "Could not locate a Steam server" }
        check(s.connect(url)) { "Steam connection failed" }
        if (saved != null) {
            check(connectionGate.awaitConnected(10_000) && current == generation && !closing && !gameActive && !recoveryBlocked) { "Steam transport did not become ready. Retry connection." }
            restoreStage = "Authenticating saved Steam account"
            // Refresh-token logon identifies the account by SteamID64; QR may omit account_name.
            if (s.state() != 3) check(s.logonWithRefreshToken(saved.getString("token"), saved.getString("account"), saved.getLong("id"))) { "Saved Steam login could not start. Reconnect to retry." }
        }
    }
    @Synchronized private fun nextAuthAttempt() = ++authAttempt
    private fun currentAuth(s: LudashiSteamSession, attempt: Int) =
        session === s && attempt == authAttempt && sessionGeneration == generation && !closing && !gameActive

    @Synchronized fun login(username: String, password: String, persistentSession: Boolean = true) {
        if (closing || gameActive || app?.let { !SteamSettings.enabled(it) } != false) return
        if (signingIn || username.isBlank() || password.isEmpty()) return
        SteamSocial.reset()
        val attempt = nextAuthAttempt()
        signingIn = true; authError = ""; qrUrl = ""; authRemoteInteraction = false; recoveryBlocked = false
        work {
            if (attempt != authAttempt || closing || gameActive) return@work
            try {
                val context = app ?: error("Steam is starting")
                val s = session ?: error("Steam is starting")
                check(!downloading && s.state() == 2) { "Wait for the Steam connection before signing in" }
                guard.cancel(); s.cancelLogin()
                status = "Signing in…"
                s.startLoginWithCredentials(username.trim(), password, persistentSession, object : LudashiAuthenticator {
                    override fun acceptDeviceConfirmation(): java.util.concurrent.CompletableFuture<Boolean> {
                        if (!currentAuth(s, attempt)) return java.util.concurrent.CompletableFuture.completedFuture(false)
                        status = "Approve this sign-in in your Steam mobile app"
                        return java.util.concurrent.CompletableFuture.completedFuture(true)
                    }
                    override fun getDeviceCode(previousCodeWasIncorrect: Boolean) = if (!currentAuth(s, attempt)) java.util.concurrent.CompletableFuture.completedFuture("") else guard.request(
                        if (previousCodeWasIncorrect) "Incorrect code. Enter a new Steam Guard code" else "Enter your Steam Guard code")
                    override fun getEmailCode(email: String?, previousCodeWasIncorrect: Boolean) = if (!currentAuth(s, attempt)) java.util.concurrent.CompletableFuture.completedFuture("") else guard.request(
                        if (previousCodeWasIncorrect) "Incorrect code. Enter the new email code" else "Enter the Steam Guard code sent to ${email ?: "your email"}")
                }, authCallback(context, s, attempt, persistentSession, username.trim())
                )
            } catch (e: Exception) {
                if (attempt == authAttempt && !closing) {
                    signingIn = false; authError = e.message ?: uiStr(R.string.steam_auth_failed); status = authError
                }
            }
        }
    }
    private fun authCallback(context: Context, s: LudashiSteamSession, attempt: Int,
        persistentSession: Boolean, fallbackAccount: String = ""): LudashiAuthCallback = LudashiAuthCallback { result ->
        if (!currentAuth(s, attempt)) return@LudashiAuthCallback
        if (result.success && result.refreshToken.isNotBlank()) work {
            if (!currentAuth(s, attempt)) return@work
            try {
                val steamId = SteamAuthTokens.resolveSteamId(result.steamId, result.refreshToken, result.accessToken)
                    ?: error(uiStr(R.string.steam_auth_invalid_identity))
                val account = result.accountName.ifBlank { fallbackAccount }
                synchronized(SteamSession) {
                    if (!currentAuth(s, attempt)) return@work
                    SteamCredentials.save(context, account, result.refreshToken, steamId, persistentSession)
                    guard.cancel(); qrUrl = ""; savedAccount = true; restoring = true
                    authRemoteInteraction = result.hadRemoteInteraction || authRemoteInteraction
                    restoreStage = "Authenticating Steam account"; startRestoreDeadline()
                    recovery.reset(); recovery.began(SystemClock.elapsedRealtime())
                    nextTokenCheck = 0L
                }
                if (currentAuth(s, attempt)) check(s.logonWithRefreshToken(result.refreshToken, account, steamId)) { "Steam logon failed" }
            } catch (error: Exception) {
                if (currentAuth(s, attempt)) {
                    authError = error.message ?: uiStr(R.string.steam_auth_failed); status = authError
                    qrUrl = ""; guard.cancel()
                }
            } finally { if (currentAuth(s, attempt)) signingIn = false }
        } else if (!result.success && result.hadRemoteInteraction && result.errorMessage.isBlank() && result.errorCode in 0..2) {
            // Native QR emits a tokenless update with its default EResult before final approval.
            authRemoteInteraction = true
            status = uiStr(R.string.steam_auth_qr_scanned_help)
        } else {
            signingIn = false; qrUrl = ""; guard.cancel()
            authError = result.errorMessage.ifBlank { uiStr(R.string.steam_auth_failed) }
            status = authError
            // Auth jobs that timed out must not be retried on the same CM transport.
            work { if (currentAuth(s, attempt)) replaceSession(context, false) }
        }
    }
    @Synchronized fun loginQr(persistentSession: Boolean = true) {
        if (closing || gameActive || signingIn || app?.let { !SteamSettings.enabled(it) } != false) return
        val attempt = nextAuthAttempt()
        signingIn = true; authError = ""; qrUrl = ""; authRemoteInteraction = false; recoveryBlocked = false
        SteamSocial.reset()
        work {
            if (attempt != authAttempt || closing || gameActive) return@work
            try {
                val context = app ?: error("Steam is starting")
                val s = session ?: error("Steam is starting")
                check(!downloading && s.state() == 2) { "Wait for the Steam connection before signing in" }
                guard.cancel(); s.cancelLogin()
                status = "Scan the QR code with the Steam mobile app"
                s.startLoginWithQr(LudashiQrCallback { url ->
                    if (currentAuth(s, attempt)) qrUrl = url
                }, authCallback(context, s, attempt, persistentSession))
            } catch (error: Exception) {
                if (attempt == authAttempt && !closing) {
                    signingIn = false; qrUrl = ""; authError = error.message ?: uiStr(R.string.steam_auth_failed); status = authError
                }
            }
        }
    }
    fun retryLibrary() = work {
        check(!gameActive && app?.let { SteamSettings.enabled(it) } == true) { "Steam is disabled or paused for a running game" }
        librarySync.reset(); libraryLoading = true; libraryProgress = 0; libraryError = ""
        status = "Reloading Steam library…"
    }
    fun reconnect() {
        check(!gameActive) { "Exit the running game before reconnecting the app's Steam session" }
        val context = app ?: return
        check(SteamSettings.enabled(context)) { "Steam is disabled" }
        SteamService.start(context)
        val current = synchronized(this) {
            closing = false; connected = false; signedIn = false
            ++generation
        }
        work {
            if (current != generation || closing || gameActive) return@work
            recovery.reset(); recoveryBlocked = false; restoreDeadline = 0L
            ensurePolling()
            try { replaceSession(context) } catch (error: Exception) { if (current == generation && !closing) restoreFailure(error) }
        }
    }
    @Synchronized fun cancelLogin() {
        val attempt = nextAuthAttempt()
        val s = session
        guard.cancel(); signingIn = false; qrUrl = ""; authRemoteInteraction = false
        work {
            s?.cancelLogin()
            if (attempt == authAttempt && !closing) status = "Sign-in cancelled"
        }
    }
    private fun maybeRenewRefreshToken(context: Context, s: LudashiSteamSession) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextTokenCheck || session !== s || closing || gameActive) return
        nextTokenCheck = now + 60L * 60 * 1000
        val saved = SteamCredentials.load(context) ?: return
        if (!saved.optBoolean("persistent", true)) return
        val token = saved.getString("token")
        if (!SteamAuthTokens.needsRenewal(token, System.currentTimeMillis())) return
        val id = saved.getLong("id")
        // Renewal failure leaves the current usable token intact; the next tick can retry.
        val fresh = runCatching { s.renewRefreshToken(token, id, timeoutMs = 5_000) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        if (SteamAuthTokens.resolveSteamId(0L, fresh) != id) return
        synchronized(SteamSession) {
            if (session !== s || closing || gameActive || SteamCredentials.load(context)?.optString("token") != token) return
            runCatching { SteamCredentials.save(context, saved.optString("account"), fresh, id, true) }
        }
    }
    fun info(id: Int): JSONObject {
        val raw = session?.getPicsAppInfo(id) ?: error("No Steam metadata for $id")
        return JSONObject(raw).getJSONObject("appinfo")
    }
    fun install(id: Int) = enqueueDownload(id, SteamDownloadOperation.INSTALL, false, null)
    fun install(id: Int, forceVerify: Boolean, selectedDlcDepots: Set<Int>? = null) =
        enqueueDownload(id, if (forceVerify) SteamDownloadOperation.VERIFY else SteamDownloadOperation.INSTALL, forceVerify, selectedDlcDepots)
    fun verify(id: Int) = enqueueDownload(id, SteamDownloadOperation.VERIFY, true, null, requireInstalled = true)
    fun update(id: Int) = enqueueDownload(id, SteamDownloadOperation.UPDATE, false, null)
    fun resume(id: Int) = work {
        val context = app ?: error("Steam is starting")
        loadDownloads(context)
        check(!gameActive && SteamSettings.enabled(context)) { context.getString(R.string.steam_download_connect_enable_idle) }
        check(downloadQueue.item(id)?.request?.accountId == downloadAccount(context)) { context.getString(R.string.steam_download_connect_account_required) }
        if (downloadQueue.resume(id)) saveDownloads(context)
        pumpDownloads()
    }
    fun downloadQueueSnapshot(): List<SteamDownloadQueueItem> = downloadQueue.snapshot()
    fun hasActiveDownload(): Boolean = downloadQueue.active() != null || downloading

    /** Move/uninstall and enqueue share this gate, including before the journal is restored. */
    internal fun requireInstallationTaskIdle(context: Context, id: Int, reserve: () -> Unit = {}) = synchronized(downloadGate) {
        check(!hasActiveDownload()) { context.getString(R.string.steam_install_pending_task) }
        check(downloadQueue.snapshot().none { it.id == id } &&
            (downloadQueueLoaded || SteamDownloadJournal.load(context).none { it.id == id })) {
            context.getString(R.string.steam_install_pending_task)
        }
        reserve()
    }

    /** Lifecycle calls this after opening and after sign-in; it is safe before the account is ready. */
    fun downloadQueueSessionReady(context: Context) = work {
        loadDownloads(context.applicationContext)
        pumpDownloads()
    }
    /** Mark the operation paused before the transport/generation is replaced or closed. */
    fun pauseDownloadsForSessionChange() {
        synchronized(downloadGate) { downloadQueue.pauseAll() }
        main.removeCallbacks(downloadWake)
        activeDownloadSession?.cancelDownload()
        work { app?.let { saveDownloads(it) } }
    }
    private fun downloadAccount(context: Context): Long = SteamCredentials.load(context)?.optLong("id") ?: 0L
    private fun loadDownloads(context: Context) {
        synchronized(downloadGate) {
            if (downloadQueueLoaded) return
            downloadQueue.restore(SteamDownloadJournal.load(context))
            downloadQueueLoaded = true
            reflectDownloads()
        }
    }
    private fun saveDownloads(context: Context) = SteamDownloadJournal.save(context, downloadQueue.snapshot())
    private fun reflectDownloads() {
        val items = downloadQueue.snapshot()
        val item = items.firstOrNull { it.active } ?: items.firstOrNull { it.id == downloadId } ?: items.firstOrNull()
        downloadId = item?.id ?: 0; downloadName = item?.request?.name.orEmpty()
        downloadDone = item?.done ?: 0; downloadTotal = item?.total ?: 0
        downloading = items.any { it.active }
        if (!downloading) downloadMeter = null
    }
    private fun enqueueDownload(id: Int, operation: SteamDownloadOperation, forceVerify: Boolean, selectedDlc: Set<Int>?, requireInstalled: Boolean = false) = work {
        require(id > 0)
        val context = app ?: error("Steam is starting")
        check(SteamSettings.enabled(context) && !closing && !gameActive) { "Steam is disabled or paused for a game" }
        check(!SteamNativeCloud.busy) { context.getString(R.string.steam_download_connect_cloud_busy) }
        check(!SteamInstallMove.busy && !SteamWorkshop.busy) { context.getString(R.string.steam_download_connect_content_busy) }
        val (transport, current, account) = synchronized(SteamSession) {
            val transport = session ?: error("Sign in first")
            val account = downloadAccount(context)
            check(signedIn && transport.state() == 3 && account > 0) { "Sign in first" }
            Triple(transport, generation, account)
        }
        loadDownloads(context)
        if (downloadQueue.item(id) != null) {
            // Legacy install(id) also resumes, without replacing a paused verify/DLC selection.
            downloadQueue.resume(id); saveDownloads(context); pumpDownloads(); return@work
        }
        val installed = SteamStorage.installed(context, id)
        if (operation == SteamDownloadOperation.UPDATE || requireInstalled) check(installed) { context.getString(R.string.steam_download_connect_install_first) }
        // Capture the installed location before any blocking metadata/license resolution.
        // A move that completes during that work must not silently retarget the request.
        val installedInfo = if (installed) SteamGames.info(context, id) else null
        val installedDirectory = installedInfo?.let { SteamStorage.directory(context, it).canonicalPath }
        val metadata = JSONObject(transport.getPicsAppInfo(id)
            ?: error(context.getString(R.string.steam_download_connect_session_changed))).getJSONObject("appinfo")
        val name = SteamCatalog.installName(metadata)
        val record = installedInfo?.takeIf { operation == SteamDownloadOperation.VERIFY }
        val branch = record?.optString("ludashiInstallBranch")?.takeIf { it.isNotBlank() } ?: SteamInstallOptions.branch(context, id)
        val language = record?.optString("ludashiInstallLanguage")?.takeIf { it.isNotBlank() } ?: SteamInstallOptions.language(context, id)
        val selection = selectedDlc ?: record?.let { SteamInstallOptions.recordedDlc(it) } ?: SteamInstallOptions.selectedDlc(context, id)
        val depots = SteamInstallOptions.depots(context, id, metadata, branch, language, selection)
        val request = SteamDownloadRequest(id, account, name, installedDirectory ?: SteamStorage.download(context, id, name).canonicalPath,
            metadata.toString(), branch, language, forceVerify, installed,
            if (installed && operation == SteamDownloadOperation.INSTALL) SteamDownloadOperation.UPDATE else operation,
            depots.map { SteamDownloadDepot(it.id, it.manifest, it.size, it.appId, it.branch, it.dlcAppId) }, selection)
        synchronized(SteamSession) {
            synchronized(downloadGate) {
                check(SteamSettings.enabled(context) && !closing && !gameActive) { "Steam is disabled or paused for a game" }
                check(!SteamNativeCloud.busy) { context.getString(R.string.steam_download_connect_cloud_busy) }
                check(!SteamInstallMove.busy && !SteamWorkshop.busy) { context.getString(R.string.steam_download_connect_content_busy) }
                check(session === transport && generation == current && signedIn && transport.state() == 3 && downloadAccount(context) == account) {
                    context.getString(R.string.steam_download_connect_session_changed)
                }
                check(installed == SteamStorage.installed(context, id) && request.directory == SteamStorage.download(context, id, name).canonicalPath) {
                    context.getString(R.string.steam_download_connect_install_changed)
                }
                check(downloadQueue.snapshot().none { File(it.request.directory).canonicalPath == request.directory }) {
                    context.getString(R.string.steam_download_connect_shared_queue)
                }
                downloadQueue.enqueue(request)
            }
        }
        saveDownloads(context)
        reflectDownloads()
        pumpDownloads()
    }
    /** Runs only on worker; claiming and game launch share a gate to prevent a launch/start race. */
    private fun pumpDownloads() {
        val context = app ?: return
        if (!downloadQueueLoaded) return
        main.removeCallbacks(downloadWake)
        val s = session
        val current = generation
        val run = synchronized(downloadGate) {
            downloadQueue.claimNext(!closing && SteamSettings.enabled(context) && !gameActive && !SteamNativeCloud.busy && !SteamInstallMove.busy && !SteamWorkshop.busy && signedIn && s?.state() == 3,
                downloadAccount(context))?.also { activeDownloadSession = s; reflectDownloads() }
        }
        if (run == null) {
            if (!closing && !gameActive && downloadQueue.snapshot().any { it.state == SteamDownloadState.QUEUED }) main.postDelayed(downloadWake, 1000)
            return
        }
        val request = run.request
        val dir = File(request.directory)
        val groups = request.depots.groupBy { (it.appId.takeIf { owner -> owner > 0 } ?: request.id) to it.branch }.values.toList()
        val meter = SteamDownloadMeter(groups.flatten().map { it.id }, request.depots.associate { it.id to it.size })
        downloadMeter = meter
        status = context.getString(R.string.steam_download_connect_running, request.name)
        try {
            saveDownloads(context)
            check(s != null && session === s && current == generation && !closing && !gameActive) { context.getString(R.string.steam_download_connect_session_changed) }
            check(request.installedBefore == SteamStorage.installed(context, request.id)) { context.getString(R.string.steam_download_connect_install_changed) }
            SteamStorage.validateDownload(context, request.id, request.name, dir)
            SteamGoldberg.restore(dir); SteamGoldberg.invalidate(dir)
            startDownloadGroup(context, run, s, current, meter, groups, 0)
        } catch (error: Exception) {
            finishDownload(context, run, s, current, false, error.message ?: context.getString(R.string.steam_download_connect_failed))
        } catch (error: LinkageError) {
            finishDownload(context, run, s, current, false, "Steam native library unavailable")
        }
    }
    private fun startDownloadGroup(context: Context, run: SteamDownloadRun, s: LudashiSteamSession, current: Int,
        meter: SteamDownloadMeter, groups: List<List<SteamDownloadDepot>>, index: Int) {
        if (index == groups.size) { finishDownload(context, run, s, current, true, ""); return }
        val request = run.request
        val group = groups[index]
        val completedBefore = groups.take(index).sumOf { it.size }
        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            synchronized(downloadGate) {
                // Native resets its cancel flag on entry. A lifecycle pause must happen before
                // this check or after downloadApp(), so its cancellation cannot be overwritten.
                if (closing || gameActive || session !== s || generation != current || !signedIn || downloadQueue.item(request.id)?.state != SteamDownloadState.RUNNING) {
                    finishDownload(context, run, s, current, false, "", interrupted = true)
                    return
                }
                if (SteamNativeCloud.busy || SteamInstallMove.busy || SteamWorkshop.busy) {
                    downloadQueue.stop(request.id, discard = false)
                    finishDownload(context, run, s, current, false, "", interrupted = true)
                    return
                }
                s.downloadApp(group.first().appId.takeIf { it > 0 } ?: request.id, group.map { it.id }.toIntArray(), group.map { it.manifest }.toLongArray(),
                    group.first().branch, request.directory, request.forceVerify, ca, SteamDownloadSettings.network(SteamDownloadSettings.tier(context)), object : LudashiDownloadListener {
                        override fun onProgress(depotId: Int, depotDone: Long, depotTotal: Long, depotsDone: Int, depotsTotal: Int, verifying: Boolean) {
                            if (completed.get() || session !== s || generation != current || !signedIn || downloadQueue.active()?.token != run.token) return
                            meter.update(depotId, depotDone, depotTotal, completedBefore + depotsDone, verifying, SystemClock.elapsedRealtime())
                            val reading = meter.read(SystemClock.elapsedRealtime())
                            downloadQueue.progress(run, reading.done, reading.total)
                            downloadDone = reading.done; downloadTotal = reading.total
                        }
                        override fun onComplete(success: Boolean, error: String, bytesWritten: Long, depotsCompleted: Int, depotsSkipped: Int) {
                            if (!completed.compareAndSet(false, true)) return
                            work {
                                if (downloadQueue.active()?.token != run.token) return@work
                                val allDepots = depotsCompleted + depotsSkipped == group.size
                                if (success && allDepots) {
                                    meter.complete(group.map { it.id })
                                    val reading = meter.read(SystemClock.elapsedRealtime())
                                    downloadQueue.progress(run, reading.done, reading.total)
                                    startDownloadGroup(context, run, s, current, meter, groups, index + 1)
                                } else finishDownload(context, run, s, current, false, if (success) context.getString(R.string.steam_download_connect_depot_denied) else error)
                            }
                        }
                    }, SteamDownloadSettings.processing(SteamDownloadSettings.tier(context)))
            }
        } catch (error: Exception) { finishDownload(context, run, s, current, false, error.message ?: context.getString(R.string.steam_download_connect_failed)) }
        catch (error: LinkageError) { finishDownload(context, run, s, current, false, "Steam native library unavailable") }
    }
    private fun refreshedDownload(context: Context, request: SteamDownloadRequest, s: LudashiSteamSession): SteamDownloadRequest {
        if (!request.installedBefore && request.operation != SteamDownloadOperation.VERIFY) return request
        val fresh = s.getPicsAppInfo(request.id)?.let { JSONObject(it).getJSONObject("appinfo") }
            ?: error(context.getString(R.string.steam_download_connect_refresh_failed))
        val depots = SteamInstallOptions.depots(context, request.id, fresh, request.branch, request.language, request.selectedDlcDepots)
        val expected = request.depots.map { listOf(it.id.toString(), it.manifest.toULong().toString(), (it.appId.takeIf { id -> id > 0 } ?: request.id).toString(), it.branch, it.dlcAppId.toString()) }.toSet()
        val refreshed = depots.map { listOf(it.id.toString(), it.manifest.toULong().toString(), (it.appId.takeIf { id -> id > 0 } ?: request.id).toString(), it.branch, it.dlcAppId.toString()) }.toSet()
        check(expected == refreshed) { context.getString(R.string.steam_download_connect_manifests_changed) }
        return request.copy(metadata = fresh.toString())
    }
    private fun finishDownload(context: Context, run: SteamDownloadRun, s: LudashiSteamSession?, current: Int, success: Boolean, error: String, interrupted: Boolean = false) {
        var result = downloadQueue.result(run, success, interrupted || session !== s || current != generation || closing || !signedIn || gameActive) ?: return
        var failure = error
        val request = run.request
        try {
            when (result) {
                SteamDownloadResult.SUCCESS -> {
                    val refreshed = refreshedDownload(context, request, s ?: error("Steam disconnected"))
                    synchronized(SteamSession) {
                        synchronized(downloadGate) {
                            result = downloadQueue.result(run, true, session !== s || current != generation || closing || !signedIn || gameActive) ?: return
                            if (result == SteamDownloadResult.SUCCESS) {
                                SteamStorage.commitDownload(context, refreshed)
                                // Publication is the terminal success point. A later cancel
                                // cannot convert an already published installation into a pause.
                                downloadQueue.finish(run, SteamDownloadResult.SUCCESS)
                            }
                        }
                    }
                    if (result == SteamDownloadResult.SUCCESS) {
                        runCatching {
                            File(request.directory).walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                                .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.name.endsWith(".ludashi-original") }.forEach { it.delete() }
                        }
                        main.post { SteamGames.changed() }
                    } else if (result == SteamDownloadResult.DISCARDED) discardDownloadFiles(context, request)
                }
                SteamDownloadResult.DISCARDED -> discardDownloadFiles(context, request)
                else -> Unit
            }
        } catch (commitError: Exception) {
            result = downloadQueue.result(run, false, session !== s || current != generation || closing || !signedIn || gameActive) ?: SteamDownloadResult.FAILED
            failure = commitError.message ?: context.getString(R.string.steam_download_connect_finish_failed)
            if (result == SteamDownloadResult.DISCARDED) runCatching { discardDownloadFiles(context, request) }.onFailure {
                result = SteamDownloadResult.FAILED; failure = it.message ?: failure
            }
        } finally {
            synchronized(downloadGate) {
                downloadQueue.finish(run, result, failure)
                activeDownloadSession = null
                reflectDownloads()
            }
            downloadStopLock.lock()
            try { downloadStopped.signalAll() } finally { downloadStopLock.unlock() }
            status = when (result) {
                SteamDownloadResult.SUCCESS -> context.getString(R.string.steam_download_connect_complete, request.name)
                SteamDownloadResult.DISCARDED -> context.getString(if (request.installedBefore) R.string.steam_download_connect_cancel_kept else R.string.steam_download_cancelled)
                SteamDownloadResult.PAUSED -> context.getString(R.string.steam_download_connect_paused, request.name)
                SteamDownloadResult.FAILED -> context.getString(R.string.steam_download_connect_failure, failure)
            }
            try { saveDownloads(context) } finally { pumpDownloads() }
        }
    }
    private fun discardDownloadFiles(context: Context, request: SteamDownloadRequest) {
        // A cancelled update/verify always keeps the installation and its previous record.
        if (!request.installedBefore && !SteamStorage.installed(context, request.id)) SteamStorage.removePending(context, request.id, request.name)
    }
    fun cancel(discard: Boolean = false) = cancel(downloadQueue.active()?.request?.id ?: downloadId, discard)
    fun pause(id: Int) = cancel(id, false)
    fun cancel(id: Int, discard: Boolean = true) {
        var item: SteamDownloadQueueItem? = null
        var removed: SteamDownloadRequest? = null
        synchronized(downloadGate) {
            item = downloadQueue.item(id)
            removed = downloadQueue.stop(id, discard)
            if (item?.active == true) activeDownloadSession?.cancelDownload()
            reflectDownloads()
        }
        if (item == null) return
        work {
            val context = app ?: error("Steam is starting")
            loadDownloads(context)
            if (removed != null) {
                try { discardDownloadFiles(context, removed!!) }
                catch (error: Exception) {
                    downloadQueue.recover(SteamDownloadQueueItem(removed!!, SteamDownloadState.FAILED, error.message.orEmpty()))
                    throw error
                }
            }
            saveDownloads(context); pumpDownloads()
        }
    }
    fun discardPaused(id: Int) = cancel(id, true)
    private fun awaitDownloadStopped(timeoutMs: Long): Boolean {
        var remaining = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        downloadStopLock.lock()
        try {
            while (downloadQueue.active() != null) {
                if (remaining <= 0L) return false
                remaining = downloadStopped.awaitNanos(remaining)
            }
            return true
        } finally { downloadStopLock.unlock() }
    }
    /** All ordinary runtimes, including the container desktop, suspend app Steam work. */
    @JvmStatic fun pauseForCustomGame(context: Context): Boolean {
        check(!SteamNativeCloud.busy) { "Wait for Steam Cloud sync to finish before entering the container" }
        check(!SteamInstallMove.busy && !SteamWorkshop.busy) { context.getString(R.string.steam_download_connect_content_busy) }
        if (hasActiveDownload()) {
            pauseDownloadsForSessionChange()
            check(awaitDownloadStopped(20_000)) { context.getString(R.string.steam_download_connect_pause_timeout) }
        }
        if (app == null || closing || !SteamSettings.enabled(context) || gameActive) return false
        SteamSocial.status.value = com.winlator.cmod.ui.uiStr(com.winlator.cmod.R.string.steam_friends_empty)
        beginGame(context)
        return true
    }
    @JvmStatic fun beginGame(context: Context) {
        check(SteamSettings.enabled(context)) { "Steam is disabled in Steam / Stores settings" }
        check(!SteamNativeCloud.busy) { "Wait for Steam Cloud sync to finish" }
        check(!SteamInstallMove.busy && !SteamWorkshop.busy) { context.getString(R.string.steam_download_connect_content_busy) }
        val owner = synchronized(SteamSession) {
            synchronized(downloadGate) {
                check(!hasActiveDownload() && !gameActive) { context.getString(R.string.steam_download_connect_pause_before_game) }
                GameHandoff(generation, session).also { gameHandoff = it; gameActive = true }
            }
        }
        main.removeCallbacks(downloadWake)
        val ready = java.util.concurrent.CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        var accepted = false
        try {
            work {
                try {
                    val claimed = synchronized(SteamSession) {
                        synchronized(downloadGate) {
                            if (!ownsGameHandoff(owner) || session !== owner.transport) false else {
                                recoveryBlocked = true; restoring = false; signingIn = false
                                main.removeCallbacks(poll); main.removeCallbacks(restoreWatch)
                                session = null; connected = false; signedIn = false
                                true
                            }
                        }
                    }
                    if (!claimed) return@work
                    // Only this captured transport can be closed after a timeout or reconnect.
                    // Keep native teardown outside the ownership locks so timeout can revoke it.
                    try { owner.transport?.let { it.setStateObserver(null); it.cancelLogin(); it.logOffAndDisconnect() } }
                    finally { owner.transport?.close() }
                    synchronized(SteamSession) {
                        synchronized(downloadGate) {
                            if (ownsGameHandoff(owner) && session == null) {
                                owner.completed = true
                                status = "Steam app session paused while the game runs"
                            }
                        }
                    }
                } catch (e: Exception) { failure.set(e) }
                catch (e: LinkageError) { failure.set(e) }
                finally { ready.countDown() }
            }
            check(ready.await(15, java.util.concurrent.TimeUnit.SECONDS)) {
                "Could not pause the Steam session in time. Retry after the current request finishes."
            }
            synchronized(SteamSession) {
                synchronized(downloadGate) {
                    failure.get()?.let { error("Could not hand off the Steam session: ${it.message}") }
                    check(ownsGameHandoff(owner) && owner.completed && session == null) {
                        context.getString(R.string.steam_download_connect_session_changed)
                    }
                    owner.pending = false
                    accepted = true
                }
            }
        } finally {
            // Includes interrupted awaits. An earlier attempt cannot release a newer game's gate.
            if (!accepted) releaseGameHandoff(context, owner)
        }
    }
    /** Called with SteamSession and downloadGate held, in that order. */
    private fun ownsGameHandoff(owner: GameHandoff) =
        gameHandoff === owner && owner.pending && gameActive && generation == owner.generation

    private fun releaseGameHandoff(context: Context, owner: GameHandoff) {
        synchronized(SteamSession) {
            synchronized(downloadGate) {
                if (gameHandoff !== owner || !owner.pending) return
                owner.pending = false; gameHandoff = null; gameActive = false
            }
        }
        work {
            synchronized(SteamSession) {
                if (gameHandoff != null || gameActive || closing || generation != owner.generation) return@work
                // Restore polling/transport only if no newer lifecycle or launch owns Steam.
                open(context)
                downloadQueueSessionReady(context)
            }
        }
    }
    @JvmStatic fun endGame(context: Context) {
        if (!gameActive) return
        gameActive = false
        if (SteamSettings.enabled(context) && SteamCredentials.load(context) != null) {
            SteamService.start(context)
            open(context)
        }
    }
    @Synchronized fun close() {
        closing = true; savedAccount = false; restoring = false; recoveryBlocked = true
        val closedGeneration = ++generation
        nextAuthAttempt(); guard.cancel(); signingIn = false; qrUrl = ""; authRemoteInteraction = false; signedIn = false; connected = false
        SteamCredentials.endSession()
        pauseDownloadsForSessionChange()
        main.removeCallbacks(poll); main.removeCallbacks(restoreWatch)
        restoreDeadline = 0L
        work {
            if (sessionGeneration < closedGeneration) {
                val old = session; session = null
                old?.let { it.setStateObserver(null); it.cancelDownload(); it.cancelLogin(); it.logOffAndDisconnect(); it.close() }
            }
            if (generation != closedGeneration) return@work
            librarySync.reset(); licensesReceived = false; libraryLoading = true; libraryProgress = 0; libraryError = ""
            library = "{}"; qrUrl = ""; authRemoteInteraction = false; downloading = false; status = "Disconnected"
        }
    }
    fun signOut(context: Context) {
        val previousAccount = SteamCredentials.load(context)?.optLong("id") ?: 0L
        close()
        SteamCredentials.clear(context)
        SteamUserData.onAccountChanged()
        library = "{}"; authError = ""
        work {
            SteamSocial.clearAccount(context, previousAccount)
            SteamUserData.clearAccount(context, previousAccount)
            library = "{}"; librarySync.reset(); licensesReceived = false
            libraryLoading = true; libraryProgress = 0; libraryError = ""
            File(context.filesDir, "steam-library-cache.json").delete()
        }
        SteamService.start(context)
    }
}
