package com.muyuchat.feature.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The in-flight agent turn, shown in the transcript the moment it is accepted.
 *
 * ## What it has to communicate
 *
 * Three things, in this order: *something is happening*, *what it is doing*, and *it has done N
 * things so far*. The pulsing dot covers the first (motion is the only honest signal for "waiting on
 * something you cannot see"), the status line covers the second, and the step counter covers the
 * third — a number that keeps rising is what separates "still working" from "wedged".
 *
 * ## Why it is not expandable into a full trace here
 *
 * The steps are shown inline only for the newest few. A live run can produce hundreds of rows, and
 * the finished turn already offers the full timeline through [AgentTraceBubble]; expanding a running
 * run would compete with the scroll position the user is trying to hold.
 */
@Composable
internal fun AgentLiveRunCard(
    run: ChatAgentLiveRunUi,
    modifier: Modifier = Modifier
) {
    var expanded by remember(run.runId) { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary

    // One infinite transition for the whole card rather than per-dot: the dot is the only animated
    // element, and a single driver keeps the card cheap while it is on screen for a long run.
    val pulse = rememberInfiniteTransition(label = "agentLivePulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "agentLiveDot"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .alpha(if (run.running) pulseAlpha else 1f)
                    .background(accent)
            )
            Text(
                text = run.statusLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Text(
                text = "${run.stepCount} 步",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (run.recentSteps.isNotEmpty()) {
                Text(
                    text = if (expanded) "收起" else "详情",
                    modifier = Modifier
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
            }
        }

        // The newest step is always visible: with the card collapsed this is the single line that
        // tells the user the run is moving rather than repeating one long tool call.
        run.recentSteps.lastOrNull()?.let { step ->
            Text(
                text = step.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        if (expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                run.recentSteps.forEach { step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = step.type,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = step.summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}
