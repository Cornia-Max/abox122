package app.undertone.ui

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import app.undertone.App
import app.undertone.data.Kind
import app.undertone.data.Voice
import app.undertone.engine.Picture
import app.undertone.engine.Scope
import app.undertone.engine.Sonagram
import kotlin.math.abs

/*
 * Every voice has a face, and the face does the work a status line, a level meter and a colour label would do elsewhere:
 * asleep when the microphone is off, awake when it is on, and its mouth moves with the sound other people hear.
 */
enum class Cut { Crop, Part, Bob, Curls, Quiff, Curtain, Fringe, Bald }
enum class Eyes { Round, Tall, Half, Wide, Dots }
enum class Brow { None, Flat, Arch, Heavy, Slant }
enum class Nose { None, Line, Wedge, Round, Long }
enum class Mouth { Plain, Full, Wide, Small }
data class Look(val skin: Color, val hair: Color, val lip: Color, val cut: Cut, val eyes: Eyes, val brow: Brow, val nose: Nose, val mouth: Mouth, val beard: Boolean = false, val glasses: Boolean = false, val moustache: Boolean = false, val freckles: Boolean = false, val earrings: Boolean = false)

/** [open] and [wide] shape the mouth, [lids] runs from shut to open, [brows] lifts them, [gaze] looks left or right. */
data class Pose(val open: Float = 0f, val wide: Float = .5f, val lids: Float = 1f, val brows: Float = 0f, val gaze: Float = 0f)
val Asleep = Pose(lids = 0f)

private val BuiltInLooks = mapOf(
    "Atlas" to Look(Color(0xFF5E90FF), Color(0xFF101F54), Color(0xFF101F54), Cut.Crop, Eyes.Half, Brow.Heavy, Nose.Long, Mouth.Plain, beard = true),
    "Rowan" to Look(Color(0xFFFF9A3D), Color(0xFF7C2606), Color(0xFF7C2606), Cut.Part, Eyes.Round, Brow.Flat, Nose.Round, Mouth.Plain, moustache = true, freckles = true),
    "Milo" to Look(Color(0xFFFFCF1F), Color(0xFF1C1A17), Color(0xFF1C1A17), Cut.Quiff, Eyes.Wide, Brow.Arch, Nose.Wedge, Mouth.Wide),
    "Ezra" to Look(Color(0xFF63C795), Color(0xFF0B4636), Color(0xFF0B4636), Cut.Curls, Eyes.Half, Brow.Flat, Nose.Long, Mouth.Small),
    "Juno" to Look(Color(0xFFFF86A8), Color(0xFFB00F3D), Color(0xFFB00F3D), Cut.Bob, Eyes.Tall, Brow.Arch, Nose.Line, Mouth.Full, earrings = true),
    "Wren" to Look(Color(0xFFB5E0FF), Color(0xFF1F62AE), Color(0xFFE0557A), Cut.Curtain, Eyes.Dots, Brow.None, Nose.Line, Mouth.Small, freckles = true),
    "Isla" to Look(Color(0xFFC3A2FF), Color(0xFF3A1A80), Color(0xFF6B2BD6), Cut.Fringe, Eyes.Tall, Brow.None, Nose.Wedge, Mouth.Full),
    "Vera" to Look(Color(0xFFF0593C), Color(0xFFFBE3D6), Color(0xFF6E0F05), Cut.Curls, Eyes.Round, Brow.Slant, Nose.Long, Mouth.Wide, glasses = true),
)
private val Palettes = listOf(0xFF2FC4C9 to 0xFF07474D, 0xFFE58BFF to 0xFF5E1178, 0xFF9AD65C to 0xFF27500B, 0xFFFFB199 to 0xFF8C2B12, 0xFF8FA6FF to 0xFF27247D, 0xFFE8C48E to 0xFF5B3310, 0xFFFF7D5C to 0xFF4A1230, 0xFF9FE3CF to 0xFF134F5C)

