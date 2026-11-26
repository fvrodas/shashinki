package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.ui.describeLock
import dev.shashinki.app.ui.kindName
import dev.shashinki.app.ui.resolve
import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.ExposureFormat
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Setting

/** Mode, battery, and one row per exposure setting. */
@Composable
fun ExposureCard(
    exposure: Exposure?,
    pending: Map<Kind, Long>,
    apertureHint: Boolean,
    onStep: (Kind, Int) -> Unit,
    onSelect: (Kind, Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var picking by rememberSaveable { mutableStateOf<Kind?>(null) }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.exposure_title), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                if (exposure != null) {
                    AssistChip(onClick = {}, label = { Text(exposure.modeText) }, modifier = Modifier.testTag("mode"))
                    exposure.battery?.let {
                        val low = it < LOW_BATTERY
                        Text(
                            stringResource(if (low) R.string.battery_low else R.string.battery_percent, it),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("battery"),
                        )
                    }
                }
            }
            if (exposure == null) {
                Text(stringResource(R.string.exposure_reading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Kind.entries.forEach { kind ->
                    SettingRow(
                        setting = exposure[kind],
                        pending = pending[kind],
                        onStep = { onStep(kind, it) },
                        onPick = { picking = kind },
                    )
                }
                if (apertureHint) {
                    Text(
                        stringResource(R.string.aperture_ring_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
    val kind = picking
    if (kind != null && exposure != null) {
        ValuePicker(
            setting = exposure[kind],
            selected = pending[kind] ?: exposure[kind].value,
            onPick = {
                picking = null
                onSelect(kind, it)
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun SettingRow(setting: Setting, pending: Long?, onStep: (Int) -> Unit, onPick: () -> Unit) {
    val label = kindName(setting.kind).resolve()
    val text = when {
        !setting.supported -> stringResource(R.string.setting_unavailable)
        pending != null -> ExposureFormat.format(setting.code, pending)
        else -> setting.text
    }
    val editable = setting.editable
    val shown = pending ?: setting.value
    val probe = setting.copy(desc = setting.desc?.copy(current = shown))
    Column(Modifier.testTag("row-${setting.kind.name}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(88.dp))
            FilledTonalIconButton(
                onClick = { onStep(-1) },
                enabled = editable && probe.step(-1) != null,
                modifier = Modifier.testTag("minus-${setting.kind.name}"),
            ) { Text("−", style = MaterialTheme.typography.titleLarge) }
            Text(
                text,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Medium,
                color = if (editable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = editable, role = Role.Button, onClick = onPick)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("value-${setting.kind.name}"),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            FilledTonalIconButton(
                onClick = { onStep(1) },
                enabled = editable && probe.step(1) != null,
                modifier = Modifier.testTag("plus-${setting.kind.name}"),
            ) { Text("+", style = MaterialTheme.typography.titleLarge) }
        }
        val lock = setting.lock
        if (setting.supported && lock != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 88.dp)) {
                Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    describeLock(lock).resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ValuePicker(setting: Setting, selected: Long, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val values = setting.values
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (values.indexOf(selected) - 3).coerceAtLeast(0))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(kindName(setting.kind).resolve()) },
        text = {
            LazyColumn(state = listState, modifier = Modifier.heightIn(max = 400.dp)) {
                items(values) { v ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = v == selected, role = Role.RadioButton, onClick = { onPick(v) })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = v == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(ExposureFormat.format(setting.code, v), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** Below this camera battery percentage the UI warns (long timelapses drain it). */
internal const val LOW_BATTERY = 20
