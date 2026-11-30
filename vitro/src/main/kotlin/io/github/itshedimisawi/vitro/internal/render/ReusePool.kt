package io.github.itshedimisawi.vitro.internal.render

/** Owns only idle objects; an acquired object cannot be shared by two renderers. */
internal class ReusePool<T : Any>(private val capacity: Int, private val create: () -> T) {
    private val idle = ArrayDeque<T>()

    @Synchronized
    fun acquire(): T = if (idle.isEmpty()) create() else idle.removeLast()

    @Synchronized
    fun release(value: T) {
        if (idle.size < capacity) idle.addLast(value)
    }
}
