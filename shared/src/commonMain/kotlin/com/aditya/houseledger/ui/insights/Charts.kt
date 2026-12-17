package com.aditya.houseledger.ui.insights

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.ledger.MonthTotal
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.home.MONTH_NAMES
import com.aditya.houseledger.ui.theme.LocalHlColors
import com.aditya.houseledger.ui.theme.LocalMotion
import kotlinx.datetime.Month

/**
 * Slice colours for the donut, one list per theme. Each is at least 3:1 against that theme's background and card, and
 * the legend repeats every slice in words, so colour never carries the meaning alone. The last entry is "Other".
 */
object ChartColors {
    val Light = listOf(
        Color(0xFF3A5BD9), Color(0xFFC2410C), Color(0xFF0F766E), Color(0xFF7E3FBF), Color(0xFFBE185D), Color(0xFF6B7280),
    )
    val Dark = listOf(
        Color(0xFF22C55E), Color(0xFF60A5FA), Color(0xFFFB923C), Color(0xFFF472B6), Color(0xFFFACC15), Color(0xFF9CA3AF),
    )

    /** Colour of slice [index] of [slices]; "Other" always takes the neutral last colour. */
    fun forSlice(palette: List<Color>, slices: List<Slice>, index: Int): Color =
        if (slices[index].label == InsightsCalculator.OTHER_LABEL) palette.last() else palette[index % (palette.size - 1)]
}

@Composable
private fun palette(): List<Color> = if (LocalHlColors.current.background.luminance() < 0.5f) ChartColors.Dark else ChartColors.Light

/** "₹12.4k", "₹1.2L", "₹3.4Cr": whole-number maths on paise, truncated, for labels that must stay narrow. */
fun compactInr(paise: Long): String {
    val rupees = paise / 100
    fun scaled(unit: Long, suffix: String): String {
        val whole = rupees / unit
        val tenth = (rupees % unit) * 10 / unit
        return "₹$whole${if (tenth == 0L) "" else ".$tenth"}$suffix"
    }
    return when {
        rupees >= 10_000_000 -> scaled(10_000_000, "Cr")
        rupees >= 100_000 -> scaled(100_000, "L")
        rupees >= 1_000 -> scaled(1_000, "k")
        else -> "₹$rupees"
    }
}

/** "Nov" for "2026-11". */
internal fun shortMonth(yearMonth: String): String = MONTH_NAMES.getValue(Month(yearMonth.substring(5, 7).toInt()))

/**
 * Six months of spending as bars; the month on show is filled with the accent and its label is bold. Each bar reads
 * as "November 2026, spent ₹12,000" to a screen reader. Bars grow in (instantly under reduced motion).
 */
@Composable
fun SpendBars(bars: List<MonthTotal>, selectedMonth: String, modifier: Modifier = Modifier) {
    val colors = LocalHlColors.current
    val motion = LocalMotion.current
    val progress = remember(selectedMonth) { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(selectedMonth) { progress.animateTo(1f, motion.spec(tween(600))) }
    val top = bars.maxOfOrNull { it.spentPaise } ?: 0L
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        bars.forEach { bar ->
            val chosen = bar.yearMonth == selectedMonth
            val fill = if (chosen) colors.accent else colors.textSecondary
            val share = if (top > 0) (bar.spentPaise.toDouble() / top.toDouble()).toFloat() else 0f
            Column(
                Modifier.weight(1f).testTag("bar-${bar.yearMonth}").clearAndSetSemantics {
                    contentDescription = "${InsightsCalculator.monthTitle(bar.yearMonth)}, spent ${formatInr(bar.spentPaise)}"
                },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    compactInr(bar.spentPaise), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onBackground, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                )
                Canvas(Modifier.fillMaxWidth().height(120.dp)) {
                    val h = if (bar.spentPaise > 0) maxOf(share * size.height * progress.value, 3.dp.toPx().coerceAtMost(size.height)) else 2.dp.toPx()
                    val w = size.width * 0.6f
                    drawRoundRect(
                        fill, topLeft = Offset((size.width - w) / 2f, size.height - h), size = Size(w, h),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    )
                }
                Text(
                    shortMonth(bar.yearMonth), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onBackground, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

/** The ring itself, hidden from screen readers: [DonutLegend] names every slice with its amount and share. */
@Composable
fun SpendDonut(slices: List<Slice>, totalLabel: String, modifier: Modifier = Modifier) {
    val colors = palette()
    val motion = LocalMotion.current
    val key = slices.map { it.paise }
    val progress = remember(key) { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(key) { progress.animateTo(1f, motion.spec(tween(700))) }
    Box(modifier.size(168.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(168.dp)) {
            val stroke = 26.dp.toPx()
            val inset = stroke / 2f
            val gap = if (slices.size > 1) 2f else 0f
            var start = -90f
            slices.forEachIndexed { i, slice ->
                val sweep = slice.fraction * 360f * progress.value
                drawArc(
                    color = ChartColors.forSlice(colors, slices, i),
                    startAngle = start, sweepAngle = (sweep - gap).coerceAtLeast(0.5f), useCenter = false,
                    topLeft = Offset(inset, inset), size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke, cap = StrokeCap.Butt),
                )
                start += slice.fraction * 360f * progress.value
            }
        }
        Text(totalLabel, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground)
    }
}

/** One row per slice: swatch, name, amount and share. Each row is a single item for a screen reader. */
@Composable
fun DonutLegend(slices: List<Slice>, modifier: Modifier = Modifier) {
    val colors = palette()
    Column(modifier.fillMaxWidth()) {
        slices.forEachIndexed { i, slice ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("slice-$i").clearAndSetSemantics {
                    contentDescription = "${slice.label}, ${formatInr(slice.paise)}, ${slice.percent} percent of spending"
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(14.dp).background(ChartColors.forSlice(colors, slices, i), CircleShape))
                Spacer(Modifier.size(10.dp))
                Text(slice.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground, maxLines = 1)
                Text(formatInr(slice.paise), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                Text(
                    "${slice.percent}%", Modifier.padding(start = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
