package app.undertone.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.undertone.App
import app.undertone.R
import app.undertone.data.Voice
import app.undertone.engine.Picture
import app.undertone.engine.Sonagram
import kotlin.math.abs
import kotlin.math.sin

val Gutter = 20.dp
@Composable fun Icn(@DrawableRes id: Int, label: String? = null, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, size: Dp = 24.dp) = Icon(painterResource(id), label, modifier.size(size), tint)
fun clock(s: Int) = if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)

/** Roughly how long something takes. */
fun span(s: Int) = if (s < 55) "about ${maxOf(5, (s + 4) / 10 * 10)} s" else if (s < 3300) "about ${(s + 30) / 60} min" else "about ${(s + 1800) / 3600} h"
/** A stretch of time in words, for things that are about to be over. */
fun soon(s: Int) = if (s < 10) "a few seconds left" else if (s < 55) "about ${(s + 4) / 10 * 10} s left" else if (s < 3300) "about ${(s + 30) / 60} min left" else "about ${(s + 1800) / 3600} h left"

/** How loud one column of a picture of speech is, from 0 to 1. */
fun loudness(d: ByteArray, column: Int): Float { var s = 0f; val at = column * Sonagram.ROWS; for (r in 2 until 60) s += d[at + r].toInt() and 255; return (s / (58 * 255f) * 1.9f).coerceIn(0f, 1f) }

/** Loudness along a picture of speech, squeezed into [n] bars. */
private fun bars(p: Picture, n: Int) = FloatArray(n) { i ->
    val a = i * p.width / n; val z = maxOf(a + 1, (i + 1) * p.width / n); var top = 0f
    for (c in a until minOf(z, p.width)) top = maxOf(top, loudness(p.data, c))
    top.coerceAtLeast(.05f)
}

/** A clip as bars. While it converts, the voice's face eats its way along and leaves its own colour behind. */
@Composable fun Eaten(picture: Picture, progress: Float?, look: Look, modifier: Modifier = Modifier, rest: Color = MaterialTheme.colorScheme.onSurface, count: Int = 64) {
    val heights = remember(picture) { bars(picture, count) }; val still = rememberStill()
    var t by remember { mutableFloatStateOf(0f) }
    if (progress != null && !still) LaunchedEffect(Unit) { while (true) withFrameNanos { t = it / 1e9f % 1000f } }
    Canvas(modifier.clipToBounds()) {
        val r = minOf(size.height * .5f, 46.dp.toPx()); val step = size.width / heights.size; val w = step * .62f; val front = if (progress == null) -1f else r * .9f + progress * (size.width - r * 1.9f)
        for (i in heights.indices) {
            val x = i * step + (step - w) / 2; if (progress != null && abs(x + w / 2 - front) < r) continue
            val h = heights[i] * size.height * .92f; drawRoundRect(if (x < front) look.skin else rest, Offset(x, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
        }
        if (progress != null) {
            val c = Offset(front, size.height / 2); clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }) { drawCircle(look.skin, r, c); face(look, Pose(if (still) .5f else .5f + .5f * sin(t * 11f), .6f, gaze = 1f), c + Offset(0f, r * .02f), r * 2 / 104f) }
        }
    }
}

// Controls ----------------------------------------------------------------------------------------------------------

enum class Tone { Plain, Ink }