/** The face a voice with this id gets, or will get once it is saved. */
fun lookOf(id: String): Look = made(id)
/** The same voice always gets the same face, including the ones you make. A blend takes after both of its parents. */
fun lookOf(v: Voice): Look = when {
    v.kind == Kind.BuiltIn -> BuiltInLooks[v.name] ?: made(v.id)
    v.parents.size == 2 -> { val (a, b) = v.parents.map { id -> BuiltInLooks[id.removePrefix("preset:")] ?: made(id) }; mix(a, b, v.share) }
    else -> made(v.id)
}
fun mix(a: Look, b: Look, t: Float) = a.copy(skin = lerp(a.skin, b.skin, t), hair = if (t < .5f) a.hair else b.hair, lip = b.lip, mouth = b.mouth, nose = b.nose, beard = b.beard, moustache = b.moustache)
private fun made(id: String): Look {
    var h = id.hashCode().toLong() and 0xFFFFFFFF; fun pick(n: Int): Int { h = (h * 6364136223846793005L + 1442695040888963407L); return ((h ushr 33) % n).toInt() }
    val (skin, hair) = Palettes[pick(Palettes.size)]; val m = Mouth.entries[pick(4)]
    return Look(Color(skin), Color(hair), Color(hair), Cut.entries[pick(8)], Eyes.entries[pick(5)], Brow.entries[pick(5)], Nose.entries[pick(5)], m, glasses = pick(5) == 0, freckles = pick(3) == 0, earrings = pick(3) == 0)
}

// Drawing -----------------------------------------------------------------------------------------------------------

private val Ink = Color(0xFF15100F); private val Teeth = Color(0xFFFFFBF5); private val Tongue = Color(0xFFFF5C63)

