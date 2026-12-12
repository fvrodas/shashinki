package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.shashinki.app.R
import dev.shashinki.app.data.JournalEntry
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.Hit
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.PxIcon
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.components.SectionHead
import dev.shashinki.app.ui.components.Sheet
import dev.shashinki.app.ui.components.StepButton
import dev.shashinki.app.ui.describeLock
import dev.shashinki.app.ui.kindName
import dev.shashinki.app.ui.resolve
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.SquareShape
import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.ExposureFormat
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Setting

/** Exposure rows with ± steppers and a picker, then the shutter. */
@Composable
fun ControlTab(
    state: ShootUiState,
    wide: Boolean,
    onStep: (Kind, Int) -> Unit,
    onSelect: (Kind, Long) -> Unit,
    onCapture: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onPresets: () -> Unit = {},
) {
    var picking by rememberSaveable { mutableStateOf<Kind?>(null) }
    val exposure = state.exposure
    val capture: @Composable (Modifier) -> Unit = { m ->
        CaptureSection(
            state = state,
            onCapture = onCapture,
            modifier = m,
            tall = wide,
        )
    }
    if (wide) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1.45f)) { ExposureSection(state, onStep, onRefresh, onPresets, pick = { picking = it }, compact = true) }
            capture(Modifier.weight(1f))
        }
    } else {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Column { ExposureSection(state, onStep, onRefresh, onPresets, pick = { picking = it }, compact = false) }
            capture(Modifier)
        }
    }
    val kind = picking
    if (kind != null && exposure != null) {
        ValuePicker(
            setting = exposure[kind],
            chosen = state.pending[kind] ?: exposure[kind].value,
            onPick = { onSelect(kind, it) },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun ExposureSection(
    state: ShootUiState,
    onStep: (Kind, Int) -> Unit,
    onRefresh: () -> Unit,
    onPresets: () -> Unit,
    pick: (Kind) -> Unit,
    compact: Boolean,
) {
    val exposure = state.exposure
    // The mode is on the header LCD, so the head only holds the actions.
    SectionHead(stringResource(R.string.exposure_title)) {
        val refresh = stringResource(R.string.refresh_description)
        InstrumentButton(
            stringResource(R.string.refresh),
            onRefresh,
            Modifier.semantics { contentDescription = refresh },
            style = ButtonStyle.Ghost,
        )
        PresetsButton(onPresets)
    }
    if (exposure == null) {
        Rule()
        Text(stringResource(R.string.exposure_reading), style = Shashinki.type.sm, color = Shashinki.colors.muted, modifier = Modifier.padding(vertical = 16.dp))
        return
    }
    Rule()
    Kind.entries.forEach { kind ->
        SettingRow(exposure[kind], state.pending[kind], compact, onStep = { onStep(kind, it) }, onPick = { pick(kind) })
        Rule()
    }
    if (state.apertureHint) {
        LockNote(stringResource(R.string.aperture_ring_hint), Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun SettingRow(setting: Setting, pending: Long?, compact: Boolean, onStep: (Int) -> Unit, onPick: () -> Unit) {
    val c = Shashinki.colors
    val label = kindName(setting.kind).resolve()
    val text = when {
        !setting.supported -> stringResource(R.string.setting_unavailable)
        pending != null -> ExposureFormat.format(setting.code, pending)
        else -> setting.text
    }
    val editable = setting.editable
    val probe = setting.copy(desc = setting.desc?.copy(current = pending ?: setting.value))
    val lock = setting.lock.takeIf { setting.supported }
    val sync = when {
        pending != null -> stringResource(R.string.sync_writing)
        lock != null || !setting.supported -> stringResource(R.string.sync_locked)
        else -> stringResource(R.string.sync_synced)
    }
    val head: @Composable () -> Unit = {
        if (compact) {
            Column(Modifier.width(88.dp)) {
                Meta(label)
                Meta(sync, color = if (pending != null) c.accent else c.dim)
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Meta(label, Modifier.weight(1f))
                Meta(sync, color = if (pending != null) c.accent else c.muted)
            }
        }
    }
    val controls: @Composable (Modifier) -> Unit = { m ->
        Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StepButton(
                R.drawable.px_minus,
                stringResource(R.string.step_down, label),
                enabled = editable && probe.step(-1) != null,
                onClick = { onStep(-1) },
                modifier = Modifier.testTag("minus-${setting.kind.name}"),
            )
            val describe = stringResource(R.string.choose_value, label, text)
            Text(
                text,
                style = if (compact) Shashinki.type.xl.copy(fontSize = 33.sp, lineHeight = 40.sp) else Shashinki.type.xl,
                color = if (editable) c.fg else c.muted,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = if (compact) Hit else 64.dp)
                    .clickable(enabled = editable, role = Role.Button, onClick = onPick)
                    .semantics { contentDescription = describe }
                    .wrapContentHeight(Alignment.CenterVertically)
                    .testTag("value-${setting.kind.name}"),
            )
            StepButton(
                R.drawable.px_plus,
                stringResource(R.string.step_up, label),
                enabled = editable && probe.step(1) != null,
                onClick = { onStep(1) },
                modifier = Modifier.testTag("plus-${setting.kind.name}"),
            )
        }
    }
    Column(Modifier.fillMaxWidth().testTag("row-${setting.kind.name}").padding(vertical = if (compact) 4.dp else 8.dp)) {
        if (compact) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                head()
                controls(Modifier.weight(1f))
            }
        } else {
            head()
            controls(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp))
        }
        if (lock != null) LockNote(describeLock(lock).resolve(), Modifier.padding(bottom = 8.dp))
    }
}

