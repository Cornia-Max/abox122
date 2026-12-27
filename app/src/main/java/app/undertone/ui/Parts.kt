package app.undertone.ui

import android.graphics.Bitmap
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.undertone.App
import app.undertone.R
import app.undertone.data.Kind
import app.undertone.data.Voice
import app.undertone.engine.Picture
import app.undertone.engine.Scope
import app.undertone.engine.Sonagram

val Gutter = 20.dp
@Composable fun Icn(@DrawableRes id: Int, label: String? = null, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, size: Dp = 24.dp) = Icon(painterResource(id), label, modifier.size(size), tint)
fun clock(s: Int) = if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)

// Spectrograms ------------------------------------------------------------------------------------------------------

private const val ROWS = Sonagram.ROWS
/** Strength goes into alpha, so one picture works as dark ink on paper and as light on glass. */
fun ink(data: ByteArray, width: Int): Bitmap {
    val p = IntArray(width * ROWS)
    for (c in 0 until width) for (r in 0 until ROWS) p[(ROWS - 1 - r) * width + c] = (data[c * ROWS + r].toInt() and 255 shl 24) or 0xFFFFFF
    return Bitmap.createBitmap(p, width, ROWS, Bitmap.Config.ARGB_8888)
}
private fun DrawScope.print(b: ImageBitmap, color: Color, from: Float = 0f, to: Float = 1f, alpha: Float = 1f, top: Float = 0f, height: Float = size.height) {
    val a = (from * b.width).toInt(); val z = (to * b.width).toInt().coerceAtLeast(a); if (z == a) return
    drawImage(b, IntOffset(a, 0), IntSize(z - a, b.height), IntOffset((from * size.width).toInt(), top.toInt()), IntSize(((to - from) * size.width).toInt() + 1, height.toInt()), alpha, colorFilter = ColorFilter.tint(color), filterQuality = FilterQuality.Medium)
}

/** [part] picks a stretch of it, so a small picture can show one word clearly instead of a sentence squeezed flat. */
@Composable fun Print(p: Picture?, modifier: Modifier = Modifier, color: Color = LocalContentColor.current, part: IntRange? = null) {
    val b = remember(p, part) { p?.let { val a = part?.first ?: 0; val z = minOf(it.width, part?.last ?: it.width); ink(it.data.copyOfRange(a * ROWS, z * ROWS), z - a).asImageBitmap() } }
    Canvas(modifier.clipToBounds()) { if (b != null) print(b, color) }
}
/** The word "shrugged" in the line every voice reads. */
private val Word = 54..122

