package dev.petrov.ymplayer2.designsystem.skin

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.sin

enum class Backdrop { PLAIN, AURORA, WAVES, WEAVE, GRID }

private fun palette(base: ColorScheme, accent: Color, ink: Color, paper: Color): ColorScheme {
    fun tone(weight: Float) = lerp(paper, accent, weight)
    return base.copy(primary = accent, onPrimary = paper, primaryContainer = tone(.22f),
        onPrimaryContainer = ink, secondary = lerp(accent, ink, .3f), onSecondary = paper,
        secondaryContainer = tone(.16f), onSecondaryContainer = ink, background = paper,
        onBackground = ink, surface = tone(.05f), surfaceVariant = tone(.12f), onSurface = ink,
        onSurfaceVariant = lerp(ink, paper, .18f), surfaceTint = accent, outline = lerp(ink, paper, .45f),
        outlineVariant = tone(.3f), surfaceContainerLowest = paper, surfaceContainerLow = tone(.03f),
        surfaceContainer = tone(.07f), surfaceContainerHigh = tone(.1f), surfaceContainerHighest = tone(.14f),
        inversePrimary = paper, inverseSurface = ink, inverseOnSurface = paper)
}

private fun preset(id: String, name: String, bright: Long, deep: Long, night: Long, day: Long, pattern: Backdrop) =
    PrismSkin.copy(id = "ym2.$id", name = name, backdrop = pattern,
        dark = palette(PrismDark, Color(bright), Color(day), Color(night)),
        light = palette(PrismLight, Color(deep), Color(night), Color(day)))

internal val extraSkins = listOf(
    preset("jade", "Нефрит", 0xFF60E2BF, 0xFF006550, 0xFF081E1B, 0xFFE9FBF5, Backdrop.AURORA),
    preset("iris", "Ирис", 0xFFC4A5FF, 0xFF6532A1, 0xFF1B142C, 0xFFF8F2FF, Backdrop.WAVES),
    preset("ruby", "Рубин", 0xFFFF8C99, 0xFFA31A41, 0xFF260F19, 0xFFFFF1F3, Backdrop.WEAVE),
    preset("amber", "Янтарь", 0xFFFFC246, 0xFF875000, 0xFF19160E, 0xFFFFF7DF, Backdrop.GRID),
)

/** Cache the texture geometry. Playback position changes must not rebuild it. */
fun Modifier.skinBackground(pattern: Backdrop, colors: ColorScheme) = drawWithCache {
    val accent = colors.primary
    val radius = size.maxDimension.coerceAtLeast(1f)
    val glow = Brush.radialGradient(listOf(accent.copy(alpha = .23f), Color.Transparent),
        center = Offset(size.width * .9f, 0f), radius = radius * .85f)
    val lines = androidx.compose.ui.graphics.Path()
    val step = when (pattern) {
        Backdrop.GRID -> 24.dp
        Backdrop.WEAVE -> 7.dp
        else -> 16.dp
    }.toPx()
    if (pattern == Backdrop.WAVES) {
        var y = -step * 4
        while (y < size.height + step * 4) {
            var x = 0f
            while (x <= size.width + step) {
                val h = y + sin(x / (step * 6) + y / (step * 12)) * step * 3
                if (x == 0f) lines.moveTo(x, h) else lines.lineTo(x, h)
                x += step * .5f
            }
            y += step
        }
    } else if (pattern == Backdrop.GRID || pattern == Backdrop.WEAVE) {
        val skew = if (pattern == Backdrop.WEAVE) size.height else 0f
        var x = -skew
        while (x < size.width) {
            lines.moveTo(x, 0f)
            lines.lineTo(x + skew, size.height)
            x += step
        }
        var y = 0f
        while (y < size.height) {
            lines.moveTo(0f, y)
            lines.lineTo(size.width, y)
            y += step
        }
    }
    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx())
    val lower = Brush.radialGradient(listOf(colors.tertiary.copy(alpha = .19f), Color.Transparent),
        center = Offset(0f, size.height), radius = radius * .73f)
    onDrawBehind {
        drawRect(colors.background)
        if (pattern == Backdrop.AURORA) {
            drawRect(glow)
            drawRect(lower)
        } else if (pattern != Backdrop.PLAIN) {
            drawPath(lines, accent.copy(alpha = if (pattern == Backdrop.WEAVE) .055f else .11f), style = stroke)
        }
    }
}
