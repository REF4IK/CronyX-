package com.winlator.cmod.steam

import org.junit.Assert.*
import org.junit.Test

class SteamDownloadQueueTest {
    private fun request(id: Int, installed: Boolean = false, verify: Boolean = false) = SteamDownloadRequest(
        id, 42, "Game$id", "/library/Game$id", "{}", "beta", "russian", verify, installed,
        if (verify) SteamDownloadOperation.VERIFY else if (installed) SteamDownloadOperation.UPDATE else SteamDownloadOperation.INSTALL,
        listOf(SteamDownloadDepot(id * 10, -1L, 1024, id, "beta")), setOf(id + 100),
    )

    @Test fun queueStartsInOrderOnlyAfterNativeCompletion() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1)); queue.enqueue(request(2))
        val first = queue.claimNext(true, 42)!!
        assertEquals(1, first.request.id)
        queue.stop(1, true)
        assertNotNull(queue.active())
        assertNull(queue.claimNext(true, 42))
        queue.finish(first, queue.result(first, false)!!)
        assertEquals(2, queue.claimNext(true, 42)!!.request.id)
    }

    @Test fun resumePreservesInstalledVerifyAndDlcOptions() {
        val queue = SteamDownloadQueue()
        val original = request(1, installed = true, verify = true)
        queue.enqueue(original)
        val run = queue.claimNext(true, 42)!!
        queue.stop(1, false)
        assertEquals(SteamDownloadState.PAUSING, queue.item(1)!!.state)
        queue.finish(run, queue.result(run, false)!!)
        assertTrue(queue.resume(1))
        assertEquals(original, queue.claimNext(true, 42)!!.request)
    }

    @Test fun cancellingInstalledUpdateDoesNotBecomeSuccessfulInstall() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1, installed = true))
        val run = queue.claimNext(true, 42)!!
        queue.stop(1, true)
        assertEquals(SteamDownloadResult.DISCARDED, queue.result(run, true))
        assertTrue(run.request.installedBefore)
        queue.finish(run, queue.result(run, true)!!)
        assertTrue(queue.snapshot().isEmpty())
    }

    @Test fun pauseRequestSuppressesLateSuccessfulNativeCompletion() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1, installed = true, verify = true))
        val run = queue.claimNext(true, 42)!!
        queue.stop(1, false)
        assertEquals(SteamDownloadResult.PAUSED, queue.result(run, true))
        queue.finish(run, queue.result(run, true)!!)
        assertEquals(SteamDownloadState.PAUSED, queue.item(1)!!.state)
    }

    @Test fun failedJobReleasesWorkerForNextQueuedJob() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1, installed = true)); queue.enqueue(request(2))
        val run = queue.claimNext(true, 42)!!
        queue.finish(run, SteamDownloadResult.FAILED, "metadata refresh failed")
        assertEquals(SteamDownloadState.FAILED, queue.item(1)!!.state)
        assertEquals("metadata refresh failed", queue.item(1)!!.error)
        assertEquals(2, queue.claimNext(true, 42)!!.request.id)
    }

    @Test fun duplicateRequestCannotReplacePausedOptions() {
        val queue = SteamDownloadQueue()
        val original = request(1, installed = true, verify = true)
        queue.enqueue(original); queue.stop(1, false)
        assertFalse(queue.enqueue(original.copy(forceVerify = false, branch = "public", selectedDlcDepots = emptySet())))
        queue.resume(1)
        assertEquals(original, queue.claimNext(true, 42)!!.request)
    }

    @Test fun staleCallbacksCannotFinishOrChangeResumedRun() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1))
        val old = queue.claimNext(true, 42)!!
        queue.stop(1, false); queue.finish(old, SteamDownloadResult.PAUSED)
        queue.resume(1)
        val current = queue.claimNext(true, 42)!!
        assertNotEquals(old.token, current.token)
        assertFalse(queue.progress(old, 1024, 1024))
        assertNull(queue.result(old, true))
        assertFalse(queue.finish(old, SteamDownloadResult.SUCCESS))
        assertEquals(current, queue.active())
    }

    @Test fun gameCloudAndAccountGatesLeaveQueueUnchanged() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1))
        assertNull(queue.claimNext(false, 42))
        assertNull(queue.claimNext(true, 99))
        assertEquals(SteamDownloadState.QUEUED, queue.item(1)!!.state)
        assertNotNull(queue.claimNext(true, 42))
    }

    @Test fun processRestorePausesInterruptedJobsWithoutLosingOptions() {
        for (state in listOf(SteamDownloadState.RUNNING, SteamDownloadState.PAUSING, SteamDownloadState.CANCELLING)) {
            val queue = SteamDownloadQueue()
            val saved = SteamDownloadQueueItem(request(1, true, true), state, done = 512, total = 1024)
            queue.restore(listOf(saved))
            assertEquals(saved.copy(state = SteamDownloadState.PAUSED), queue.item(1))
            assertNull(queue.claimNext(true, 42))
            queue.resume(1)
            assertEquals(saved.request, queue.claimNext(true, 42)!!.request)
        }
    }

    @Test fun snapshotsRemainStableWhileProgressChanges() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1))
        val run = queue.claimNext(true, 42)!!
        val previous = queue.snapshot()
        queue.progress(run, 512, 1024)
        assertEquals(0L, previous.single().done)
        assertEquals(512L, queue.snapshot().single().done)
    }

    @Test fun lifecyclePauseKeepsAllQueuedAndInstalledRequests() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1, true, true)); queue.enqueue(request(2))
        val run = queue.claimNext(true, 42)!!
        queue.pauseAll()
        assertEquals(SteamDownloadState.PAUSING, queue.item(1)!!.state)
        assertEquals(SteamDownloadState.PAUSED, queue.item(2)!!.state)
        assertEquals(SteamDownloadResult.PAUSED, queue.result(run, true, interrupted = true))
        assertTrue(queue.item(1)!!.request.installedBefore)
    }

    @Test fun cancellingOneQueuedGameKeepsAnotherNativeWorker() {
        val queue = SteamDownloadQueue()
        queue.enqueue(request(1)); queue.enqueue(request(2, true))
        val run = queue.claimNext(true, 42)!!
        assertTrue(queue.stop(2, true)!!.installedBefore)
        assertEquals(run, queue.active())
        assertNull(queue.claimNext(true, 42))
    }
}
