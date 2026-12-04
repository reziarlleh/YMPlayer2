package dev.petrov.ymplayer2

import android.content.Context
import dev.petrov.ymplayer2.core.WaveFallbackOptions
import dev.petrov.ymplayer2.core.WaveFallbackPreferences
import dev.petrov.ymplayer2.core.WaveReserveSource
import org.json.JSONObject

internal fun loadWaveFallbackSettings(context: Context): WaveFallbackPreferences {
    val prefs = context.getSharedPreferences("wave-fallback-options", Context.MODE_PRIVATE)
    val initial = prefs.all.mapNotNull { (profile, value) ->
        runCatching {
            val row = JSONObject(value as String)
            val source = WaveReserveSource.entries.firstOrNull { it.name == row.optString("source") }
                ?: WaveReserveSource.OFFLINE_OR_LOCAL
            profile to WaveFallbackOptions(row.optBoolean("enabled"), source, row.optBoolean("automaticReturn", true))
        }.getOrNull()
    }.toMap()
    return WaveFallbackPreferences(initial) { profile, options ->
        val row = options?.let {
            JSONObject().put("enabled", it.enabled).put("source", it.source.name)
                .put("automaticReturn", it.automaticReturn).toString()
        }
        prefs.edit().putString(profile, row).apply()
    }
}