/** A face 100 units wide around [at]. Hair and beard run on to the edges of the canvas. */
fun DrawScope.face(l: Look, p: Pose, at: Offset, u: Float) {
    fun x(v: Float) = at.x + v * u
    fun y(v: Float) = at.y + v * u
    fun oval(cx: Float, cy: Float, rx: Float, ry: Float, c: Color, style: androidx.compose.ui.graphics.drawscope.DrawStyle = androidx.compose.ui.graphics.drawscope.Fill) = drawOval(c, Offset(x(cx - rx), y(cy - ry)), Size(2 * rx * u, 2 * ry * u), style = style)
    fun shape(c: Color, style: androidx.compose.ui.graphics.drawscope.DrawStyle = androidx.compose.ui.graphics.drawscope.Fill, build: Path.() -> Unit) = drawPath(Path().apply(build), c, style = style)
    fun Path.m(a: Float, b: Float) = moveTo(x(a), y(b))
    fun Path.l(a: Float, b: Float) = lineTo(x(a), y(b))
    fun Path.q(a: Float, b: Float, c: Float, d: Float) = quadraticTo(x(a), y(b), x(c), y(d))
    fun pen(w: Float, cap: StrokeCap = StrokeCap.Round) = Stroke(w * u, cap = cap, join = StrokeJoin.Round)
    val far = 400f; val shade = lerp(l.skin, l.hair, .28f); val pale = l.hair.luminance() > .5f; val dark = if (pale) l.lip else l.hair
    // The finer lines only where there is room for them; on a small face they'd be specks.
    val fine = u > .75f * density; val strand = if (pale) lerp(l.hair, l.skin, .38f) else lerp(l.hair, l.skin, .2f)
    fun strands(w: Float = 1.3f, build: Path.() -> Unit) { if (fine) shape(strand, pen(w), build) }

    if (fine && !l.beard) for (side in listOf(-1f, 1f)) oval(side * 29f, 14f, 7.5f, 5f, lerp(l.skin, dark, .1f))
    if (fine && l.freckles) for (side in listOf(-1f, 1f)) for ((a, b) in listOf(24f to 11f, 29.5f to 13.5f, 34f to 10f, 27f to 17f, 33f to 17.5f)) oval(side * a, b, 1.05f, 1.05f, lerp(l.skin, dark, .42f))

    // Beard first, so the mouth and nose sit on it.
    if (l.beard) shape(l.hair) { m(-far, 8f); l(-44f, 8f); q(-40f, 24f, -22f, 19f); q(0f, 12f, 22f, 19f); q(40f, 24f, 44f, 8f); l(far, 8f); l(far, far); l(-far, far); close() }
    if (l.beard) strands { for (i in listOf(-34f, -25f, 25f, 34f)) { m(i, 27f); q(i * 1.02f, 35f, i * .92f, 44f) }; for (i in listOf(-13f, -5f, 5f, 13f)) { m(i, 48f); q(i * 1.1f, 54f, i * .8f, 60f) } }

    when (l.cut) {
        Cut.Crop -> shape(l.hair) { m(-far, -far); l(far, -far); l(far, -10f); l(46f, -10f); l(44f, -34f); q(0f, -42f, -44f, -34f); l(-46f, -10f); l(-far, -10f); close() }.also { strands { for (i in -5..5) { m(i * 8f, -44f - (i % 2) * 2f); l(i * 8.6f, -51f) } } }
        Cut.Part -> shape(l.hair) { m(-far, -far); l(far, -far); l(far, 0f); l(47f, 0f); q(46f, -24f, 20f, -31f); q(-6f, -37f, -20f, -50f); q(-28f, -34f, -46f, -28f); l(-48f, -6f); l(-far, -6f); close() }.also { strands { m(-14f, -52f); q(8f, -41f, 30f, -33f); m(-8f, -58f); q(20f, -46f, 45f, -28f); m(-26f, -48f); q(-34f, -38f, -48f, -34f) } }
        Cut.Bob -> shape(l.hair) { m(-far, -far); l(far, -far); l(far, 34f); l(56f, 34f); q(38f, 30f, 39f, 2f); q(39f, -34f, 0f, -36f); q(-39f, -34f, -39f, 2f); q(-38f, 30f, -56f, 34f); l(-far, 34f); close() }.also { strands(1.5f) { for (side in listOf(-1f, 1f)) { m(side * 4f, -43f); q(side * 42f, -42f, side * 45f, 0f); m(side * 12f, -51f); q(side * 50f, -46f, side * 51f, 2f) } } }
        Cut.Curls -> { drawRect(l.hair, Offset(0f, 0f), Size(size.width, (y(-42f)).coerceAtLeast(0f))); for (i in -9..9) oval(i * 17f, if (i % 2 == 0) -40f else -44f, 10.5f, 10.5f, l.hair); oval(-51f, -24f, 9f, 9f, l.hair); oval(51f, -24f, 9f, 9f, l.hair); strands(1.5f) { for (i in -3..3) { val cx = i * 17f; val cy = if (i % 2 == 0) -41f else -45f; m(cx - 5f, cy + 1f); q(cx - 3f, cy - 6f, cx + 4f, cy - 3f) } } }
        Cut.Quiff -> shape(l.hair) { m(-far, -far); l(far, -far); l(far, -22f); l(48f, -22f); l(36f, -42f); l(24f, -30f); l(10f, -45f); l(-6f, -29f); l(-22f, -44f); l(-34f, -31f); l(-48f, -40f); l(-far, -40f); close() }.also { strands { m(35f, -46f); l(28f, -55f); m(23f, -35f); l(18f, -50f); m(9f, -49f); l(4f, -60f); m(-7f, -34f); l(-10f, -50f); m(-23f, -48f); l(-27f, -58f) } }
        Cut.Curtain -> shape(l.hair) { m(-far, -far); l(far, -far); l(far, 60f); l(49f, 60f); q(46f, -8f, 30f, -22f); q(8f, -34f, 0f, -52f); q(-8f, -34f, -30f, -22f); q(-46f, -8f, -49f, 60f); l(-far, 60f); close() }.also { strands(1.5f) { for (side in listOf(-1f, 1f)) { m(side * 5f, -54f); q(side * 48f, -26f, side * 55f, 46f); m(side * 14f, -58f); q(side * 58f, -28f, side * 63f, 40f) } } }
        Cut.Fringe -> { shape(l.hair) { m(-far, -far); l(far, -far); l(far, 12f); l(44f, 12f); l(44f, -24f); l(-44f, -24f); l(-44f, 12f); l(-far, 12f); close() }; for (i in listOf(-22f, 0f, 22f)) shape(l.skin) { m(i - 1.4f, -23.5f); l(i, -36f); l(i + 1.4f, -23.5f); close() }; strands { for (i in listOf(-37f, -11f, 11f, 37f)) { m(i, -28f); l(i, -44f) }; for (side in listOf(-1f, 1f)) { m(side * 49f, -30f); l(side * 49f, 4f) } } }
        Cut.Bald -> { oval(-51f, 0f, 7f, 12f, shade); oval(51f, 0f, 7f, 12f, shade); shape(shade, pen(1.6f)) { m(-14f, -37f); q(0f, -40f, 14f, -37f) }; if (fine) shape(shade, pen(1.6f)) { m(-10f, -32f); q(0f, -34.5f, 10f, -32f) } }
    }
    if (l.earrings && !l.beard) { val ex = if (l.cut == Cut.Bald) 51f else 47f; for (side in listOf(-1f, 1f)) { oval(side * ex, 20f, 4.6f, 4.6f, lerp(l.skin, Color.White, .55f)); if (fine) oval(side * ex - 1.3f, 18.6f, 1.3f, 1.3f, Color.White) } }

    // Eyes
    val (rx, ry, gap) = when (l.eyes) { Eyes.Round -> Triple(9.5f, 9.5f, 20f); Eyes.Tall -> Triple(8.5f, 12f, 18.5f); Eyes.Half -> Triple(10.5f, 9f, 20f); Eyes.Wide -> Triple(12.5f, 12.5f, 19f); Eyes.Dots -> Triple(4.6f, 6f, 19f) }
    val ey = -6f; val lid = p.lids * if (l.eyes == Eyes.Half) .66f else 1f
    for (side in listOf(-1f, 1f)) {
        val cx = side * gap
        if (p.lids < .08f) shape(Ink, pen(2.8f)) { m(cx - rx, ey + 1f); q(cx, ey + 1f + ry * .75f, cx + rx, ey + 1f) }
        else if (l.eyes == Eyes.Dots) oval(cx + p.gaze * 2f, ey, rx, ry * p.lids.coerceAtLeast(.2f), Ink).also { if (fine && p.lids > .7f) oval(cx + p.gaze * 2f - 1.5f, ey - 2.2f, 1.5f, 1.5f, Teeth) }
        else {
            val ball = Path().apply { addOval(Rect(x(cx - rx), y(ey - ry), x(cx + rx), y(ey + ry))) }
            drawPath(ball, Teeth)
            drawContext.canvas.save(); drawContext.canvas.clipPath(ball)
            val pr = minOf(rx, ry) * .62f; val px = cx + p.gaze * rx * .4f; val py = ey + ry * .12f
            if (fine) { oval(px, py, pr * 1.2f, pr * 1.2f, lerp(dark, l.skin, .3f)); oval(px, py, pr * .76f, pr * .76f, Ink); oval(px - pr * .42f, py - pr * .5f, pr * .34f, pr * .34f, Teeth) } else oval(px, py, pr, pr, Ink)
            if (lid < .97f) { val edge = ey - ry + 2 * ry * (1 - lid); drawRect(shade, Offset(x(cx - rx), y(ey - ry)), Size(2 * rx * u, (edge - ey + ry) * u)); drawRect(Ink, Offset(x(cx - rx), y(edge) - 1.1f * u), Size(2 * rx * u, 2.2f * u)) }
            drawContext.canvas.restore()
            if (fine) { if (l.eyes == Eyes.Tall) shape(Ink, pen(1.5f)) { for ((a, b) in listOf(.62f to .82f, .86f to .55f)) { m(cx + side * rx * a, ey - ry * b); l(cx + side * (rx * a + 3.4f), ey - ry * b - 2.6f) } } else if (!l.glasses && lid > .97f) shape(shade, pen(1.5f)) { m(cx - rx * .75f, ey - ry * .92f - 2f); q(cx, ey - ry - 4.6f, cx + rx * .75f, ey - ry * .92f - 2f) } }
        }
        if (l.glasses && fine) shape(Color.White.copy(alpha = .5f), pen(2f)) { m(cx - 10f, ey - 5f); l(cx - 5f, ey - 10f) }
        if (l.glasses) shape(Ink, pen(2.6f)) { m(cx + side * 15.5f, ey - 2f); l(cx + side * 60f, ey - 6f) }
        if (l.glasses) drawOval(Ink, Offset(x(cx - 15.5f), y(ey - 15.5f)), Size(31f * u, 31f * u), style = pen(2.6f))
        val by = ey - ry - 7f - p.brows * 5f - if (l.glasses) 6f else 0f; val c = if (l.cut == Cut.Curls && l.glasses) l.lip else l.hair
        when (l.brow) {
            Brow.None -> {}
            Brow.Flat -> shape(c, pen(3.6f, StrokeCap.Butt)) { m(cx - 10f, by + 2f); l(cx + 10f, by + 2f) }
            Brow.Arch -> shape(c, pen(3f)) { m(cx - 9f, by + 3f); q(cx, by - 5f, cx + 9f, by + 3f) }
            Brow.Heavy -> shape(c, pen(6.5f, StrokeCap.Butt)) { m(cx - side * 13f, by + 5f); l(cx + side * 13f, by + 1f) }
            Brow.Slant -> shape(c, pen(3.4f, StrokeCap.Butt)) { m(cx - side * 10f, by + 3f); l(cx + side * 11f, by - 3f) }
        }
    }
    if (l.glasses) shape(Ink, pen(2.6f)) { m(-gap + 15.5f, ey - 1f); q(0f, ey - 5f, gap - 15.5f, ey - 1f) }

    // Nose
    when (l.nose) {
        Nose.None -> {}
        Nose.Line -> shape(l.hair, pen(2.4f)) { m(1f, 2f); q(6f, 11f, -1f, 12f) }
        Nose.Wedge -> shape(shade) { m(0f, -6f); l(8f, 13f); l(-3f, 13f); close() }
        Nose.Round -> { oval(0f, 8f, 7.5f, 6.5f, shade); if (fine) oval(-2.4f, 5.6f, 1.9f, 1.4f, lerp(shade, Color.White, .4f)) }
        Nose.Long -> shape(shade) { m(-4f, -14f); l(4f, -14f); l(8f, 12f); q(0f, 17f, -8f, 12f); close() }
    }

    // Mouth: a line when shut, a shape with teeth and tongue when the voice opens it.
    val my = 27f; val base = when (l.mouth) { Mouth.Plain -> 13f; Mouth.Full -> 12f; Mouth.Wide -> 18f; Mouth.Small -> 8.5f }
    val w = base * (.72f + .5f * p.wide); val o = p.open.coerceIn(0f, 1f); val drop = o * 19f
    val lipOn = if (l.beard) lerp(l.skin, Color.White, .15f) else l.lip
    if (l.moustache) shape(l.hair) { m(0f, my - 11f); q(12f, my - 13f, 21f, my - 2f); q(8f, my - 4f, 0f, my - 5f); q(-8f, my - 4f, -21f, my - 2f); q(-12f, my - 13f, 0f, my - 11f); close() }
    if (fine && !l.beard) shape(shade, pen(1.7f)) { val low = my + drop + if (l.mouth == Mouth.Full) 12f else 10f; m(-5f, low); q(0f, low + 2.4f, 5f, low) }
    if (l.moustache) strands(1.2f) { for (side in listOf(-1f, 1f)) { m(side * 4f, my - 9.5f); q(side * 10f, my - 9.5f, side * 15f, my - 5.5f) } }
    if (o < .06f) {
        if (l.mouth == Mouth.Full) shape(lipOn) { m(-w, my); q(-w * .45f, my - 7f, 0f, my - 3.2f); q(w * .45f, my - 7f, w, my); q(0f, my + 11f, -w, my); close() }
        shape(if (l.mouth == Mouth.Full) lerp(lipOn, Ink, .6f) else if (l.beard) lipOn else Ink, pen(if (l.mouth == Mouth.Full) 1.6f else 3f)) { m(-w, my); q(0f, my + if (l.mouth == Mouth.Full) 2f else 4.5f, w, my) }
    } else {
        val t = if (l.mouth == Mouth.Full) 4.4f else 2.2f
        fun Path.ring(e: Float) { m(-w - e, my + drop * .2f); q(-w * .6f, my - 3f - o * 5f - e, 0f, my - 2f - o * 5f - e); q(w * .6f, my - 3f - o * 5f - e, w + e, my + drop * .2f); q(w * .8f, my + drop + 1f + e, 0f, my + drop + 1f + e); q(-w * .8f, my + drop + 1f + e, -w - e, my + drop * .2f); close() }
        shape(lipOn) { ring(t) }
        val inner = Path().apply { ring(0f) }; drawPath(inner, Color(0xFF3A0610))
        drawContext.canvas.save(); drawContext.canvas.clipPath(inner)
        oval(0f, my + drop + 1f, w * .62f, drop * .45f, Tongue)
        if (o > .22f) drawRoundRect(Teeth, Offset(x(-w * .66f), y(my - 14f)), Size(w * 1.32f * u, (14f - 2f - o * 5f + 3.6f + o * 1.5f) * u), CornerRadius(1.6f * u))
        drawContext.canvas.restore()
    }
}

