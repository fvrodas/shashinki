package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.data.IntervalProgress
import dev.shashinki.app.data.ShotLog
import dev.shashinki.app.data.ShotStatus
import dev.shashinki.app.ui.describeError
import dev.shashinki.app.ui.resolve
import dev.shashinki.ptp.nikon.PlanProblem
import kotlin.time.Duration.Companion.milliseconds

/** Plan fields, validation and Start/Stop; progress and a shot log while running. */
@Composable
fun IntervalCard(
    state: IntervalUiState,
    onEvery: (String) -> Unit,
    onCount: (String) -> Unit,
    onDelay: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = state.progress
    val running = progress.running
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.interval_title), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(
                    state.fields.every, onEvery, R.string.interval_every, !running,
                    state.problem == PlanInputProblem.BadInterval, KeyboardType.Text, Modifier.weight(1f).testTag("field-every"),
                )
                Field(
                    state.fields.count, onCount, R.string.interval_count, !running,
                    state.problem == PlanInputProblem.BadCount, KeyboardType.Number, Modifier.weight(1f).testTag("field-count"),
                )
                Field(
                    state.fields.delay, onDelay, R.string.interval_delay, !running,
                    state.problem == PlanInputProblem.BadDelay, KeyboardType.Text, Modifier.weight(1f).testTag("field-delay"),
                )
            }
            Text(
                stringResource(R.string.interval_fields_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val total = state.total
            if (total != null && !running) {
                Text(stringResource(R.string.interval_total, formatClock(total)), style = MaterialTheme.typography.bodyMedium)
            }
            val problem = state.problem
            if (problem != null && !running) {
                Text(
                    problemText(problem),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("interval-problem"),
                )
            }
            if (running) {
                RunningSection(progress, state.nowMs)
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().testTag("interval-stop")) {
                    Text(stringResource(R.string.interval_stop))
                }
            } else {
                Button(onClick = onStart, enabled = state.canStart, modifier = Modifier.fillMaxWidth().testTag("interval-start")) {
                    Text(stringResource(R.string.interval_start))
                }
                progress.summary?.let { summary ->
                    val counts = pluralStringResource(R.plurals.notif_summary, summary.taken, summary.taken, summary.failed)
                    val head = when {
                        summary.error != null -> describeError(summary.error!!).resolve()
                        summary.cancelled -> stringResource(R.string.notif_done_stopped)
                        else -> stringResource(R.string.notif_done)
                    }
                    Text("$head · $counts", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("interval-summary"))
                }
            }
            if (progress.log.isNotEmpty()) {
                HorizontalDivider()
                progress.log.take(VISIBLE_LOG).forEach { LogRow(it) }
            }
        }
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    error: Boolean,
    keyboard: KeyboardType,
    modifier: Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        enabled = enabled,
        isError = error,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Next),
        modifier = modifier,
    )
}

@Composable
private fun RunningSection(progress: IntervalProgress, nowMs: Long) {
    val done = progress.taken + progress.failed
    Text(
        stringResource(R.string.notif_shot_of, progress.current.coerceAtLeast(1), progress.count),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.testTag("interval-current"),
    )
    LinearProgressIndicator(progress = { if (progress.count > 0) done.toFloat() / progress.count else 0f }, modifier = Modifier.fillMaxWidth())
    val next = progress.nextAtMs
    if (next != null) {
        val left = (next - nowMs).coerceAtLeast(0).milliseconds
        Text(stringResource(R.string.interval_next_in, formatClock(left)), style = MaterialTheme.typography.bodyLarge)
    } else {
        Text(stringResource(R.string.interval_shooting), style = MaterialTheme.typography.bodyLarge)
    }
    Text(
        stringResource(R.string.interval_stats, progress.taken, progress.failed, progress.late),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun LogRow(log: ShotLog) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("#${log.n}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(48.dp))
        val text = when (log.status) {
            ShotStatus.OK -> stringResource(R.string.shot_ok)
            ShotStatus.UNCONFIRMED -> stringResource(R.string.shot_unconfirmed)
            ShotStatus.FAILED -> log.error?.let { describeError(it).resolve() } ?: stringResource(R.string.shot_failed)
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (log.status == ShotStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (log.late) {
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.shot_late), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

@Composable
private fun problemText(problem: PlanInputProblem): String = when (problem) {
    PlanInputProblem.BadInterval -> stringResource(R.string.plan_bad_interval)
    PlanInputProblem.BadCount -> stringResource(R.string.plan_bad_count)
    PlanInputProblem.BadDelay -> stringResource(R.string.plan_bad_delay)
    is PlanInputProblem.Plan -> when (val p = problem.problem) {
        PlanProblem.Bulb -> stringResource(R.string.plan_bulb)
        PlanProblem.CountTooLow -> stringResource(R.string.plan_bad_count)
        PlanProblem.IntervalNotPositive -> stringResource(R.string.plan_bad_interval)
        PlanProblem.NegativeDelay -> stringResource(R.string.plan_bad_delay)
        is PlanProblem.IntervalTooShort -> stringResource(R.string.plan_too_short, formatSeconds(p.minimum))
    }
}

private const val VISIBLE_LOG = 5
