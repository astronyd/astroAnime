package io.github.astronyd.astroanime.designsystem

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.astronyd.astroanime.core.CreatorBranding

object AstroPalette {
    val Obsidian = Color(0xFF080810)
    val Surface = Color(0xFF11111D)
    val SurfaceElevated = Color(0xFF1A1A2C)
    val Violet = Color(0xFF7C5CFF)
    val VioletSoft = Color(0xFFA78BFA)
    val ElectricBlue = Color(0xFF38BDF8)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val HeartRed = Color(0xFFF43F5E)
}

private val AstroDarkColors = darkColorScheme(
    primary = AstroPalette.Violet,
    onPrimary = Color.White,
    secondary = AstroPalette.ElectricBlue,
    onSecondary = AstroPalette.Obsidian,
    background = AstroPalette.Obsidian,
    onBackground = AstroPalette.TextPrimary,
    surface = AstroPalette.Surface,
    onSurface = AstroPalette.TextPrimary,
    surfaceVariant = AstroPalette.SurfaceElevated,
    onSurfaceVariant = AstroPalette.TextSecondary,
)

@Composable
fun AstroTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AstroDarkColors,
        content = content,
    )
}

/** Original astronomical play-star emblem rendered locally with zero network assets. */
@Composable
fun AstroLogo(modifier: Modifier = Modifier, size: Dp = 48.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF1E1B3A), Color(0xFF0A0A14)),
                center = Offset(w * 0.34f, h * 0.28f),
                radius = w * 0.85f,
            ),
            cornerRadius = CornerRadius(w * 0.22f, h * 0.22f),
        )
        rotate(-26f) {
            drawOval(
                brush = Brush.linearGradient(listOf(AstroPalette.Violet, AstroPalette.ElectricBlue)),
                topLeft = Offset(w * 0.14f, h * 0.36f),
                size = Size(w * 0.72f, h * 0.28f),
                style = Stroke(width = w * 0.045f),
            )
        }
        val tri = Path().apply {
            moveTo(w * 0.41f, h * 0.30f)
            lineTo(w * 0.70f, h * 0.50f)
            lineTo(w * 0.41f, h * 0.70f)
            close()
        }
        drawPath(tri, color = AstroPalette.TextPrimary)
        drawCircle(color = AstroPalette.ElectricBlue, radius = w * 0.055f, center = Offset(w * 0.74f, h * 0.27f))
        drawCircle(color = AstroPalette.VioletSoft, radius = w * 0.032f, center = Offset(w * 0.28f, h * 0.70f))
    }
}

/**
 * Mandatory creator signature preserved verbatim:
 * "Made with ❤️ by Justin" with "Justin" opening https://github.com/astronyd on explicit click only.
 */
@Composable
fun CreatorSignature(modifier: Modifier = Modifier, fontSizeSp: Int = 13) {
    val context = LocalContext.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = CreatorBranding.SIGNATURE_PREFIX,
            color = AstroPalette.TextSecondary,
            fontSize = fontSizeSp.sp,
        )
        Text(
            text = CreatorBranding.HEART,
            color = AstroPalette.HeartRed,
            fontSize = fontSizeSp.sp,
        )
        Text(
            text = CreatorBranding.SIGNATURE_MIDDLE,
            color = AstroPalette.TextSecondary,
            fontSize = fontSizeSp.sp,
        )
        Text(
            text = CreatorBranding.CREATOR_NAME,
            color = AstroPalette.VioletSoft,
            fontSize = fontSizeSp.sp,
            fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier.clickable {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(CreatorBranding.GITHUB_URL)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }
            },
        )
    }
}
