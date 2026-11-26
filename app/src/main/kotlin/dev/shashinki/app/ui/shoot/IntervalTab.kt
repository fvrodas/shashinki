package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.shashinki.app.R
import dev.shashinki.app.data.IntervalProgress
import dev.shashinki.app.data.ShotLog
import dev.shashinki.app.data.ShotStatus
import dev.shashinki.app.ui.components.BigField
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.SectionHead
import dev.shashinki.app.ui.components.Sheet
import dev.shashinki.app.ui.components.StepButton
import dev.shashinki.app.ui.components.Summary
import dev.shashinki.app.ui.components.SummaryRow
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.describeError
import dev.shashinki.app.ui.resolve
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.ptp.nikon.IntervalSummary
import dev.shashinki.ptp.nikon.PlanProblem
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Plan setup, the running countdown, or the finished run's summary. */
@Composable
fun IntervalTab(
    state: IntervalUiState,
    exposure: String?,
    wide: Boolean,
    onEvery: (String) -> Unit,
    onCount: (String) -> Unit,
    onDelay: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onNew: () -> Unit,
    goTo: (ShootTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = state.progress
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        SectionHead(stringResource(R.string.interval_title)) {
            if (exposure != null) Meta(exposure)
        }
        val summary = state.summary
        when {
            progress.running -> TwoColumns(
                wide,
                first = { Countdown(progress, state.nowMs) },
                second = { Running(progress, state.nowMs, onStop = { confirmStop = true }) },
            )
            summary != null -> TwoColumns(
                wide,
                first = { Done(progress, summary) },
                second = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        InstrumentButton(stringResource(R.string.interval_view_log), { goTo(ShootTab.LOG) }, Modifier.weight(1f))
                        InstrumentButton(
                            stringResource(R.string.interval_new),
                            onNew,
                            Modifier.weight(1f).testTag("interval-new"),
                            style = ButtonStyle.Primary,
                        )
                    }
                },
            )
            else -> TwoColumns(
                wide,
                first = { Fields(state, onEvery, onCount, onDelay, onStart) },
                second = { Plan(state, exposure, onStart, goTo) },
            )
        }
    }
    if (confirmStop && progress.running) {
        Sheet(onDismiss = { confirmStop = false }, title = stringResource(R.string.interval_stop_title)) { close ->
            Text(
                stringResource(R.string.interval_stop_body, progress.taken, progress.count),
                style = Shashinki.type.md,
                color = Shashinki.colors.muted,
                modifier = Modifier.padding(bottom = 24.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentButton(stringResource(R.string.interval_keep_running), close, Modifier.weight(1f))
                InstrumentButton(
                    stringResource(R.string.interval_stop),
                    { onStop(); close() },
                    Modifier.weight(1f).testTag("confirm-stop"),
                    style = ButtonStyle.Danger,
                )
            }
        }
    }
}

@Composable
private fun TwoColumns(wide: Boolean, first: @Composable ColumnScope.() -> Unit, second: @Composable ColumnScope.() -> Unit) {
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp), content = first)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp), content = second)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
            first()
            second()
        }
    }
}

