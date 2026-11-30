package io.github.itshedimisawi.vitro.internal.render

/** Fixed storage for shader inputs; comparing a frame does not allocate or retain its scene. */
internal class UniformCache(capacity: Int) {
    private val previous = FloatArray(capacity)
    private var previousSize = -1
    private var position = 0
    private var dirty = false

    fun begin() {
        position = 0
        dirty = false
    }

    fun add(value: Float) {
        if (position >= previousSize || previous[position].toBits() != value.toBits()) {
            previous[position] = value
            dirty = true
        }
        position++
    }

    fun add(values: FloatArray, count: Int = values.size) {
        for (index in 0 until count) add(values[index])
    }

    fun changed(): Boolean {
        val changed = dirty || previousSize != position
        previousSize = position
        return changed
    }
}
