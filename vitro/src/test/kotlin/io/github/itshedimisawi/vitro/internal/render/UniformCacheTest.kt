package io.github.itshedimisawi.vitro.internal.render

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniformCacheTest {
    @Test
    fun unchangedVideoGeometryReusesUniforms() {
        val cache = UniformCache(16)
        repeat(5) { frame ->
            cache.begin()
            cache.add(floatArrayOf(100f, 240f, 16f, 1f))
            assertTrue(cache.changed() == (frame == 0))
        }
    }

    @Test
    fun geometryAndOpticsChangesInvalidateThenSettle() {
        val cache = UniformCache(8)
        fun frame(radius: Float, touch: Float): Boolean {
            cache.begin()
            cache.add(radius)
            cache.add(touch)
            return cache.changed()
        }
        assertTrue(frame(16f, 0f))
        assertFalse(frame(16f, 0f))
        assertTrue(frame(24f, 0f))
        assertTrue(frame(24f, 0.5f))
        assertFalse(frame(24f, 0.5f))
    }

    @Test
    fun capturesValuesInsteadOfRetainingMutableArrays() {
        val cache = UniformCache(8)
        val shapes = floatArrayOf(1f, 2f, 3f)
        cache.begin()
        cache.add(shapes)
        assertTrue(cache.changed())
        shapes[1] = 20f
        cache.begin()
        cache.add(shapes)
        assertTrue(cache.changed())
        cache.begin()
        cache.add(shapes)
        assertFalse(cache.changed())
    }

    @Test
    fun shapeCountChangeInvalidatesEvenWhenValuesMatch() {
        val cache = UniformCache(8)
        val shapes = floatArrayOf(0f, 0f, 0f, 0f)
        for (count in listOf(4, 4, 2, 2, 4, 4).withIndex()) {
            cache.begin()
            cache.add(shapes, count.value)
            assertTrue(cache.changed() == (count.index % 2 == 0))
        }
    }
}
