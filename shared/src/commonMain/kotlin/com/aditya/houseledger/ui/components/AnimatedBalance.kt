package com.aditya.houseledger.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.aditya.houseledger.money.formatInr
import com.aditya.houseledger.ui.theme.LocalMotion

private const val STEPS = 1000L

/**
 * A balance that counts up or down to a new value. Works on whole paise with Long arithmetic only (the animation runs
 * as a 0..1000 step count). With reduced motion on, the new value shows at once.
 */
@Composable
fun AnimatedBalance(
    paise: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.displaySmall,
    color: Color = Color.Unspecified,
) {
    val motion = LocalMotion.current
    var shown by remember { mutableStateOf(paise) }
    LaunchedEffect(paise, motion.reduced) {
        val from = shown
        if (motion.reduced || from == paise) {
            shown = paise
            return@LaunchedEffect
        }
        val progress = Animatable(0f)
        try {
            progress.animateTo(1f, tween(durationMillis = 700, easing = FastOutSlowInEasing)) {
                val step = (value * STEPS).toLong().coerceIn(0, STEPS)
                shown = from + (paise - from) / STEPS * step + (paise - from) % STEPS * step / STEPS
            }
        } finally {
            shown = paise
        }
    }
    Text(formatInr(shown), modifier = modifier, style = style, color = color, fontWeight = FontWeight.Bold)
}
