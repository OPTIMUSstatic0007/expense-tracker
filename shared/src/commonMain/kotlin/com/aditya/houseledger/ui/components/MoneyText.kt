package com.aditya.houseledger.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.aditya.houseledger.money.formatInr

/** How a figure reads: money out, money in, or neither. */
enum class MoneyTone { Neutral, Expense, Income }

/** An amount in paise shown with [formatInr]. The only way the UI turns paise into text. */
@Composable
fun MoneyText(
    paise: Long,
    modifier: Modifier = Modifier,
    tone: MoneyTone = MoneyTone.Neutral,
    showPlus: Boolean = false,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = Color.Unspecified,
) {
    val colours = com.aditya.houseledger.ui.theme.LocalHlColors.current
    val resolved = when {
        color != Color.Unspecified -> color
        tone == MoneyTone.Expense -> colours.expense
        tone == MoneyTone.Income -> colours.income
        else -> MaterialTheme.colorScheme.onSurface
    }
    Text(formatInr(paise, showPlus), modifier = modifier, style = style, color = resolved, fontWeight = FontWeight.SemiBold)
}
