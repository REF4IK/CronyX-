package io.github.itshedimisawi.vitro.internal.render

import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class ReusePoolTest {
    @Test
    fun activeRenderersNeverSharePrograms() {
        val pool = ReusePool(2) { Any() }
        val first = pool.acquire()
        val second = pool.acquire()
        assertNotSame(first, second)
        pool.release(first)
        assertSame(first, pool.acquire())
        assertNotSame(second, pool.acquire())
    }

    @Test
    fun onlyRetainsBoundedIdlePrograms() {
        val pool = ReusePool(1) { Any() }
        val retained = pool.acquire()
        val overflow = pool.acquire()
        pool.release(retained)
        pool.release(overflow)
        assertSame(retained, pool.acquire())
        assertNotSame(overflow, pool.acquire())
    }

    @Test
    fun releasedProgramsAreReusedAcrossSeveralScrolls() {
        val pool = ReusePool(1) { Any() }
        val initial = pool.acquire()
        repeat(20) {
            pool.release(initial)
            assertSame(initial, pool.acquire())
        }
    }
}
