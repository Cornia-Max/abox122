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
 * An instrument panel. The ground is painted metal, `surfaceContainerLowest` is the paper the voice is drawn on,
 * keys sit slightly proud of the panel, and ink does everything else. `error` is the only colour, and it means one
 * thing: the microphone is on.
 */
private val Day = lightColorScheme(
    background = Color(0xFFD3D9D0), onBackground = Color(0xFF141916), surface = Color(0xFFD3D9D0), onSurface = Color(0xFF141916), onSurfaceVariant = Color(0xFF47504A),
    surfaceContainerLowest = Color(0xFFEEF1EA), surfaceContainerLow = Color(0xFFDDE2DA), surfaceContainer = Color(0xFFE2E7DF), surfaceContainerHigh = Color(0xFFE2E7DF), surfaceContainerHighest = Color(0xFFBDC5BB), surfaceVariant = Color(0xFFBDC5BB),
    primary = Color(0xFF141916), onPrimary = Color(0xFFEEF1EA), primaryContainer = Color(0xFF141916), onPrimaryContainer = Color(0xFFEEF1EA), secondaryContainer = Color(0xFFBDC5BB), onSecondaryContainer = Color(0xFF141916),
    outline = Color(0xFF6B756E), outlineVariant = Color(0xFFAEB7AD), error = Color(0xFFCF2F14), onError = Color.White, errorContainer = Color(0xFFD3D9D0), onErrorContainer = Color(0xFFB3260F),
)
private val Night = darkColorScheme(
    background = Color(0xFF1B201D), onBackground = Color(0xFFE3E8DF), surface = Color(0xFF1B201D), onSurface = Color(0xFFE3E8DF), onSurfaceVariant = Color(0xFFA3ADA5),
    surfaceContainerLowest = Color(0xFF101311), surfaceContainerLow = Color(0xFF232925), surfaceContainer = Color(0xFF2A312D), surfaceContainerHigh = Color(0xFF2A312D), surfaceContainerHighest = Color(0xFF3B443E), surfaceVariant = Color(0xFF3B443E),
    primary = Color(0xFFE3E8DF), onPrimary = Color(0xFF141916), primaryContainer = Color(0xFFE3E8DF), onPrimaryContainer = Color(0xFF141916), secondaryContainer = Color(0xFF3B443E), onSecondaryContainer = Color(0xFFE3E8DF),
    outline = Color(0xFF7A857D), outlineVariant = Color(0xFF3B443E), error = Color(0xFFCF2F14), onError = Color.White, errorContainer = Color(0xFF1B201D), onErrorContainer = Color(0xFFFF7A5C),
)
private val Text = FontFamily(Font(R.font.barlow_400, FontWeight.Normal), Font(R.font.barlow_500, FontWeight.Medium), Font(R.font.barlow_600, FontWeight.SemiBold))
private val Plate = FontFamily(Font(R.font.barlow_condensed_500, FontWeight.Medium), Font(R.font.barlow_condensed_600, FontWeight.SemiBold))
private fun plate(size: Int, line: Int, w: FontWeight = FontWeight.SemiBold) = TextStyle(fontFamily = Plate, fontWeight = w, fontSize = size.sp, lineHeight = line.sp)
private fun text(size: Double, line: Int, w: FontWeight = FontWeight.Normal) = TextStyle(fontFamily = Text, fontWeight = w, fontSize = size.sp, lineHeight = line.sp)

@Composable fun UndertoneTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Night else Day,
    shapes = Shapes(RoundedCornerShape(4.dp), RoundedCornerShape(4.dp), RoundedCornerShape(5.dp), RoundedCornerShape(6.dp), RoundedCornerShape(6.dp)),
    typography = Typography(
        displayLarge = plate(68, 66), headlineLarge = plate(42, 44), headlineSmall = plate(27, 30, FontWeight.Medium), titleLarge = plate(23, 27), titleMedium = text(16.0, 22, FontWeight.SemiBold),
        bodyLarge = text(16.5, 24), bodyMedium = text(15.0, 21), labelLarge = text(16.0, 20, FontWeight.SemiBold), labelMedium = text(13.5, 17, FontWeight.Medium),
    ), content = content)
