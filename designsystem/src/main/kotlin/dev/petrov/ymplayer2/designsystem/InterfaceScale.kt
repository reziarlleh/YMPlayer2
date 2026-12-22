package dev.petrov.ymplayer2.designsystem

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt

/** Application UI only: does not change Android display settings or media geometry. */
class InterfaceScalePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private val profiles = context.applicationContext.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private fun key() = "$KEY:${profiles.getString("profile", "owner")}"
    fun read(): Int = try { normalize(prefs.getInt(key(), prefs.getInt(KEY, 100))) } catch (_: ClassCastException) { 100 }
    fun save(percent: Int, durable: Boolean = true) {
        val edit = prefs.edit().putInt(key(), normalize(percent))
        if (durable) check(edit.commit()) else edit.apply()
    }
    fun observe(listener: () -> Unit): () -> Unit {
        val callback = SharedPreferences.OnSharedPreferenceChangeListener { _, changed -> if (changed == KEY || changed == key()) listener() }
        val changedProfile = SharedPreferences.OnSharedPreferenceChangeListener { _, changed -> if (changed == "profile") listener() }
        prefs.registerOnSharedPreferenceChangeListener(callback)
        profiles.registerOnSharedPreferenceChangeListener(changedProfile)
        return { prefs.unregisterOnSharedPreferenceChangeListener(callback); profiles.unregisterOnSharedPreferenceChangeListener(changedProfile) }
    }
    fun controlsContext(context: Context): Context = context.createConfigurationContext(Configuration().apply {
        densityDpi = (context.resources.configuration.densityDpi * read() / 100f).roundToInt()
    })
    companion object {
        const val MIN = 50
        const val MAX = 200
        const val STEP = 10
        private const val KEY = "interface_scale_percent"
        fun normalize(value: Int): Int = ((value.coerceIn(MIN, MAX) / STEP.toFloat()).roundToInt() * STEP).coerceIn(MIN, MAX)
    }
}

data class InterfaceScaleState(val percent: Int, val preview: (Int) -> Unit,
    val applyPreview: () -> Unit, val cancel: () -> Unit)
val LocalInterfaceScale = staticCompositionLocalOf<InterfaceScaleState?> { null }
val LocalUnscaledDensity = staticCompositionLocalOf<Density?> { null }
val LocalUnscaledConfiguration = staticCompositionLocalOf<Configuration?> { null }

@Composable fun InterfaceScale(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context.applicationContext) { InterfaceScalePreferences(context) }
    var saved by remember(preferences) { mutableIntStateOf(preferences.read()) }
    var draft by remember(preferences) { mutableStateOf<Int?>(null) }
    val percent = draft ?: saved
    DisposableEffect(preferences) {
        val close = preferences.observe { saved = preferences.read(); draft = null }
        onDispose(close)
    }
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val factor = percent / 100f
    val scaledDensity = remember(density, percent) { Density(density.density * factor, density.fontScale) }
    val scaledConfiguration = remember(configuration, percent) { Configuration(configuration).apply {
        screenWidthDp = (screenWidthDp / factor).roundToInt()
        screenHeightDp = (screenHeightDp / factor).roundToInt()
        smallestScreenWidthDp = (smallestScreenWidthDp / factor).roundToInt()
        densityDpi = (densityDpi * factor).roundToInt()
    } }
    CompositionLocalProvider(LocalDensity provides scaledDensity, LocalConfiguration provides scaledConfiguration,
        LocalUnscaledDensity provides density, LocalUnscaledConfiguration provides configuration,
        LocalInterfaceScale provides InterfaceScaleState(percent,
            { draft = InterfaceScalePreferences.normalize(it) },
            { draft?.let { preferences.save(it); saved = it }; draft = null },
            { draft = null }), content = content)
}
