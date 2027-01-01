package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatCacheHitBar(
    percent: Int?,
    recordedOnly: Boolean = false,
    onClick: (() -> Unit)? = null,
    lastTurnPercent: Int? = null,
) {
    val label = when {
        percent == null -> "Cache —"
        recordedOnly -> "Recorded cache $percent%"
        else -> "Cache $percent%"
    }
    val modifier = if (onClick == null) Modifier else Modifier
        .clickable(onClickLabel = "Show context and usage", onClick = onClick).padding(vertical = 4.dp)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(progress = { (percent ?: 0) / 100f },
            modifier = Modifier.width(44.dp).height(3.dp))
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (percent != null && lastTurnPercent != null) {
            Text("Last turn $lastTurnPercent%", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