/** The section-head key that opens the presets sheet. */
@Composable
fun PresetsButton(onClick: () -> Unit) {
    val description = stringResource(R.string.presets_open)
    InstrumentButton(
        stringResource(R.string.presets),
        onClick,
        Modifier.semantics { contentDescription = description }.testTag("presets-open"),
        style = ButtonStyle.Ghost,
        icon = R.drawable.px_bookmark,
    )
}

/** A note with the accent rule on the left, for locks and refusals. */
@Composable
fun LockNote(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(2.dp).heightIn(min = 22.dp).background(Shashinki.colors.accent))
        PxIcon(R.drawable.px_lock, tint = Shashinki.colors.accent)
        Text(text, style = Shashinki.type.sm, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun CaptureSection(state: ShootUiState, onCapture: () -> Unit, modifier: Modifier, tall: Boolean) {
    val c = Shashinki.colors
    val busy = state.capturing && !state.intervalRunning
    val enabled = state.exposure != null && !state.intervalRunning && !busy
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val filled = busy || (pressed && enabled)
    val label = stringResource(R.string.capture)
    val (title, sub) = when {
        busy -> stringResource(R.string.capture_busy) to stringResource(R.string.capture_busy_sub)
        state.intervalRunning -> label to stringResource(R.string.capture_interval_sub)
        // The header LCD shows the exposure, so the button doesn't repeat it.
        else -> label to stringResource(R.string.capture_single_plain)
    }
    val fg = when {
        filled -> c.onAccent
        enabled -> c.fg
        else -> c.dim
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (tall) 168.dp else 88.dp)
                .background(if (filled) c.accent else Color.Transparent, SquareShape)
                .border(1.dp, if (enabled || busy) c.accent else c.rule, SquareShape)
                .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onCapture)
                .semantics { contentDescription = label }
                .testTag("shutter")
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(title.uppercase(), style = Shashinki.type.lg.copy(letterSpacing = 0.18.em), color = fg)
            Meta(sub, color = if (filled) c.onAccent else if (enabled) c.muted else c.dim, maxLines = 2, textAlign = TextAlign.Center)
        }
        LastShot(state.journal.firstOrNull())
        Text(stringResource(R.string.capture_note), style = Shashinki.type.sm, color = c.muted)
    }
}

@Composable
private fun LastShot(last: JournalEntry?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Meta(stringResource(R.string.last_shot))
        if (last == null) {
            Text(stringResource(R.string.last_none), style = Shashinki.type.sm, modifier = Modifier.weight(1f))
        } else {
            Text(shotStatusText(last), style = Shashinki.type.sm, maxLines = 1, modifier = Modifier.weight(1f))
            Text(clockTime(last.atWallMs), style = Shashinki.type.sm, color = Shashinki.colors.muted)
        }
    }
}

/** `f/8 · 1/250 · ISO 200` from the settings the camera supports, as a preset would save them. */
internal fun exposureLine(e: Exposure): String =
    Kind.entries.map { e[it] }.filter { it.supported }.joinToString(" · ") { ExposureFormat.format(it.code, it.value) }

@Composable
private fun ValuePicker(setting: Setting, chosen: Long, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val c = Shashinki.colors
    val values = setting.values
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = (values.indexOf(chosen) - 6).coerceAtLeast(0))
    val current = stringResource(R.string.picker_current)
    Sheet(onDismiss = onDismiss, title = kindName(setting.kind).resolve(), closeLabel = stringResource(R.string.close)) { close ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = grid,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("picker"),
        ) {
            items(values) { v ->
                val isCurrent = v == chosen
                Column(
                    Modifier
                        .heightIn(min = 56.dp)
                        .background(if (isCurrent) c.fg else Color.Transparent, SquareShape)
                        .border(1.dp, if (isCurrent) c.fg else c.ruleStrong, SquareShape)
                        .clickable(role = Role.Button) {
                            onPick(v)
                            close()
                        }
                        .semantics { selected = isCurrent },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(ExposureFormat.format(setting.code, v), style = Shashinki.type.md, color = if (isCurrent) c.bg else c.fg, maxLines = 1)
                    if (isCurrent) Meta(current, color = c.bg)
                }
            }
        }
    }
}

/** Below this camera battery percentage the UI warns (long timelapses drain it). */
internal const val LOW_BATTERY = 20
