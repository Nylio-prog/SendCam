package com.nylio.sendcam.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The wall is 100 high. x goes from its middle to the right, y from the floor up. */
internal data class Spot(val x: Float, val y: Float) {
    operator fun plus(o: Spot) = Spot(x + o.x, y + o.y)
    operator fun minus(o: Spot) = Spot(x - o.x, y - o.y)
    operator fun times(k: Float) = Spot(x * k, y * k)
    val length get() = hypot(x, y)
}

private fun mix(a: Spot, b: Spot, k: Float) = a + (b - a) * k
private fun ease(k: Float) = k * k * (3 - 2 * k)

internal const val ARM = 7.6f // half of it: to the elbow
internal const val LEG = 8.6f
private const val BACK = 12f
private const val FLOOR = 7f

/** limbs: left hand, right hand, left foot, right foot. */
internal class Pose(val hips: Spot, val shoulders: Spot, val limbs: List<Spot>)

/** A boulder with a hold on the left, one on the right, and so on. The feet follow where the hands were. */
internal class Route(seed: Int) {
    private val side = if (seed % 2 == 0) 1 else -1

    /** From the floor to the top. The first two are for the feet, the last one is for both hands. */
    val holds: List<Spot> = List(HOLDS) { i ->
        val left = if (i % 2 == 0) -side else side
        val lean = 5f * sin((i + seed * 2) * .62f) // the line wanders over the wall
        if (i == HOLDS - 1) Spot(lean, 19f + i * STEP) else Spot(lean + left * (6.5f + (i * 7 + seed * 5) % 4), 19f + i * STEP)
    }

    /** Which hold each limb is on, after each move. Below 0: on the floor. */
    private val stances: List<IntArray> = buildList {
        val first = if (side == 1) intArrayOf(2, 3, -2, -1) else intArrayOf(3, 2, -1, -2)
        add(first)
        var now = first
        fun move(limb: Int, to: Int) { now = now.copyOf().also { it[limb] = to }; add(now) }
        for (hold in 4 until HOLDS) {
            val hand = if (now[0] < now[1]) 0 else 1
            move(hand, hold)
            move(hand + 2, hold - 4)
        }
        move(if (now[0] < now[1]) 0 else 1, HOLDS - 1)
    }

    private fun spot(limb: Int, hold: Int): Spot = when {
        hold < 0 -> Spot(holds[2].x / 2 + holds[3].x / 2 + if (limb == 2) -4.5f else 4.5f, FLOOR)
        hold == HOLDS - 1 -> holds[hold] + Spot(if (limb == 0) -2.6f else 2.6f, 0f)
        else -> holds[hold]
    }

    private fun body(limbs: List<Spot>): Pair<Spot, Spot> {
        val hands = mix(limbs[0], limbs[1], .5f)
        val feet = mix(limbs[2], limbs[3], .5f)
        val hips = Spot(hands.x * .35f + feet.x * .65f, feet.y + min(13.5f, (hands.y - feet.y) * .42f))
        val up = hands - hips
        return hips to hips + Spot(up.x * .5f, up.y).let { it * (BACK / it.length) }
    }

    fun at(progress: Float): Pose {
        val place = progress.coerceIn(0f, 1f) * (stances.size - 1)
        val i = min(place.toInt(), stances.size - 2)
        val k = ease(place - i)
        val from = List(4) { spot(it, stances[i][it]) }
        val to = List(4) { spot(it, stances[i + 1][it]) }
        val (hipsA, shouldersA) = body(from)
        val (hipsB, shouldersB) = body(to)
        val limbs = List(4) { mix(from[it], to[it], k) + Spot(if (from[it] == to[it]) 0f else (if (it % 2 == 0) -2f else 2f) * sin(k * PI.toFloat()), 0f) }
        return within(mix(hipsA, hipsB, k), mix(shouldersA, shouldersB, k), limbs)
    }

    /** Moves the body until all four limbs reach. */
    private fun within(hips: Spot, shoulders: Spot, limbs: List<Spot>): Pose {
        fun near(s: Spot, limb: Spot, most: Float) = (s - limb).let { if (it.length > most) limb + it * (most / it.length) else s }
        var low = hips
        var high = shoulders
        repeat(40) {
            high = near(near(high, limbs[0], 1.96f * ARM), limbs[1], 1.96f * ARM)
            low = near(near(low, limbs[2], 1.96f * LEG), limbs[3], 1.96f * LEG)
            val back = high - low
            val off = back * ((back.length - BACK) / back.length / 2)
            high -= off; low += off
        }
        return Pose(low, high, limbs)
    }

    /** How many holds were used so far. */
    fun reached(progress: Float) = (progress.coerceIn(0f, 1f) * (stances.size - 1)).let { place -> stances[place.toInt()].maxOf { it } + 1 }

    private companion object {
        const val HOLDS = 13
        const val STEP = 5.8f
    }
}

/** The elbow or the knee: the limb bends to one side. */
private fun joint(from: Spot, to: Spot, half: Float, side: Int): Spot {
    val way = to - from
    val bend = sqrt((half * half - way.length * way.length / 4).coerceAtLeast(0f))
    return mix(from, to, .5f) + Spot(-way.y, way.x) * (side * bend / way.length.coerceAtLeast(.01f))
}

