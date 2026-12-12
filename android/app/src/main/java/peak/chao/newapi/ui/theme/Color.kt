package peak.chao.newapi.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

internal val Day = lightColorScheme(
    primary = Color(0xFF2853CB), onPrimary = Color.White,
    primaryContainer = Color(0xFFE4EBFF), onPrimaryContainer = Color(0xFF193BA1),
    secondary = Color(0xFF006B5C), secondaryContainer = Color(0xFFD8F5EC), onSecondaryContainer = Color(0xFF005747),
    background = Color(0xFFF3F5FA), onBackground = Color(0xFF131D35),
    surface = Color.White, onSurface = Color(0xFF131D35),
    surfaceVariant = Color(0xFFEBEFF7), onSurfaceVariant = Color(0xFF526077),
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    outline = Color(0xFF737F96), outlineVariant = Color(0xFFDEE4EE), error = Color(0xFFB02740)
)
internal val Night = darkColorScheme(
    primary = Color(0xFFA9C2FF), onPrimary = Color(0xFF0C2A78),
    primaryContainer = Color(0xFF243B72), onPrimaryContainer = Color(0xFFDDE6FF),
    secondary = Color(0xFF77DEC5), secondaryContainer = Color(0xFF123F38), onSecondaryContainer = Color(0xFFA3F2E1),
    background = Color(0xFF10131B), onBackground = Color(0xFFF0F3FE),
    surface = Color(0xFF1C2230), onSurface = Color(0xFFF0F3FE),
    surfaceVariant = Color(0xFF282F40), onSurfaceVariant = Color(0xFFB4C0D6),
    surfaceContainer = Color(0xFF1C2230), surfaceContainerHigh = Color(0xFF232B3C),
    outline = Color(0xFF8795AB), outlineVariant = Color(0xFF343E52), error = Color(0xFFFFB1BA)
)
