package subflow.app

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

private val darkViolet = darkColorScheme(
    primary = Color(0xFFD5BBFF), onPrimary = Color(0xFF321955),
    primaryContainer = Color(0xFF4C3070), onPrimaryContainer = Color(0xFFF0DFFF),
    secondary = Color(0xFFCDC1E5), onSecondary = Color(0xFF332749),
    secondaryContainer = Color(0xFF392C50), onSecondaryContainer = Color(0xFFF0E4FF),
    tertiary = Color(0xFFF3B5DD), onTertiary = Color(0xFF4B2242),
    tertiaryContainer = Color(0xFF5F3655), onTertiaryContainer = Color(0xFFFFD9EF),
    background = Color(0xFF100D18), onBackground = Color(0xFFF0EAF9),
    surface = Color(0xFF171321), onSurface = Color(0xFFF0EAF9),
    surfaceContainerLowest = Color(0xFF0D0A14), surfaceContainerLow = Color(0xFF1C1629),
    surfaceContainer = Color(0xFF241C32), surfaceContainerHigh = Color(0xFF2D2340),
    surfaceContainerHighest = Color(0xFF362A4A), surfaceVariant = Color(0xFF3A3048),
    onSurfaceVariant = Color(0xFFC9BDD8), outline = Color(0xFF988AA8),
    outlineVariant = Color(0xFF443651), surfaceTint = Color(0xFFD5BBFF)
)

private val lightViolet = lightColorScheme(
    primary = Color(0xFF653E99), onPrimary = Color.White,
    primaryContainer = Color(0xFFEBDDFF), onPrimaryContainer = Color(0xFF301452),
    secondary = Color(0xFF625277), secondaryContainer = Color(0xFFEBE0FA),
    onSecondaryContainer = Color(0xFF291D3B), tertiary = Color(0xFF854775),
    tertiaryContainer = Color(0xFFFAD9EE), onTertiaryContainer = Color(0xFF3A1231),
    background = Color(0xFFFBF7FF), onBackground = Color(0xFF20182B),
    surface = Color(0xFFFFFBFF), onSurface = Color(0xFF20182B),
    surfaceContainerLow = Color(0xFFF5EEFC), surfaceContainer = Color(0xFFF0E8F8),
    surfaceContainerHigh = Color(0xFFEAE0F4), surfaceContainerHighest = Color(0xFFE4D9EF),
    surfaceVariant = Color(0xFFE9DDF2), onSurfaceVariant = Color(0xFF51455F),
    outline = Color(0xFF81718F), outlineVariant = Color(0xFFD6C7E1)
)

internal fun subFlowColors(context: Context, mode: ThemeMode, dark: Boolean): ColorScheme =
    if (mode == ThemeMode.DYNAMIC && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) {
        darkViolet
    } else {
        lightViolet
    }
