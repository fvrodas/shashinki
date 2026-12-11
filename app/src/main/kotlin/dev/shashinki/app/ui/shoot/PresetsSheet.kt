package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.shashinki.app.R
import dev.shashinki.app.data.Preset
import dev.shashinki.app.data.PresetInterval
import dev.shashinki.app.data.Resolution
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.CheckRow
import dev.shashinki.app.ui.components.Hit
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.PxIcon
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.components.Sheet
import dev.shashinki.app.ui.components.TextInput
import dev.shashinki.app.ui.kindName
import dev.shashinki.app.ui.resolve
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.SquareShape

/**
 * Saved and built-in presets, with an inline form to save the current setup. Stateless apart from
 * the form's text and the row awaiting delete confirmation. [onSave] returns why saving failed,
 * or `null` once it's accepted.
 */
@Composable
fun PresetsSheet(
    state: PresetsUiState,
    onApply: (String) -> Unit,
    onSave: (name: String, includeExposure: Boolean, includeInterval: Boolean) -> SaveProblem?,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var formOpen by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    Sheet(onDismiss = onDismiss, title = stringResource(R.string.presets), closeLabel = stringResource(R.string.close)) { close ->
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.runActive) {
                Text(
                    stringResource(R.string.presets_run_lock),
                    style = Shashinki.type.sm,
                    color = Shashinki.colors.muted,
                    modifier = Modifier.testTag("presets-run-lock"),
                )
            }
            if (formOpen) {
                SaveForm(state, onSave, onClose = { formOpen = false })
            } else {
                InstrumentButton(
                    stringResource(R.string.presets_save_open),
                    { formOpen = true },
                    Modifier.fillMaxWidth().testTag("preset-save-open"),
                    icon = R.drawable.px_bookmark,
                )
            }
            if (state.saved.isNotEmpty()) {
                Group(stringResource(R.string.presets_saved_group)) {
                    state.saved.forEach { row ->
                        if (pendingDelete == row.preset.id) {
                            DeleteConfirm(
                                row.preset,
                                onCancel = { pendingDelete = null },
                                onDelete = {
                                    pendingDelete = null
                                    onDelete(row.preset.id)
                                },
                            )
                        } else {
                            PresetItem(
                                row,
                                runActive = state.runActive,
                                onApply = { onApply(row.preset.id); close() },
                                onAskDelete = { pendingDelete = row.preset.id },
                            )
                        }
                        Rule()
                    }
                }
            }
            Group(stringResource(R.string.presets_builtin_group)) {
                if (state.builtIn.isEmpty()) {
                    Text(
                        stringResource(R.string.presets_builtin_none),
                        style = Shashinki.type.sm,
                        color = Shashinki.colors.muted,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                    Rule()
                }
                state.builtIn.forEach { row ->
                    PresetItem(row, runActive = state.runActive, onApply = { onApply(row.preset.id); close() }, onAskDelete = null)
                    Rule()
                }
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Meta(title)
        Column {
            Rule()
            content()
        }
    }
}

@Composable
private fun SaveForm(
    state: PresetsUiState,
    onSave: (String, Boolean, Boolean) -> SaveProblem?,
    onClose: () -> Unit,
) {
    val c = Shashinki.colors
    var name by rememberSaveable { mutableStateOf("") }
    var includeExposure by rememberSaveable { mutableStateOf(true) }
    var includeInterval by rememberSaveable { mutableStateOf(true) }
    var problem by rememberSaveable { mutableStateOf<SaveProblem?>(null) }
    val nameFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { nameFocus.requestFocus() }
    val nameProblem = problem?.takeIf { it == SaveProblem.NameMissing || it == SaveProblem.NameTaken }
    val includeProblem = problem?.takeIf { nameProblem == null }
    val save = {
        problem = onSave(name, includeExposure, includeInterval)
        if (problem == null) onClose()
    }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, c.ruleStrong, SquareShape)
            .padding(16.dp)
            .testTag("preset-save-form"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Meta(stringResource(R.string.presets_name))
            TextInput(
                name,
                {
                    name = it
                    if (nameProblem != null) problem = null
                },
                Modifier.focusRequester(nameFocus).testTag("preset-name"),
                error = nameProblem != null,
                maxLength = PresetsViewModel.MAX_NAME,
                onDone = save,
            )
            if (nameProblem != null) ErrorText(saveProblemText(nameProblem), "preset-name-error")
        }
        Column {
            Meta(stringResource(R.string.presets_include), Modifier.padding(bottom = 4.dp))
            CheckRow(
                stringResource(R.string.presets_include_exposure),
                includeExposure,
                {
                    includeExposure = it
                    if (includeProblem != null) problem = null
                },
                Modifier.testTag("preset-include-exposure"),
                description = state.exposureLine ?: stringResource(R.string.presets_include_exposure_none),
            )
            CheckRow(
                stringResource(R.string.presets_include_interval),
                includeInterval,
                {
                    includeInterval = it
                    if (includeProblem != null) problem = null
                },
                Modifier.testTag("preset-include-interval"),
                description = state.interval?.let { intervalLine(it) } ?: stringResource(R.string.presets_include_interval_invalid),
            )
            if (includeProblem != null) ErrorText(saveProblemText(includeProblem), "preset-include-error")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InstrumentButton(stringResource(R.string.cancel), onClose, Modifier.weight(1f))
            InstrumentButton(
                stringResource(R.string.presets_save),
                save,
                Modifier.weight(1f).testTag("preset-save"),
                style = ButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun ErrorText(text: String, tag: String) {
    Text(text, style = Shashinki.type.sm, color = Shashinki.colors.accent, modifier = Modifier.testTag(tag))
}

@Composable
private fun PresetItem(row: PresetRow, runActive: Boolean, onApply: () -> Unit, onAskDelete: (() -> Unit)?) {
    val c = Shashinki.colors
    val p = row.preset
    val summary = presetSummary(p)
    val enabled = !runActive && row.resolution is Resolution.Ready
    val reason = when (val r = row.resolution) {
        is Resolution.Unsupported -> stringResource(R.string.presets_unsupported, r.text)
        is Resolution.Locked -> stringResource(R.string.presets_locked, kindName(r.kind).resolve())
        Resolution.NoCamera -> stringResource(R.string.presets_no_camera)
        is Resolution.Ready -> null
    }
    val applyDescription = stringResource(R.string.presets_apply_description, p.name, summary)
    Row(
        Modifier.fillMaxWidth().testTag("preset-${p.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            Modifier
                .weight(1f)
                .heightIn(min = 64.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onApply)
                .semantics { contentDescription = applyDescription }
                .testTag("preset-apply-${p.id}")
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Text(p.name, style = Shashinki.type.md, color = if (enabled) c.fg else c.muted)
            Text(summary, style = Shashinki.type.xs.copy(letterSpacing = 0.02.em), color = c.muted)
            when {
                reason != null -> Text(reason, style = Shashinki.type.xs, color = c.muted, modifier = Modifier.testTag("preset-reason-${p.id}"))
                row.current -> Text(
                    stringResource(R.string.presets_current).uppercase(),
                    style = Shashinki.type.xs.copy(letterSpacing = 0.06.em),
                    color = c.accent,
                    modifier = Modifier.testTag("preset-current-${p.id}"),
                )
            }
        }
        if (onAskDelete != null) {
            val description = stringResource(R.string.presets_delete_description, p.name)
            Box(
                Modifier
                    .size(Hit)
                    .clickable(role = Role.Button, onClick = onAskDelete)
                    .semantics { contentDescription = description }
                    .testTag("preset-delete-${p.id}"),
                contentAlignment = Alignment.Center,
            ) {
                PxIcon(R.drawable.px_trash, tint = c.muted)
            }
        }
    }
}

@Composable
private fun DeleteConfirm(preset: Preset, onCancel: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.presets_delete_confirm, preset.name), style = Shashinki.type.sm)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InstrumentButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f))
            InstrumentButton(
                stringResource(R.string.presets_delete),
                onDelete,
                Modifier.weight(1f).testTag("preset-confirm-delete"),
                style = ButtonStyle.Danger,
            )
        }
    }
}

/** `f/3.5 · 25" · ISO 1600 · every 0:30 × 120`. */
@Composable
private fun presetSummary(p: Preset): String {
    val exposure = p.exposure?.let { e -> listOfNotNull(e.aperture, e.shutter, e.iso).joinToString(" · ") }
    val interval = p.interval?.let { intervalLine(it) }
    return listOfNotNull(exposure?.takeIf { it.isNotEmpty() }, interval).joinToString(" · ")
}

@Composable
private fun intervalLine(iv: PresetInterval): String = stringResource(R.string.presets_every, formatClock(iv.every), iv.count)

@Composable
private fun saveProblemText(p: SaveProblem): String = stringResource(
    when (p) {
        SaveProblem.NameMissing -> R.string.presets_error_name_missing
        SaveProblem.NameTaken -> R.string.presets_error_name_taken
        SaveProblem.NothingIncluded -> R.string.presets_error_nothing
        SaveProblem.IntervalInvalid -> R.string.presets_error_interval
        SaveProblem.NoExposure -> R.string.presets_error_no_exposure
    },
)
