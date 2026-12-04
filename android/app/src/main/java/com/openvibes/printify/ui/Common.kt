package com.openvibes.printify.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.printify.AppModel
import com.openvibes.printify.ApiException
import com.openvibes.printify.Job
import com.openvibes.printify.PrinterStatus
import java.text.DateFormat
import java.util.Date

object P {
    val Paper = Color(0xFFF6F3EC)
    val Surface = Color(0xFFFFFDF8)
    val Ink = Color(0xFF17140F)
    val Muted = Color(0xFF6D665A)
    val Line = Color(0xFFDDD6C8)
    val Accent = Color(0xFFE8542F)
    val AccentSoft = Color(0xFFFBE3DA)
    val Ok = Color(0xFF1F8A4C)
    val OkSoft = Color(0xFFDDF0E4)
    val Off = Color(0xFF9A9184)
    val Warn = Color(0xFFB7791F)
    val WarnSoft = Color(0xFFF6EBD3)
}

@Composable
fun PrintifyTheme(content: @Composable () -> Unit) {
    val scheme = lightColorScheme(
        primary = P.Ink, onPrimary = P.Paper,
        secondary = P.Accent, onSecondary = Color.White,
        tertiary = P.Accent,
        background = P.Paper, onBackground = P.Ink,
        surface = P.Paper, onSurface = P.Ink,
        surfaceVariant = Color(0xFFEDE8DD), onSurfaceVariant = P.Muted,
        surfaceContainer = Color(0xFFEFEADF), surfaceContainerHigh = Color(0xFFEAE4D8),
        surfaceContainerLow = P.Surface, surfaceContainerLowest = Color.White,
        surfaceContainerHighest = Color(0xFFE4DDCF),
        secondaryContainer = P.AccentSoft, onSecondaryContainer = P.Ink,
        primaryContainer = Color(0xFFE9E3D6), onPrimaryContainer = P.Ink,
        outline = P.Line, outlineVariant = P.Line,
        error = Color(0xFFC0392B),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Loads a picture from the server (or draws it on the phone), cached in memory. */
@Composable
fun RemoteImage(
    model: AppModel,
    path: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    keepPrevious: Boolean = false,
    paper: Boolean = false,
    onHeaders: (Map<String, String>) -> Unit = {},
    onError: (String) -> Unit = {},
) {
    var bmp by remember { mutableStateOf<Bitmap?>(model.images.get(path)) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(path) {
        val cached = model.images.get(path)
        if (cached != null) { bmp = cached; failed = false; return@LaunchedEffect }
        if (!keepPrevious) bmp = null
        loading = true
        try {
            val (b, h) = model.store.bitmap(path)
            model.images.put(path, b)
            bmp = b
            failed = false
            onHeaders(h)
        } catch (e: ApiException) {
            failed = true
            onError(e.message)
        } finally {
            loading = false
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        bmp?.let {
            val fade = Modifier.alpha(if (loading && keepPrevious) 0.55f else 1f)
            if (paper) {
                // Draw the sheet at its real shape, like paper on a desk.
                Image(it.asImageBitmap(), null, contentScale = ContentScale.FillBounds,
                    modifier = fade.aspectRatio(it.width.toFloat() / it.height)
                        .shadow(8.dp, RoundedCornerShape(2.dp)).background(Color.White))
            } else {
                Image(it.asImageBitmap(), null, contentScale = contentScale, modifier = fade.fillMaxSize())
            }
        }
        if (loading) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp, color = P.Accent)
        else if (failed && bmp == null) Icon(Icons.Outlined.BrokenImage, null, tint = P.Off)
    }
}

fun statusColor(state: String): Pair<Color, Color> = when (state) {
    "online" -> P.Ok to P.OkSoft
    "printing" -> P.Accent to P.AccentSoft
    "error" -> P.Warn to P.WarnSoft
    else -> P.Off to Color(0xFFECE7DD)
}

fun printerTitle(s: PrinterStatus) = when (s.state) {
    "online" -> "Ready to print"
    "printing" -> "Printing"
    "offline" -> "Printer offline"
    "error" -> "Needs attention"
    "not_installed" -> "Printer not set up"
    "unreachable" -> "Server unreachable"
    else -> "Checking printer…"
}

@Composable
fun StatusDot(state: String, size: Int = 10) {
    val (c, _) = statusColor(state)
    val alpha = if (state == "printing") {
        val t = rememberInfiniteTransition(label = "pulse")
        t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a").value
    } else 1f
    Box(Modifier.size(size.dp).alpha(alpha).clip(CircleShape).background(c))
}

fun jobStatusLabel(j: Job) = when (j.status) {
    "queued" -> "Waiting"
    "sent" -> "In queue"
    "printing" -> "Printing"
    "done" -> "Printed"
    "failed" -> "Failed"
    "cancelled" -> "Cancelled"
    else -> j.status
}

fun jobColors(status: String): Pair<Color, Color> = when (status) {
    "done" -> P.Ok to P.OkSoft
    "printing", "sent" -> P.Accent to P.AccentSoft
    "queued" -> P.Warn to P.WarnSoft
    "failed" -> Color(0xFFC0392B) to Color(0xFFF7DEDA)
    else -> P.Off to Color(0xFFECE7DD)
}

@Composable
fun Pill(text: String, fg: Color, bg: Color, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 10.dp, vertical = 3.dp)) {
        Text(text, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier = modifier, color = P.Muted, fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(P.Surface).border(1.dp, P.Line, RoundedCornerShape(18.dp))) {
        content()
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = P.Muted, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
fun RowSpaced(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
fun HSpace(w: Int) = Spacer(Modifier.width(w.dp))

fun ago(epochSeconds: Double): String {
    val diff = System.currentTimeMillis() / 1000.0 - epochSeconds
    return when {
        diff < 60 -> "just now"
        diff < 3600 -> "${(diff / 60).toInt()} min ago"
        diff < 86400 -> "${(diff / 3600).toInt()} h ago"
        diff < 7 * 86400 -> "${(diff / 86400).toInt()} d ago"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date((epochSeconds * 1000).toLong()))
    }
}

fun sizeLabel(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
}
