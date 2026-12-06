package com.winlator.cmod.widget

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Публикует стабильный список кадров для Canvas; запись и сброс могут идти из разных потоков. */
internal class GameHubFrameTimeHistory(private val capacity: Int) {
    init {
        require(capacity > 0)
    }

    private var samples by mutableStateOf<List<Float>>(emptyList())

    @Synchronized
    fun add(frameTimeMs: Float) {
        samples = samples.takeLast(capacity - 1) + frameTimeMs
    }

    @Synchronized
    fun clear() {
        samples = emptyList()
    }

    // Чтение Compose state происходит внутри Canvas и инвалидирует только график.
    fun snapshot(): List<Float> = samples
}
