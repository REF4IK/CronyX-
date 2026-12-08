package com.winlator.cmod.steam

enum class SteamDownloadOperation { INSTALL, UPDATE, VERIFY }
enum class SteamDownloadState { QUEUED, RUNNING, PAUSING, CANCELLING, PAUSED, FAILED }

data class SteamDownloadDepot(val id: Int, val manifest: Long, val size: Long, val appId: Int = 0, val branch: String = "public", val dlcAppId: Int = 0)

/** A request keeps its resolved manifests and options across pause, reconnect and process death. */
data class SteamDownloadRequest(
    val id: Int,
    val accountId: Long,
    val name: String,
    val directory: String,
    val metadata: String,
    val branch: String,
    val language: String,
    val forceVerify: Boolean,
    val installedBefore: Boolean,
    val operation: SteamDownloadOperation,
    val depots: List<SteamDownloadDepot>,
    val selectedDlcDepots: Set<Int> = emptySet(),
)

data class SteamDownloadQueueItem(
    val request: SteamDownloadRequest,
    val state: SteamDownloadState = SteamDownloadState.QUEUED,
    val error: String = "",
    val done: Long = 0,
    val total: Long = 0,
) {
    val id get() = request.id
    val active get() = state == SteamDownloadState.RUNNING || state == SteamDownloadState.PAUSING || state == SteamDownloadState.CANCELLING
    val resumable get() = state == SteamDownloadState.PAUSED || state == SteamDownloadState.FAILED
}

internal data class SteamDownloadRun(val token: Long, val request: SteamDownloadRequest)
internal enum class SteamDownloadResult { SUCCESS, PAUSED, DISCARDED, FAILED }

/** The native worker owns one slot until its completion callback, including after cancel(). */
internal class SteamDownloadQueue {
    private val items = linkedMapOf<Int, SteamDownloadQueueItem>()
    private var serial = 0L
    private var active: SteamDownloadRun? = null

    @Synchronized fun snapshot(): List<SteamDownloadQueueItem> = items.values.toList()
    @Synchronized fun active(): SteamDownloadRun? = active
    @Synchronized fun item(id: Int): SteamDownloadQueueItem? = items[id]

    @Synchronized fun restore(saved: List<SteamDownloadQueueItem>) {
        check(active == null)
        for (item in saved) {
            // Never restart an interrupted write to an installed game without an explicit resume.
            items.putIfAbsent(item.id, item.copy(state = if (item.active) SteamDownloadState.PAUSED else item.state))
        }
    }

    @Synchronized fun enqueue(request: SteamDownloadRequest): Boolean {
        require(request.id > 0 && request.depots.isNotEmpty())
        if (items.containsKey(request.id)) return false
        val immutable = request.copy(depots = request.depots.toList(), selectedDlcDepots = request.selectedDlcDepots.toSet())
        items[request.id] = SteamDownloadQueueItem(immutable)
        return true
    }

    @Synchronized fun recover(item: SteamDownloadQueueItem) {
        check(!items.containsKey(item.id))
        items[item.id] = item
    }

    @Synchronized fun resume(id: Int): Boolean {
        val item = items[id] ?: return false
        if (!item.resumable) return false
        items[id] = item.copy(state = SteamDownloadState.QUEUED, error = "")
        return true
    }

    @Synchronized fun claimNext(allowed: Boolean, accountId: Long): SteamDownloadRun? {
        if (!allowed || active != null) return null
        val item = items.values.firstOrNull { it.state == SteamDownloadState.QUEUED && it.request.accountId == accountId } ?: return null
        val run = SteamDownloadRun(++serial, item.request)
        items[item.id] = item.copy(state = SteamDownloadState.RUNNING, error = "", done = 0)
        active = run
        return run
    }

    @Synchronized fun progress(run: SteamDownloadRun, done: Long, total: Long): Boolean {
        if (active?.token != run.token) return false
        val item = items[run.request.id] ?: return false
        items[item.id] = item.copy(done = done, total = total)
        return true
    }

    /** Returns the removed request only when there is no native worker left for this item. */
    @Synchronized fun stop(id: Int, discard: Boolean): SteamDownloadRequest? {
        val item = items[id] ?: return null
        if (active?.request?.id == id) {
            items[id] = item.copy(state = if (discard || item.state == SteamDownloadState.CANCELLING) SteamDownloadState.CANCELLING else SteamDownloadState.PAUSING)
            return null
        }
        if (discard) { items.remove(id); return item.request }
        items[id] = item.copy(state = SteamDownloadState.PAUSED)
        return null
    }

    @Synchronized fun pauseAll() {
        for (item in items.values.toList()) {
            if (item.state == SteamDownloadState.CANCELLING) continue
            if (item.active || item.state == SteamDownloadState.QUEUED) stop(item.id, false)
        }
    }

    @Synchronized fun result(run: SteamDownloadRun, success: Boolean, interrupted: Boolean = false): SteamDownloadResult? {
        if (active?.token != run.token) return null
        val item = items[run.request.id] ?: return null
        return when {
            item.state == SteamDownloadState.CANCELLING -> SteamDownloadResult.DISCARDED
            interrupted -> SteamDownloadResult.PAUSED
            item.state == SteamDownloadState.PAUSING -> SteamDownloadResult.PAUSED
            success -> SteamDownloadResult.SUCCESS
            else -> SteamDownloadResult.FAILED
        }
    }

    @Synchronized fun finish(run: SteamDownloadRun, result: SteamDownloadResult, error: String = ""): Boolean {
        if (active?.token != run.token) return false
        val item = items[run.request.id] ?: return false
        when (result) {
            SteamDownloadResult.SUCCESS, SteamDownloadResult.DISCARDED -> items.remove(item.id)
            SteamDownloadResult.PAUSED -> items[item.id] = item.copy(state = SteamDownloadState.PAUSED, error = "")
            SteamDownloadResult.FAILED -> items[item.id] = item.copy(state = SteamDownloadState.FAILED, error = error)
        }
        active = null
        return true
    }
}
