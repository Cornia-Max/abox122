package app.undertone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.undertone.R

/*
 * Black and white, so that the only colour on a screen is a voice. Anywhere a voice is in charge, [VoiceTheme] turns
 * the ground into that voice's skin. `error` is for trouble and for deleting things.
 */
private fun scheme(dark: Boolean, ground: Color, ink: Color): ColorScheme {
    fun step(t: Float) = Color(ground.red + (ink.red - ground.red) * t, ground.green + (ink.green - ground.green) * t, ground.blue + (ink.blue - ground.blue) * t)
    val soft = step(if (dark) .70f else .66f); val trouble = if (dark) Color(0xFFFF8A73) else Color(0xFFC01F0A)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        background = ground, onBackground = ink, surface = ground, onSurface = ink, onSurfaceVariant = soft,
        surfaceContainerLowest = ground, surfaceContainerLow = step(.05f), surfaceContainer = step(if (dark) .15f else .08f), surfaceContainerHigh = step(if (dark) .15f else .08f), surfaceContainerHighest = step(.2f), surfaceVariant = step(.2f),
        primary = ink, onPrimary = ground, primaryContainer = ink, onPrimaryContainer = ground, secondaryContainer = step(.2f), onSecondaryContainer = ink,
        outline = step(.5f), outlineVariant = step(.16f), error = trouble, onError = if (dark) Color.Black else Color.White, errorContainer = ground, onErrorContainer = trouble)
}
private val Day = scheme(false, Color.White, Color.Black)
private val Night = scheme(true, Color.Black, Color.White)

private val Gabarito = FontFamily(Font(R.font.gabarito_400, FontWeight.Normal), Font(R.font.gabarito_500, FontWeight.Medium), Font(R.font.gabarito_600, FontWeight.SemiBold), Font(R.font.gabarito_700, FontWeight.Bold), Font(R.font.gabarito_800, FontWeight.ExtraBold))
private fun type(size: Double, line: Int, w: FontWeight, track: Double = 0.0) = TextStyle(fontFamily = Gabarito, fontWeight = w, fontSize = size.sp, lineHeight = line.sp, letterSpacing = (size * track).sp)
private val Letters = Typography(
    displayLarge = type(66.0, 64, FontWeight.ExtraBold, -.03), headlineLarge = type(42.0, 44, FontWeight.ExtraBold, -.025), headlineSmall = type(25.0, 28, FontWeight.Bold, -.015), titleLarge = type(20.0, 25, FontWeight.Bold, -.01), titleMedium = type(17.0, 22, FontWeight.SemiBold),
    bodyLarge = type(17.0, 24, FontWeight.Normal), bodyMedium = type(15.5, 21, FontWeight.Normal), labelLarge = type(17.0, 21, FontWeight.Bold), bodySmall = type(14.0, 18, FontWeight.Normal), labelMedium = type(14.0, 17, FontWeight.SemiBold), labelSmall = type(13.0, 16, FontWeight.Medium),
)
private val Corners = Shapes(RoundedCornerShape(10.dp), RoundedCornerShape(14.dp), RoundedCornerShape(18.dp), RoundedCornerShape(26.dp), RoundedCornerShape(32.dp))

@Composable fun UndertoneTheme(content: @Composable () -> Unit) = MaterialTheme(if (isSystemInDarkTheme()) Night else Day, shapes = Corners, typography = Letters, content = content)

/** Everything inside stands on [skin]. Black reads well on all of them, so night and day look the same here. */
@Composable fun VoiceTheme(skin: Color, content: @Composable () -> Unit) = MaterialTheme(scheme(false, skin, Color.Black).copy(error = Color.Black, onError = skin, onErrorContainer = Color.Black), shapes = Corners, typography = Letters) {
    androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides Color.Black, content = content)
}
