package com.example.image_back.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.image_back.ui.theme.LocalIsDarkTheme
import com.example.image_back.ui.theme.LocalQingyunColors

/**
 * The shared light-sky canvas behind every top-level screen. It is deliberately
 * quiet: two soft glows, a drifting cloud wisp and a handful of stardust dots.
 */
@Composable
fun QingyunBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalQingyunColors.current
    val dark = LocalIsDarkTheme.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(colors.skyTop, colors.skyBottom),
                    startY = 0f,
                    endY = 1850f,
                ),
            ),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawSkyAtmosphere(
                colors = colors,
                dark = dark,
            )
        }
        content()
    }
}

private fun DrawScope.drawSkyAtmosphere(
    colors: com.example.image_back.ui.theme.QingyunColors,
    dark: Boolean,
) {
    val width = size.width
    val height = size.height
    // Warm glow near the upper-right moon.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                colors.glow.copy(alpha = if (dark) 0.16f else 0.82f),
                colors.glow.copy(alpha = 0.0f),
            ),
            center = Offset(width * 0.88f, height * 0.10f),
            radius = width * 0.72f,
        ),
        radius = width * 0.72f,
        center = Offset(width * 0.88f, height * 0.10f),
    )
    // A little sunrise warmth lapping at the lower-left corner. A circle with
    // a fully fading radial brush avoids a hard elliptical edge on tall screens.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                colors.accent.copy(alpha = if (dark) 0.075f else 0.115f),
                colors.accent.copy(alpha = 0.0f),
            ),
            center = Offset(width * 0.02f, height * 0.87f),
            radius = width * 0.56f,
        ),
        radius = width * 0.56f,
        center = Offset(width * 0.02f, height * 0.87f),
    )
    // Translucent cloud wisps. These sit behind cards and never intercept touches.
    val cloud = if (dark) Color(0xFF9EC4E9) else Color.White
    drawCloudWisp(
        color = cloud.copy(alpha = if (dark) 0.055f else 0.34f),
        center = Offset(width * 0.16f, height * 0.27f),
        width = width * 0.72f,
    )
    drawCloudWisp(
        color = cloud.copy(alpha = if (dark) 0.04f else 0.22f),
        center = Offset(width * 0.94f, height * 0.55f),
        width = width * 0.62f,
    )
    // Sparse stardust in the upper sky.
    val stars = listOf(
        0.07f to 0.075f,
        0.18f to 0.115f,
        0.31f to 0.052f,
        0.43f to 0.095f,
        0.59f to 0.065f,
        0.72f to 0.125f,
        0.81f to 0.048f,
        0.94f to 0.16f,
        0.10f to 0.19f,
        0.66f to 0.205f,
    )
    for ((x, y) in stars) {
        drawCircle(
            color = colors.stardust.copy(alpha = if (dark) 0.34f else 0.72f),
            radius = if ((x * 100).toInt() % 2 == 0) 2.2.dp.toPx() else 1.5.dp.toPx(),
            center = Offset(width * x, height * y),
        )
    }
}

private fun DrawScope.drawCloudWisp(
    color: Color,
    center: Offset,
    width: Float,
) {
    drawOval(
        color = color.copy(alpha = color.alpha * 0.55f),
        topLeft = Offset(center.x - width * 0.50f, center.y - width * 0.055f),
        size = Size(width, width * 0.14f),
    )
    drawOval(
        color = color,
        topLeft = Offset(center.x - width * 0.22f, center.y - width * 0.10f),
        size = Size(width * 0.44f, width * 0.19f),
    )
    drawOval(
        color = color.copy(alpha = color.alpha * 0.8f),
        topLeft = Offset(center.x - width * 0.04f, center.y - width * 0.045f),
        size = Size(width * 0.32f, width * 0.13f),
    )
}

/**
 * The round moon affordance from the reference. Tapping the moon runs the
 * screen's refresh action; a spinner replaces the glyph while loading.
 */
@Composable
fun QingyunMoonButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val colors = LocalQingyunColors.current
    val moonShape = CircleShape
    Box(
        modifier = modifier
            .size(50.dp)
            .shadow(
                elevation = 10.dp,
                shape = moonShape,
                ambientColor = colors.accent.copy(alpha = 0.30f),
                spotColor = colors.accent.copy(alpha = 0.42f),
            )
            .clip(moonShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFFFFBF1),
                        Color(0xFFF7E2BC),
                        Color(0xFFE4C18B),
                    ),
                    center = Offset.Zero,
                    radius = 190f,
                ),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                color = Color.White.copy(alpha = 0.34f),
                radius = size.minDimension * 0.12f,
                center = Offset(size.width * 0.30f, size.height * 0.27f),
            )
            drawCircle(
                color = Color(0xFFC9A36A).copy(alpha = 0.26f),
                radius = size.minDimension * 0.11f,
                center = Offset(size.width * 0.68f, size.height * 0.68f),
            )
            drawCircle(
                color = Color(0xFFC9A36A).copy(alpha = 0.18f),
                radius = size.minDimension * 0.06f,
                center = Offset(size.width * 0.30f, size.height * 0.72f),
            )
            drawCircle(
                color = Color(0xFFFFFDF7).copy(alpha = 0.22f),
                radius = size.minDimension * 0.34f,
                center = Offset(size.width * 0.38f, size.height * 0.34f),
            )
        }
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(19.dp),
                strokeWidth = 2.dp,
                color = colors.accentDeep.copy(alpha = 0.80f),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = colors.accentDeep.copy(alpha = if (enabled) 0.72f else 0.35f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Small cream-and-gold decorative star, used sparingly next to headings.
 */
@Composable
fun QingyunSparkle(
    modifier: Modifier = Modifier,
    color: Color = LocalQingyunColors.current.accent,
    icon: ImageVector? = null,
) {
    if (icon != null) {
        Icon(icon, contentDescription = null, tint = color, modifier = modifier)
    } else {
        Canvas(modifier) {
            val w = size.width
            val h = size.height
            drawCircle(color = color.copy(alpha = 0.82f), radius = w * 0.12f, center = Offset(w * 0.5f, h * 0.5f))
            drawLine(color.copy(alpha = 0.55f), Offset(w * 0.5f, h * 0.12f), Offset(w * 0.5f, h * 0.88f), strokeWidth = w * 0.034f)
            drawLine(color.copy(alpha = 0.55f), Offset(w * 0.12f, h * 0.5f), Offset(w * 0.88f, h * 0.5f), strokeWidth = w * 0.034f)
        }
    }
}