/**
 * Progress as a climber on a boulder, who reaches the top when the work is done. Each piece of work is another boulder.
 * progress: of this piece, from 0 to 1.
 */
@Composable
fun Climbing(piece: Int, modifier: Modifier = Modifier, progress: (Int) -> Float) = AnimatedContent(
    piece, modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(18.dp)).background(Wall)
        .clearAndSetSemantics { progressBarRangeInfo = ProgressBarRangeInfo(progress(piece).coerceIn(0f, 1f), 0f..1f) },
    transitionSpec = { slideInHorizontally(tween(450)) { it } togetherWith slideOutHorizontally(tween(450)) { -it } }, label = "boulder",
) { shown ->
    val route = remember(shown) { Route(shown) }
    val wanted = progress(shown)
    val climbed by animateFloatAsState(wanted, spring(stiffness = Spring.StiffnessVeryLow), label = "climb")
    val time by rememberInfiniteTransition(label = "breath").animateFloat(0f, 2 * PI.toFloat(), infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "breath")
    val cheer = remember { Animatable(0f) }
    val topped = climbed > .99f && wanted >= 1f
    LaunchedEffect(topped) { if (topped) cheer.animateTo(1f, tween(1100)) else cheer.snapTo(0f) }
    Canvas(Modifier.fillMaxSize()) { climb(route, climbed, time, cheer.value, shown) }
}

private fun DrawScope.climb(route: Route, progress: Float, time: Float, cheer: Float, seed: Int) {
    val unit = size.height / 100
    fun at(s: Spot) = Offset(size.width / 2 + s.x * unit, size.height - s.y * unit)
    fun hold(s: Spot, w: Float, turn: Float, color: Color) = rotate(turn, at(s)) {
        drawOval(color, at(s) - Offset(w * unit, w * .66f * unit), Size(2 * w * unit, 1.32f * w * unit))
    }
    fun line(color: Color, width: Float, vararg spots: Spot) = drawPath(
        Path().apply { spots.forEachIndexed { i, s -> at(s).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } },
        color, style = Stroke(width * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )

    // The wall: panels with bolts, other boulders, and the mat
    val half = size.width / unit / 2
    for (x in listOf(-half / 2, half / 2)) line(Panel, .5f, Spot(x, 0f), Spot(x, 100f))
    line(Panel, .5f, Spot(-half, 53f), Spot(half, 53f))
    for (i in 0 until 14) for (j in 0 until 7) drawCircle(Panel, .55f * unit, at(Spot((i + .5f) / 14 * 2 * half - half, 14f + j * 13f)))
    for (i in 0 until 10) {
        val x = (.42f + .5f * ((i * 37 + seed * 23) % 50) / 50) * half * (if (i % 2 == 0) -1 else 1)
        hold(Spot(x, 16f + i * 8f), 2.2f + i % 3 * .6f, i * 40f, Panel)
    }
    drawRect(Seam, Offset(0f, size.height - 5 * unit), Size(size.width, 5 * unit))

    val reached = route.reached(progress)
    val pose = route.at(progress)
    route.holds.forEachIndexed { i, s ->
        val last = i == route.holds.lastIndex
        hold(s, if (last) 5f else if (i < 2) 1.7f else 2.5f + i % 3 * .4f, if (last) 0f else (i * 47 % 50) - 25f, if (i < reached && (i > 1 || pose.limbs.any { it == s } || reached > i + 5)) Tape else Seam)
    }

    val breath = Spot(sin(time) * .5f, cos(2 * time) * .25f)
    val hips = pose.hips + breath
    val shoulders = pose.shoulders + breath * .6f
    val limbs = pose.limbs.toMutableList()
    if (cheer > 0) { // one hand lets go and waves
        val up = ease(min(1f, cheer * 3))
        limbs[1] = mix(limbs[1], shoulders + Spot(9f + 3f * sin(cheer * 4 * PI.toFloat()), 10.5f), up)
    }
    val neck = shoulders + Spot(0f, .5f)
    line(Chalk, 2.9f, hips + Spot(-1f, 0f), joint(hips, limbs[2], LEG, -1), limbs[2])
    line(Chalk, 2.9f, hips + Spot(1f, 0f), joint(hips, limbs[3], LEG, 1), limbs[3])
    line(Chalk, 5f, hips, shoulders + Spot(0f, -1.2f))
    line(Chalk, 2.6f, shoulders + Spot(-1.4f, -.6f), joint(shoulders, limbs[0], ARM, 1), limbs[0])
    line(Chalk, 2.6f, shoulders + Spot(1.4f, -.6f), joint(shoulders, limbs[1], ARM, -1), limbs[1])
    drawCircle(Chalk, 3.1f * unit, at(neck + Spot(0f, 4.6f)))
    line(lerp(Seam, Dust, .4f), 2.6f, hips + Spot(breath.x, -.6f), hips + Spot(breath.x * 2, -1.8f)) // the chalk bag

    if (cheer > 0 && cheer < 1) for (i in 0 until 14) { // chalk in the air
        val way = i * 2.4f
        val far = (5 + i * 5 % 9) * sqrt(cheer)
        val s = route.holds.last() + Spot(cos(way) * far * 1.6f, sin(way) * far * .7f - 5 * cheer * cheer)
        drawCircle(Chalk.copy(alpha = .7f * (1 - cheer)), (.7f + i % 4 * .35f) * unit, at(s))
    }
}
