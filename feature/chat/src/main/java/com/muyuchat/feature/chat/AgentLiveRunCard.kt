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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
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

    // The card's own clock, independent of the loader's state emissions.
    //
    // Compose skips a recomposition when the new state is `equals` to the stored one. During a quiet
    // stretch every poll returns the same `ChatAgentLiveRunUi`, so without this ticker the elapsed
    // line below would never appear or advance. Restarted per run so a different run never inherits
    // the previous card's clock.
    var nowMillis by remember(run.runId) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run.runId, run.running) {
        while (run.running) {
            nowMillis = System.currentTimeMillis()
            kotlinx.coroutines.delay(QUIET_TICK_MILLIS)
        }
    }

    // Read once in the composable scope: the counter carries a format argument, and the toggle label
    // depends on `expanded`, so picking a single resource id here keeps both out of the `Text`
    // argument list and out of the `clickable` lambda.
    val stepCountLabel = stringResource(R.string.agent_live_run_card_step_count, run.stepCount)
    val detailsToggleLabel = stringResource(
        if (expanded) {
            R.string.agent_live_run_card_hide_details
        } else {
            R.string.agent_live_run_card_show_details
        }
    )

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
                text = stepCountLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (run.recentSteps.isNotEmpty()) {
                Text(
                    text = detailsToggleLabel,
                    modifier = Modifier
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
            }
        }

        // The reason leads when there is one: a stopped run whose cause is hidden is what made a
        // user report "打开 QQ 永远失败，也看不到具体原因". It sits in the error colour so it does
        // not read as another progress line.
        if (run.reasonLabel.isNotBlank()) {
            Text(
                text = run.reasonLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // The newest step is always visible: with the card collapsed this is the single line that
        // tells the user the run is moving rather than repeating one long tool call.
        //
        // The title leads and the journal's own line follows it, because the two say different
        // things: "读取文件" is what is happening, "第 2 步已完成" is how far along it got. Showing
        // only the counter — which is what this card did first — reads as an unlabelled progress
        // bar, and the user cannot tell a file read from a tap on a real phone.
        run.recentSteps.lastOrNull()?.let { step ->
            Text(
                text = step.headline(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // How long since the run last committed anything.
        //
        // The step line above proves the run *has* done something; it cannot say whether it is doing
        // anything now. A run waiting minutes on one provider answer shows the same step line as one
        // that has wedged, and that is the exact ambiguity users reported as "仿佛卡死". This line is
        // deliberately quiet below a threshold: an agent that takes twenty seconds per step is
        // normal, and flashing a warning for it would train the user to ignore the warning.
        //
        // The elapsed value is derived from a ticking `nowMillis` rather than computed once: the
        // loader only emits a new state when the run's own fields change, so during a quiet stretch
        // every poll returns a `ChatAgentLiveRunUi` that is `equals` to the last one — Compose
        // stores it as unchanged and never recomposes, which left this line permanently absent. A
        // clock inside the card is what makes "quiet for 3 minutes" appear at three minutes rather
        // than only when some other field happens to move.
        val quietLabel = run.quietForLabel(nowMillis)
        if (quietLabel.isNotBlank()) {
            Text(
                text = quietLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                run.recentSteps.forEach { step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = step.title.ifBlank { step.type },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = accent
                        )
                        Text(
                            text = step.summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/**
 * One line for a step: the human title, then the journal's own status when they differ.
 *
 * Falls back to the summary alone when no title could be derived, so an unknown tool still shows
 * something instead of an empty row.
 */
private fun ChatAgentStepUi.headline(): String =
    if (title.isBlank() || title == summary) summary else "$title · $summary"

/**
 * "已 20 秒没有新动静", or empty when the run is fresh enough that saying so would be noise.
 *
 * Only for a still-running card: a paused or settling run explains itself through `reasonLabel`, and
 * an elapsed counter on top of that would be a second, contradictory story.
 *
 * [nowMillis] is supplied by the caller's own ticker rather than read here, so the value can advance
 * while the run's own fields are unchanged. Rounded buckets keep it honest: a per-frame exact
 * millisecond count would imply live precision the card does not have.
 */
private fun ChatAgentLiveRunUi.quietForLabel(nowMillis: Long): String {
    if (!running || lastActivityAtMillis <= 0L) return ""
    val quietMillis = nowMillis - lastActivityAtMillis
    if (quietMillis < QUIET_NOTICE_MILLIS) return ""
    val seconds = quietMillis / 1_000L
    return when {
        seconds < 60L -> "已 $seconds 秒没有新动静"
        seconds < 3600L -> "已 ${seconds / 60} 分钟没有新动静"
        else -> "已 ${seconds / 3600} 小时没有新动静"
    }
}

/** Below this, a quiet run is normal pace rather than something worth reporting. */
private const val QUIET_NOTICE_MILLIS: Long = 20_000L

/** How often the card re-derives the elapsed line while a run is live. */
private const val QUIET_TICK_MILLIS: Long = 5_000L