@Composable
private fun Fields(
    state: IntervalUiState,
    onEvery: (String) -> Unit,
    onCount: (String) -> Unit,
    onDelay: (String) -> Unit,
    onStart: () -> Unit,
) {
    val problem = state.problem
    val c = Shashinki.colors
    Field(stringResource(R.string.interval_every)) {
        BigField(
            state.fields.every, onEvery,
            Modifier.fillMaxWidth().testTag("field-every"),
            error = problem == PlanInputProblem.BadInterval || problem.isTooShort(),
            keyboardType = KeyboardType.Text,
        )
        Text(stringResource(R.string.interval_fields_hint), style = Shashinki.type.sm, color = c.muted)
    }
    Field(stringResource(R.string.interval_count)) {
        val count = state.fields.count.trim().toIntOrNull()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StepButton(
                R.drawable.px_minus, stringResource(R.string.interval_fewer),
                enabled = count != null && count > 1,
                onClick = { count?.let { onCount((it - 1).toString()) } },
            )
            BigField(
                state.fields.count, onCount,
                Modifier.weight(1f).testTag("field-count"),
                error = problem == PlanInputProblem.BadCount,
            )
            StepButton(
                R.drawable.px_plus, stringResource(R.string.interval_more),
                enabled = true,
                onClick = { onCount(((count ?: 0) + 1).toString()) },
            )
        }
    }
    Field(stringResource(R.string.interval_delay)) {
        BigField(
            state.fields.delay, onDelay,
            Modifier.fillMaxWidth().testTag("field-delay"),
            error = problem == PlanInputProblem.BadDelay,
            keyboardType = KeyboardType.Text,
            textStyle = Shashinki.type.lg,
            onDone = onStart,
        )
        Text(stringResource(R.string.interval_delay_hint), style = Shashinki.type.sm, color = c.muted)
    }
}

private fun PlanInputProblem?.isTooShort() =
    this is PlanInputProblem.Plan && problem is PlanProblem.IntervalTooShort

@Composable
private fun Field(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Meta(label)
        content()
    }
}

