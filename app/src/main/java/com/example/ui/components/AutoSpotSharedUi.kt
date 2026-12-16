package com.example.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.TelemetryMediumStyle
import com.example.ui.theme.TelemetrySmallStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatDuration(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val hours = safe / 3600
    val mins = (safe % 3600) / 60
    val secs = safe % 60
    return when {
        hours > 0 -> String.format(Locale.US, "%dh %02dm", hours, mins)
        mins > 0 -> String.format(Locale.US, "%dm %02ds", mins, secs)
        else -> String.format(Locale.US, "%ds", secs)
    }
}

fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val kb = safe / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$safe B"
    }
}

fun formatShortBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val kb = safe / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 10.0 -> String.format(Locale.US, "%.1f GB", gb)
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 10.0 -> String.format(Locale.US, "%.0f MB", mb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "0 B"
    }
}

fun formatDataRate(bytesPerMinute: Long): String {
    val safe = bytesPerMinute.coerceAtLeast(0L)
    if (safe == 0L) return "0 MB/min"
    val kb = safe / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB/min", mb)
        else -> String.format(Locale.US, "%.0f KB/min", kb.coerceAtLeast(1.0))
    }
}

fun formatBatteryPercent(percent: Int): String {
    return if (percent in 0..100) "$percent%" else "--%"
}

fun formatSessionDate(timestampMs: Long): String {
    if (timestampMs <= 0L) return "Unknown time"
    val fmt = SimpleDateFormat("MMM d • h:mm a", Locale.getDefault())
    return fmt.format(Date(timestampMs))
}

fun formatTimeRange(startMs: Long, endMs: Long): String {
    if (startMs <= 0L) return "Unknown time"
    val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
    val safeEnd = maxOf(startMs, endMs)
    return "${fmt.format(Date(startMs))} – ${fmt.format(Date(safeEnd))}"
}

fun formatHourLabel(hour: Int): String {
    val normalized = hour.coerceIn(0, 23)
    val suffix = if (normalized < 12) "AM" else "PM"
    val display = when {
        normalized == 0 -> 12
        normalized > 12 -> normalized - 12
        else -> normalized
    }
    return "$display $suffix"
}

/**
 * Safely invokes Android Settings navigation intents so missing system activities or
 * restricted profiles never crash the app, and instead surface a clear fallback message.
 */
fun safeLaunchSettings(
    context: Context,
    targetLabel: String,
    onError: (String) -> Unit,
    launch: (Context) -> Unit
) {
    try {
        launch(context)
    } catch (_: ActivityNotFoundException) {
        onError(context.getString(R.string.settings_unavailable_fallback, targetLabel))
    } catch (_: SecurityException) {
        onError(context.getString(R.string.settings_unavailable_fallback, targetLabel))
    } catch (_: Exception) {
        onError(context.getString(R.string.settings_unavailable_fallback, targetLabel))
    }
}

@Composable
fun AutomationPulseOrb(
    icon: ImageVector,
    contentDescription: String,
    accentColor: Color,
    containerColor: Color,
    isPulsing: Boolean,
    modifier: Modifier = Modifier
) {
    val animatedAccent by animateColorAsState(
        targetValue = accentColor,
        animationSpec = tween(durationMillis = 350),
        label = "orb_accent"
    )
    val animatedContainer by animateColorAsState(
        targetValue = containerColor,
        animationSpec = tween(durationMillis = 350),
        label = "orb_container"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "hotspot_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.48f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_scale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_alpha"
    )

    Box(
        modifier = modifier.size(64.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isPulsing) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    color = animatedAccent.copy(alpha = pulseAlpha),
                    radius = (size.minDimension / 2f) * pulseScale
                )
                drawCircle(
                    color = animatedAccent.copy(alpha = pulseAlpha * 0.5f),
                    radius = (size.minDimension / 2f) * (0.85f + (pulseScale - 0.85f) * 0.55f)
                )
            }
        }
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(animatedContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = animatedAccent,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
fun LivePulsingBeacon(
    label: String,
    accentColor: Color,
    containerColor: Color,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "live_beacon")
    val dotScale by infiniteTransition.animateFloat(
        initialValue = 0.75f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "beacon_scale"
    )
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "beacon_alpha"
    )

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(100.dp),
        modifier = modifier.semantics(mergeDescendants = true) {
            this.contentDescription = contentDescription
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Canvas(modifier = Modifier.size(8.dp)) {
                drawCircle(
                    color = accentColor.copy(alpha = dotAlpha),
                    radius = (size.minDimension / 2f) * dotScale
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun StatusPill(
    label: String,
    contentColor: Color,
    containerColor: Color,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(100.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun TelemetryMetricCell(
    label: String,
    value: String,
    icon: ImageVector,
    tint: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.semantics(mergeDescendants = true) {}
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = value,
                style = if (compact) TelemetrySmallStyle else TelemetryMediumStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