/** [on] makes it a switch: filled in while it is on. [tall] puts the icon above the word. */
@Composable fun Key(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: Int? = null, enabled: Boolean = true, tone: Tone = Tone.Plain, on: Boolean? = null, tall: Boolean = false, big: Boolean = false) {
    val c = MaterialTheme.colorScheme; val full = on == true || tone == Tone.Ink
    Surface(onClick, modifier.heightIn(min = if (tall) 70.dp else if (big) 68.dp else 54.dp).semantics { if (on != null) { role = Role.Switch; toggleableState = if (on) ToggleableState.On else ToggleableState.Off } }, enabled, if (tall) MaterialTheme.shapes.large else CircleShape,
        if (!enabled) c.surfaceContainerLow else if (full) c.primary else c.surfaceContainer, if (!enabled) c.onSurfaceVariant.copy(alpha = .8f) else if (full) c.onPrimary else c.onSurface) {
        if (tall) Column(Modifier.padding(horizontal = 6.dp, vertical = 10.dp), Arrangement.Center, Alignment.CenterHorizontally) { if (icon != null) Icn(icon); Text(text, Modifier.padding(top = 5.dp), autoSize = TextAutoSize.StepBased(8.sp, MaterialTheme.typography.labelMedium.fontSize), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false) }
        else Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), Arrangement.Center, Alignment.CenterVertically) { if (icon != null) { Icn(icon, size = if (big) 24.dp else 21.dp); Spacer(Modifier.width(10.dp)) }; Text(text, style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
@Composable fun Keys(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth().padding(horizontal = Gutter), Arrangement.spacedBy(8.dp), content = content)

@Composable fun Head(title: String, onBack: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = if (onBack != null) 6.dp else Gutter, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    if (onBack != null) IconButton(onBack, Modifier.size(52.dp)) { Icn(R.drawable.ic_back, "Back", size = 28.dp) }
    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLarge); trailing()
}
@Composable fun Sub(title: String, modifier: Modifier = Modifier) = Text(title, modifier.padding(start = Gutter, end = Gutter, top = 34.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
@Composable fun Words(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(horizontal = Gutter), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A problem and what to do about it. */
@Composable fun Problem(text: String, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(start = Gutter, end = if (onClose == null) Gutter else 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Icn(R.drawable.ic_alert, tint = c.onErrorContainer); Text(text, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = c.onErrorContainer)
        if (onClose != null) IconButton(onClose) { Icn(R.drawable.ic_close, "Dismiss", tint = c.onErrorContainer, size = 20.dp) }
    }
}

@Composable fun Meter(progress: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    val back = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(14.dp).clip(CircleShape).semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f) }) { drawRect(back); drawRoundRect(color, size = Size(size.width * progress.coerceIn(0f, 1f), size.height), cornerRadius = CornerRadius(size.height / 2)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Fader(title: String, about: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, onChange: (Float) -> Unit, steps: Int = 0, modifier: Modifier = Modifier, enabled: Boolean = true) = Column(modifier.fillMaxWidth().padding(horizontal = Gutter)) {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.Bottom) { Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge); Text(show(value), style = MaterialTheme.typography.titleLarge) }
    Text(about, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
    Slider(value, onChange, Modifier.padding(top = 4.dp).semantics { contentDescription = title; stateDescription = show(value) }, enabled, valueRange = range, steps = steps,
        thumb = { Canvas(Modifier.size(34.dp)) { drawCircle(if (enabled) c.onSurface else c.outline) } },
        track = { val at = (value - range.start) / (range.endInclusive - range.start); val from = if (range.start < 0) .5f else 0f
            Canvas(Modifier.fillMaxWidth().height(16.dp)) { val r = CornerRadius(size.height / 2); drawRoundRect(c.surfaceContainerHighest, cornerRadius = r); val a = minOf(at, from) * size.width; drawRoundRect(if (enabled) c.onSurface else c.outline, Offset(a, 0f), Size(abs(at - from) * size.width, size.height), r) } })
}

// Voices ------------------------------------------------------------------------------------------------------------

@Composable fun Playing(app: App, key: String, name: String, onClick: () -> Unit) {
    val s by app.studio.state.collectAsState(); val on = s.playing == key
    IconButton(onClick, Modifier.size(52.dp)) { if (s.loading == key) CircularProgressIndicator(Modifier.size(22.dp), LocalContentColor.current, 3.dp) else Icn(if (on) R.drawable.ic_stop else R.drawable.ic_play, if (on) "Stop" else "Hear $name") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun VoiceSheet(app: App, voices: List<Voice>, current: String, close: () -> Unit, extra: @Composable () -> Unit = {}, choose: (Voice) -> Unit) = ModalBottomSheet(close, containerColor = MaterialTheme.colorScheme.background, dragHandle = null) {
    LazyColumn {
        item { extra() }; item { Sub("Choose a voice") }
        items(voices.size) { i -> val v = voices[i]; val here = v.id == current; val c = MaterialTheme.colorScheme
            Surface({ choose(v); close() }, Modifier.fillMaxWidth().semantics { selected = here; role = Role.RadioButton }, color = if (here) lookOf(v).skin else c.background, contentColor = if (here) Color.Black else c.onSurface) {
                Row(Modifier.padding(start = Gutter, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val pose by rememberSpeaking(app, v.id); Face(lookOf(v), Modifier.size(60.dp).clip(CircleShape), { pose })
                    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) { Text(v.name, style = MaterialTheme.typography.titleLarge); Text(v.about, style = MaterialTheme.typography.bodyMedium, color = if (here) Color.Black else c.onSurfaceVariant) }
                    Playing(app, v.id, v.name) { app.studio.preview(v) }
                }
            }
        }
        item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
    }
}
