package com.aditya.houseledger.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A household member as a coloured circle with their initial. [colour] is the member's ARGB value. */
@Composable
fun MemberAvatar(name: String, colour: Long, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    val fill = Color(colour.toInt())
    val ink = if (fill.luminance() > 0.4f) Color(0xFF111111) else Color.White
    Box(
        modifier.size(size).clip(CircleShape).background(fill).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).uppercase(), color = ink, fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
