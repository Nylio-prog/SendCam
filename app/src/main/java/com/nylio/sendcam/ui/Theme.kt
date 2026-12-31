package com.nylio.sendcam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nylio.sendcam.R

val Wall = Color(0xFF101A22) // the gym at night. Also in themes.xml, with Tape, Rec and Chalk
val Panel = Color(0xFF1D2B36)
val Seam = Color(0xFF384C5B)
val Chalk = Color(0xFFF5F3EC)
val Dust = Color(0xFFA9B7C2)
val Tape = Color(0xFFFFC629) // route tape: only for sends and the main action of a screen
val OnTape = Color(0xFF1B1503)
val Rec = Color(0xFFFF5A4D) // only while filming

@OptIn(ExperimentalTextApi::class)
private fun face(weight: Int, width: Float = 100f) = FontFamily(
    Font(
        R.font.bricolage, FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
    ),
)

val Narrow = face(800, 75f)
private val Bold = face(700)
private val Medium = face(600)
private val Regular = face(420)

private fun style(family: FontFamily, weight: Int, size: Int, line: Int) =
    TextStyle(fontFamily = family, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp)

private fun type(bold: FontFamily, medium: FontFamily, regular: FontFamily) = Typography(
    displayLarge = style(Narrow, 800, 64, 60),
    headlineLarge = style(bold, 700, 34, 38),
    headlineSmall = style(bold, 700, 24, 28),
    titleMedium = style(medium, 600, 17, 22),
    bodyLarge = style(regular, 420, 16, 23),
    bodyMedium = style(regular, 420, 15, 21),
    labelLarge = style(medium, 600, 16, 20),
    labelMedium = style(medium, 600, 13, 16),
    labelSmall = style(medium, 600, 12, 15),
)

/** All digits equally wide, for numbers that change while they are shown: otherwise the text moves with every digit. */
fun TextStyle.steady() = copy(fontFeatureSettings = "tnum")

private val ours = type(Bold, Medium, Regular)

/** Bricolage has no letters for these languages. Mixed with the phone's font, the weights are off. */
private val phones = type(FontFamily.Default, FontFamily.Default, FontFamily.Default)
private val OTHER_LETTERS = setOf("ru", "ko", "ja", "zh")

@Composable
fun SendCamTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Tape, onPrimary = OnTape, secondary = Dust, onSecondary = Wall,
        secondaryContainer = Seam, onSecondaryContainer = Chalk,
        background = Wall, onBackground = Chalk, surface = Wall, onSurface = Chalk, onSurfaceVariant = Dust,
        surfaceVariant = Panel, surfaceContainer = Panel, surfaceContainerHigh = Panel, surfaceContainerLow = Panel,
        surfaceContainerHighest = Seam, outline = Seam, outlineVariant = Seam, error = Color(0xFFFFB4A2), onError = Wall,
    ),
    typography = if (textLocale().language in OTHER_LETTERS) phones else ours,
    content = content,
)

@Composable
fun MainButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, modifier.heightIn(min = 56.dp), enabled, RoundedCornerShape(18.dp),
    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
) { Text(text) }

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, modifier.heightIn(min = 56.dp), enabled, RoundedCornerShape(18.dp),
    ButtonDefaults.buttonColors(containerColor = Panel, contentColor = Chalk),
    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
) { Text(text) }

/** Attempts counted like climbers do: chalk marks in groups of five. */
@Composable
fun ChalkTally(count: Int, modifier: Modifier = Modifier, max: Int = 25) {
    val shown = minOf(count, max)
    val groups = (shown + 4) / 5
    Canvas(modifier.width((groups * 30).dp).height(18.dp).clearAndSetSemantics { }) {
        val step = 5.5.dp.toPx()
        val group = 30.dp.toPx()
        for (i in 0 until shown) {
            val x0 = (i / 5) * group
            val wobble = ((i * 37) % 5 - 2) * 0.45.dp.toPx() // hand drawn, but always the same
            if (i % 5 < 4) {
                val x = x0 + 3.dp.toPx() + (i % 5) * step
                drawLine(Chalk.copy(alpha = .82f), Offset(x + wobble, 1.5.dp.toPx() + wobble), Offset(x - wobble, size.height - 1.5.dp.toPx()), 2.2.dp.toPx(), StrokeCap.Round)
            } else {
                drawLine(Chalk, Offset(x0, size.height * .74f + wobble), Offset(x0 + 23.dp.toPx(), size.height * .24f), 2.2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}
