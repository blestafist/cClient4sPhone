package eu.pestit.answers.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val AmoledBlack = Color(0xFF000000)
val SurfaceCard = Color(0xFF0D1016)
val SurfaceElevated = Color(0xFF161B24)
val BorderSubtle = Color(0xFF232A36)
val EmeraldAccent = Color(0xFF00E5A3)
val BlueAccent = Color(0xFF58A6FF)
val AmberWarn = Color(0xFFFFB020)
val CoralError = Color(0xFFFF5A5F)
val TextPrimary = Color(0xFFF3F6FA)
val TextSecondary = Color(0xFF9AA4B5)

private val AmoledColorScheme = darkColorScheme(
    primary = EmeraldAccent,
    onPrimary = Color(0xFF002116),
    secondary = BlueAccent,
    onSecondary = Color(0xFF001C3A),
    background = AmoledBlack,
    onBackground = TextPrimary,
    surface = SurfaceCard,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderSubtle,
    error = CoralError,
    onError = Color(0xFF2B0002)
)

private val AppTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
        color = TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = TextSecondary
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = TextSecondary
    )
)

@Composable
fun AnswersClientTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AmoledColorScheme,
        typography = AppTypography,
        content = content
    )
}