/** A still face on its own colour, cropped by whatever holds it. */
@Composable fun Face(l: Look, modifier: Modifier = Modifier, pose: () -> Pose = { Pose() }, lift: Float = 0f) = Canvas(modifier.clipToBounds()) {
    drawRect(l.skin); val u = minOf(size.width / 100f, size.height / 104f); face(l, pose(), Offset(size.width / 2, size.height * (.5f - lift) + 3 * u), u)
}

// Moving ------------------------------------------------------------------------------------------------------------

@Composable fun rememberStill(): Boolean = with(LocalContext.current) { remember { Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f } }

/** Reads the shape of the mouth off one column of a picture of speech: how loud it is, and how bright. */
private fun mouth(d: ByteArray, column: Int): Pair<Float, Float> {
    var low = 0f; var high = 0f; val at = column * Sonagram.ROWS; if (at < 0 || at + Sonagram.ROWS > d.size) return 0f to .5f
    for (r in 2 until 34) low += d[at + r].toInt() and 255; for (r in 44 until 90) high += d[at + r].toInt() and 255
    low /= 32 * 255f; high /= 46 * 255f
    return ((low - .10f) * 2.2f).coerceIn(0f, 1f) to (high / (low + .08f)).coerceIn(0f, 1f)
}

/** A face that follows the live voice: the mouth moves with what others hear, the brows with how loudly you speak. */
@Composable fun rememberLivePose(scope: Scope, awake: Boolean, muted: Boolean, voice: String): State<Pose> {
    val still = rememberStill(); val pose = remember { mutableStateOf(if (awake) Pose() else Asleep) }
    LaunchedEffect(scope, awake, muted, voice, still) {
        var open = 0f; var wide = .5f; var lids = pose.value.lids; var brows = 0f; var gaze = 0f; var last = 0L; var start = 0L; var at = 0.0
        while (true) withFrameNanos { now ->
            if (start == 0L) { start = now; last = now }; val dt = ((now - last) / 1e9f).coerceAtMost(.1f); last = now; val t = (now - start) / 1e9f
            // A new voice opens its eyes to be seen, then dozes off again unless it is needed.
            val blink = awake && (t % 4.3f) in 4.12f..4.3f; val want = if (awake) (if (blink) 0f else 1f) else if (t in .1f..1.6f) 1f else 0f
            lids += (want - lids) * (dt * if (blink) 40f else 11f).coerceAtMost(1f)
            var o = 0f; var w = .5f; var b = 0f
            if (awake && scope.written > 0) {
                at = (at + dt * 62.5).coerceIn((scope.written - 14.0).coerceAtLeast(0.0), (scope.written - 1.0).coerceAtLeast(0.0)); val c = (at.toLong() % Scope.WIDTH).toInt()
                if (!muted) { val m = mouth(scope.lanes[1], c); o = m.first; w = m.second }; b = mouth(scope.lanes[0], c).first
            }
            open += (o - open) * (dt * 28).coerceAtMost(1f); wide += (w - wide) * (dt * 14).coerceAtMost(1f); brows += (b - brows) * (dt * 7).coerceAtMost(1f)
            gaze += ((if (awake && (t / 3.1f).toInt() % 4 == 2) .7f else 0f) - gaze) * (dt * 9).coerceAtMost(1f)
            val next = if (still) Pose(if (abs(o - pose.value.open) > .3f) o else pose.value.open, .5f, if (awake) 1f else 0f) else Pose(open, wide, lids, brows, gaze)
            if (next != pose.value) pose.value = next
        }
    }
    return pose
}

/** Moves the mouth of the voice that is saying its line, and leaves every other face at rest. */
@Composable fun rememberSpeaking(app: App, id: String, rest: Pose = Pose()): State<Pose> = rememberSpeaking(app.previews[id]?.picture, app.studio.state.collectAsState().value.playing == id, rest)
@Composable fun rememberSpeaking(picture: Picture?, on: Boolean, rest: Pose = Pose()): State<Pose> {
    val pose = remember(rest) { mutableStateOf(rest) }
    LaunchedEffect(on, picture) {
        if (on && picture != null) {
            var start = 0L; var open = 0f; var wide = .5f
            while (true) withFrameNanos { now -> if (start == 0L) start = now; val m = mouth(picture.data, ((now - start) / 16e6).toInt()); open += (m.first - open) * .45f; wide += (m.second - wide) * .25f; pose.value = Pose(open, wide, 1f, open * .5f) }
        } else pose.value = rest
    }
    return pose
}