@Composable
private fun Plan(state: IntervalUiState, exposure: String?, onStart: () -> Unit, goTo: (ShootTab) -> Unit) {
    Summary {
        SummaryRow(stringResource(R.string.interval_total_label), state.total?.let(::formatClock) ?: "--:--")
        SummaryRow(stringResource(R.string.interval_exposure_label)) {
            InstrumentButton(
                listOfNotNull(exposure, stringResource(R.string.interval_edit_exposure)).joinToString("  "),
                { goTo(ShootTab.CONTROL) },
                style = ButtonStyle.Ghost,
            )
        }
    }
    val problem = state.problem
    if (problem != null) {
        Text(
            problemText(problem),
            style = Shashinki.type.sm,
            color = Shashinki.colors.accent,
            modifier = Modifier.testTag("interval-problem").semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    InstrumentButton(
        stringResource(R.string.interval_start),
        onStart,
        Modifier.fillMaxWidth().testTag("interval-start"),
        style = ButtonStyle.Primary,
        enabled = state.canStart,
    )
}

@Composable
private fun Countdown(progress: IntervalProgress, nowMs: Long) {
    val c = Shashinki.colors
    val next = progress.nextAtMs
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (next != null) {
            val left = (next - nowMs).coerceAtLeast(0).milliseconds
            val describe = stringResource(R.string.interval_next_in, formatClock(left))
            Text(
                formatClock(left),
                style = Shashinki.type.xxl,
                maxLines = 1,
                modifier = Modifier.semantics { contentDescription = describe }.testTag("interval-countdown"),
            )
            Meta(stringResource(R.string.interval_next_label), Modifier.padding(top = 8.dp))
        } else {
            Text(
                stringResource(R.string.interval_shooting_short).uppercase(),
                style = Shashinki.type.xxl,
                color = c.accent,
                maxLines = 1,
                modifier = Modifier.testTag("interval-countdown"),
            )
            Meta(stringResource(R.string.interval_shooting), Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun Running(progress: IntervalProgress, nowMs: Long, onStop: () -> Unit) {
    val c = Shashinki.colors
    val done = progress.taken + progress.failed
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Meta(stringResource(R.string.interval_frames), Modifier.weight(1f))
            val describe = stringResource(R.string.notif_shot_of, progress.current.coerceAtLeast(1), progress.count)
            Text(
                stringResource(R.string.interval_progress, done, progress.count),
                style = Shashinki.type.lg,
                modifier = Modifier.semantics { contentDescription = describe }.testTag("interval-current"),
            )
        }
        ProgressBar(done, progress.count, Modifier.padding(top = 8.dp))
    }
    val plan = progress.plan
    val untilNext = progress.nextAtMs?.let { (it - nowMs).coerceAtLeast(0).milliseconds } ?: Duration.ZERO
    val remaining = untilNext + (plan?.every ?: Duration.ZERO) * (progress.count - progress.current).coerceAtLeast(0)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Stat(stringResource(R.string.interval_remaining), formatClock(remaining), Modifier.weight(1f))
        Stat(stringResource(R.string.interval_every), plan?.every?.let(::formatClock) ?: "-", Modifier.weight(1f))
        Stat(
            stringResource(R.string.interval_failed),
            "${progress.failed}",
            Modifier.weight(1f),
            color = if (progress.failed > 0) c.accent else c.fg,
        )
    }
    if (progress.log.isNotEmpty()) {
        Column {
            Meta(stringResource(R.string.interval_recent), Modifier.padding(bottom = 4.dp))
            progress.log.take(VISIBLE_LOG).forEach { RecentRow(it) }
        }
    }
    Text(stringResource(R.string.interval_run_note), style = Shashinki.type.sm, color = c.muted)
    InstrumentButton(
        stringResource(R.string.interval_stop),
        onStop,
        Modifier.fillMaxWidth().testTag("interval-stop"),
        style = ButtonStyle.Danger,
    )
}

@Composable
private fun ProgressBar(done: Int, total: Int, modifier: Modifier = Modifier) {
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val describe = stringResource(R.string.interval_progress_description, done, total)
    Box(
        modifier
            .fillMaxWidth()
            .height(8.dp)
            .background(Shashinki.colors.raise)
            .semantics {
                contentDescription = describe
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            },
    ) {
        Box(Modifier.fillMaxWidth(fraction).height(8.dp).background(Shashinki.colors.fg))
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier, color: Color = Shashinki.colors.fg) {
    Column(modifier) {
        Rule()
        Meta(label, Modifier.padding(top = 8.dp))
        Text(value, style = Shashinki.type.md, color = color, maxLines = 1)
    }
}

@Composable
private fun RecentRow(log: ShotLog) {
    val c = Shashinki.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("%03d".format(log.n), style = Shashinki.type.sm, color = c.muted)
        val text = when (log.status) {
            ShotStatus.OK -> stringResource(R.string.shot_ok)
            ShotStatus.UNCONFIRMED -> stringResource(R.string.shot_unconfirmed)
            ShotStatus.FAILED -> log.error?.let { describeError(it).resolve() } ?: stringResource(R.string.shot_failed)
        }
        Text(
            text,
            style = Shashinki.type.sm,
            color = if (log.status == ShotStatus.FAILED) c.accent else c.fg,
            modifier = Modifier.weight(1f),
        )
        if (log.late) Meta(stringResource(R.string.shot_late), color = c.accent)
    }
}

@Composable
private fun Done(progress: IntervalProgress, summary: IntervalSummary) {
    val c = Shashinki.colors
    val title = when {
        summary.error != null -> stringResource(R.string.notif_done_error)
        summary.cancelled -> stringResource(R.string.notif_done_stopped)
        else -> stringResource(R.string.notif_done)
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 8.dp).testTag("interval-summary")) {
        Text(title.uppercase(), style = Shashinki.type.lg.copy(letterSpacing = 0.1.em))
        Text(
            stringResource(R.string.interval_progress, summary.taken, progress.count),
            style = Shashinki.type.xl,
            maxLines = 1,
        )
        Summary {
            SummaryRow(stringResource(R.string.interval_taken), "${summary.taken}")
            SummaryRow(
                stringResource(R.string.interval_failed),
                "${summary.failed}",
                valueColor = if (summary.failed > 0) c.accent else c.fg,
            )
            summary.error?.let {
                Text(
                    describeError(it).resolve(),
                    style = Shashinki.type.sm,
                    color = c.accent,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
        Text(
            pluralStringResource(R.plurals.notif_summary, summary.taken, summary.taken, summary.failed),
            style = Shashinki.type.sm,
            color = c.muted,
        )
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

private const val VISIBLE_LOG = 3
