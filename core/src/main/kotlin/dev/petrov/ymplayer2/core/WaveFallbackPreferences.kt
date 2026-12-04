package dev.petrov.ymplayer2.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class WaveReserveSource { OFFLINE_OR_LOCAL, OFFLINE, LOCAL }

data class WaveFallbackOptions(
    val enabled: Boolean = false,
    val source: WaveReserveSource = WaveReserveSource.OFFLINE_OR_LOCAL,
    val automaticReturn: Boolean = true
)

class WaveFallbackPreferences(initial: Map<String, WaveFallbackOptions> = emptyMap(),
    private val persist: (String, WaveFallbackOptions?) -> Unit = { _, _ -> }) {
    private val mutable = MutableStateFlow(initial.toMap())
    val state = mutable.asStateFlow()

    fun options(profile: String) = state.value[profile] ?: WaveFallbackOptions()

    fun set(profile: String, options: WaveFallbackOptions) {
        persist(profile, options)
        mutable.value = state.value + (profile to options)
    }

    fun remove(profile: String) {
        persist(profile, null)
        mutable.value = state.value - profile
    }
}
