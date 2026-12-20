package pl.jankonkol.animevault.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val VaultCanvas = Color(0xFF111018)
internal val VaultSidebar = Color(0xFF171521)
internal val VaultSurface = Color(0xFF1E1C2A)
internal val VaultElevated = Color(0xFF272436)
internal val VaultStroke = Color(0xFF312E42)
internal val VaultAccent = Color(0xFF9B7BFF)
internal val VaultCyan = Color(0xFF91DAD8)
internal val VaultGold = Color(0xFFF5C451)
internal val VaultGreen = Color(0xFF34C759)
internal val VaultRed = Color(0xFFFF453A)
internal val VaultCardShape = RoundedCornerShape(14.dp)

private val Night = darkColorScheme(
    primary = VaultAccent,
    onPrimary = Color(0xFF170D31),
    primaryContainer = Color(0xFF342653),
    onPrimaryContainer = Color(0xFFE0D4FF),
    secondary = Color(0xFFD1C4E4),
    secondaryContainer = VaultElevated,
    onSecondaryContainer = Color(0xFFE8E1F7),
    tertiary = VaultGreen,
    error = Color(0xFFFF827B),
    background = VaultCanvas,
    surface = VaultSidebar,
    surfaceContainer = VaultSurface,
    surfaceContainerHigh = VaultElevated,
    onBackground = Color(0xFFF3EDF7),
    onSurface = Color(0xFFF3EDF7),
    onSurfaceVariant = Color(0xFFBDB6CA),
    outline = Color(0xFF8A809A),
    outlineVariant = VaultStroke,
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 27.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp),
)

@Composable
fun AnimeVaultTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Night, typography = AppTypography, content = content)
}