/** The original clip in pale ink, with the new voice printed over it up to [progress]. */
@Composable fun Overprint(before: Picture, after: ByteArray, progress: Float?, modifier: Modifier = Modifier) {
    val old = remember(before) { ink(before.data, before.width).asImageBitmap() }
    val step = ((progress ?: 0f) * 100).toInt(); val new = remember(before, step) { if (step > 0) ink(after, before.width).asImageBitmap() else null }
    val c = MaterialTheme.colorScheme
    Canvas(modifier.background(c.surfaceContainerLowest).clipToBounds()) {
        if (progress == null) print(old, c.onSurface) else {
            print(old, c.onSurface, progress, 1f, .32f); if (new != null) print(new, c.onSurface, 0f, progress)
            drawRect(c.onSurface, Offset(progress * size.width - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
        }
    }
}

/** Live chart: your voice above, the new one below, on one clock. The gap between a shape and its echo is the delay. */
@Composable fun LiveChart(scope: Scope, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme; val still = with(LocalContext.current) { remember { Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f } }
    val w = Scope.WIDTH; val lanes = remember { List(2) { Bitmap.createBitmap(w, ROWS, Bitmap.Config.ARGB_8888) } }; val images = remember { lanes.map { it.asImageBitmap() } }
    var head by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(scope) {
        var drawn = 0L; var last = 0L; val column = IntArray(ROWS); var at = 0.0
        while (true) withFrameNanos { now ->
            val written = scope.written
            if (written < drawn) { drawn = 0; at = 0.0; lanes.forEach { it.eraseColor(0) } }
            for (n in maxOf(drawn, written - w) until written) { val x = (n % w).toInt(); lanes.forEachIndexed { l, b -> for (r in 0 until ROWS) column[ROWS - 1 - r] = (scope.lanes[l][x * ROWS + r].toInt() and 255 shl 24) or 0xFFFFFF; b.setPixels(column, 0, 1, x, 0, 1, ROWS) } }
            drawn = written
            // Columns arrive ten at a time; the paper moves steadily instead of jumping.
            at = if (still) written.toDouble() else (at + (now - last).coerceAtMost(100_000_000) / 16e6).coerceIn((written - 14.0).coerceAtLeast(0.0), written.toDouble()); last = now
            head = at
        }
    }
    Canvas(modifier.clipToBounds()) {
        val shown = 250; val px = size.width / shown; val gap = 12.dp.toPx(); val h = (size.height - gap) / 2; val right = head
        for (l in 0..1) {
            val top = l * (h + gap)
            var n = (right - shown).coerceAtLeast(0.0).toLong()
            while (n < right.toLong()) { // the ring wraps, so draw it in up to two pieces
                val x = (n % w).toInt(); val run = minOf(w - x, (right.toLong() - n).toInt())
                drawImage(images[l], IntOffset(x, 0), IntSize(run, ROWS), IntOffset(((n - right + shown) * px).toInt(), top.toInt()), IntSize((run * px).toInt() + 1, h.toInt()), colorFilter = ColorFilter.tint(c.onSurface), filterQuality = FilterQuality.Medium)
                n += run
            }
        }
        // One tick a second, moving with the paper.
        val second = 62.5; var k = kotlin.math.ceil((right - shown) / second)
        while (k * second <= right) { val x = ((k * second - right + shown) * px).toFloat(); if (k >= 0) drawRect(c.outline, Offset(x, h + gap / 2 - 3.dp.toPx()), Size(1.dp.toPx(), 6.dp.toPx())); k++ }
    }
}

// Controls ----------------------------------------------------------------------------------------------------------

enum class Tone { Plain, Ink, Signal }

/** A key on the panel. It stands a little proud, sinks when pressed, and stays down while [on]. */
@Composable fun Key(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: Int? = null, enabled: Boolean = true, tone: Tone = Tone.Plain, on: Boolean? = null, tall: Boolean = false) {
    val c = MaterialTheme.colorScheme; val touch = remember { MutableInteractionSource() }; val pressed by touch.collectIsPressedAsState(); val down = pressed || on == true
    val (face, mark) = when { tone == Tone.Signal -> c.error to c.onError; on == true || tone == Tone.Ink -> c.primary to c.onPrimary; else -> c.surfaceContainer to c.onSurface }
    val edge = when { tone == Tone.Signal -> Color(0xFF8C1D0A); on == true || tone == Tone.Ink -> c.outline; else -> c.outlineVariant }
    Surface(onClick, modifier.heightIn(min = if (tall) 82.dp else 54.dp).semantics { if (on != null) { role = Role.Switch; toggleableState = if (on) ToggleableState.On else ToggleableState.Off } }, enabled, MaterialTheme.shapes.small,
        if (enabled) face else c.surfaceContainerLow, if (enabled) mark else c.onSurfaceVariant.copy(alpha = .75f), interactionSource = touch) {
        val lip = Modifier.drawBehind { if (!down && enabled) drawRect(edge, Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 3.dp.toPx())) }
        if (tall) Column(lip.padding(horizontal = 4.dp, vertical = 12.dp), Arrangement.Center, Alignment.CenterHorizontally) { if (icon != null) Icn(icon); Text(text, Modifier.padding(top = 6.dp), autoSize = TextAutoSize.StepBased(7.sp, MaterialTheme.typography.labelMedium.fontSize), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false) }
        else Row(lip.padding(horizontal = 14.dp, vertical = 14.dp), Arrangement.Center, Alignment.CenterVertically) { if (icon != null) { Icn(icon, size = 20.dp); Spacer(Modifier.width(10.dp)) }; Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
@Composable fun Keys(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth().padding(horizontal = Gutter), Arrangement.spacedBy(4.dp), content = content)

@Composable fun Rule(modifier: Modifier = Modifier) = HorizontalDivider(modifier, 1.dp, MaterialTheme.colorScheme.outlineVariant)

@Composable fun Head(title: String, onBack: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (onBack != null) 8.dp else Gutter, end = 8.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    if (onBack != null) IconButton(onBack) { Icn(R.drawable.ic_back, "Back") }
    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLarge); trailing()
}
@Composable fun Sub(title: String, modifier: Modifier = Modifier) = Text(title, modifier.padding(start = Gutter, end = Gutter, top = 28.dp, bottom = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
@Composable fun Words(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(horizontal = Gutter), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A problem and what to do about it. */
@Composable fun Problem(text: String, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(start = Gutter, end = if (onClose == null) Gutter else 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Icn(R.drawable.ic_alert, tint = c.onErrorContainer); Text(text, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = c.onErrorContainer)
        if (onClose != null) IconButton(onClose) { Icn(R.drawable.ic_close, "Dismiss", tint = c.onErrorContainer, size = 20.dp) }
    }
}

@Composable fun Meter(progress: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    val back = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(8.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f) }) { drawRect(back); drawRect(color, size = Size(size.width * progress.coerceIn(0f, 1f), size.height)) }
}

/** A fader: a marked scale and a cap you can grab. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Fader(title: String, about: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, onChange: (Float) -> Unit, steps: Int = 0, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().padding(horizontal = Gutter)) {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.Bottom) { Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge); Text(show(value), style = MaterialTheme.typography.titleLarge) }
    Slider(value, onChange, Modifier.semantics { contentDescription = title; stateDescription = show(value) }, valueRange = range, steps = steps,
        thumb = { Canvas(Modifier.size(22.dp, 40.dp)) { drawRoundRect(c.onSurface, cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx())); drawRect(c.surfaceContainerLowest, Offset(size.width / 2 - 1.dp.toPx(), 6.dp.toPx()), Size(2.dp.toPx(), size.height - 12.dp.toPx())) } },
        track = { Canvas(Modifier.fillMaxWidth().height(24.dp)) {
            val n = if (steps > 0) steps + 1 else 20; val major = if (steps > 0) n / 2 else 5
            for (i in 0..n) { val x = size.width * i / n; val h = if (i % major == 0) size.height else size.height * .45f; drawRect(c.outline, Offset(x - .5f.dp.toPx(), (size.height - h) / 2), Size(1.dp.toPx(), h)) }
            drawRect(c.outline, Offset(0f, size.height / 2 - 1.dp.toPx()), Size(size.width, 2.dp.toPx()))
        } })
    Text(about, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
}

// Voices ------------------------------------------------------------------------------------------------------------

@Composable fun Playing(app: App, key: String, name: String, onClick: () -> Unit) {
    val s by app.studio.state.collectAsState(); val on = s.playing == key
    IconButton(onClick, Modifier.size(56.dp)) { if (s.loading == key) CircularProgressIndicator(Modifier.size(22.dp), LocalContentColor.current, 2.dp) else Icn(if (on) R.drawable.ic_stop else R.drawable.ic_play, if (on) "Stop" else "Hear $name") }
}

/** A voice and its picture. The one in use is printed in reverse. */
@Composable fun VoiceRow(app: App, v: Voice, chosen: Boolean, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    Surface(onClick, Modifier.fillMaxWidth().semantics { selected = chosen; role = Role.RadioButton }, color = if (chosen) c.primary else c.background, contentColor = if (chosen) c.onPrimary else c.onSurface) {
        Row(Modifier.height(IntrinsicSize.Min).heightIn(min = 84.dp), verticalAlignment = Alignment.CenterVertically) {
            Print(app.previews[v.id]?.picture, Modifier.width(112.dp).fillMaxHeight().background(if (chosen) c.primary else c.surfaceContainerLowest), part = Word)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(v.name, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (chosen) "In use" else v.about, style = MaterialTheme.typography.bodyMedium, color = if (chosen) c.onPrimary else c.onSurfaceVariant)
            }
            trailing()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun VoiceSheet(app: App, voices: List<Voice>, current: String, close: () -> Unit, extra: @Composable () -> Unit = {}, choose: (Voice) -> Unit) = ModalBottomSheet(close, shape = androidx.compose.ui.graphics.RectangleShape, containerColor = MaterialTheme.colorScheme.background, dragHandle = null) {
    androidx.compose.foundation.lazy.LazyColumn {
        item { extra() }; item { Sub("Choose a voice") }
        items(voices.size) { i -> val v = voices[i]; VoiceRow(app, v, v.id == current, { choose(v); close() }) { Playing(app, v.id, v.name) { app.studio.preview(v) } }; Rule() }
        item { Spacer(Modifier.navigationBarsPadding()) }
    }
}
