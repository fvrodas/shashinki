package dev.shashinki.app.ui.shoot

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.ui.components.ButtonStyle
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import dev.shashinki.app.data.DevelopMethod
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import dev.shashinki.app.data.Settings
import dev.shashinki.app.data.develop.DateStamp
import dev.shashinki.app.data.OpenAfterShot
import dev.shashinki.app.data.develop.StampFormat
import dev.shashinki.app.data.develop.StampPainter
import dev.shashinki.app.data.develop.StampPosition
import dev.shashinki.app.ui.theme.Dseg14
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.components.Sheet
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.SquareShape

/** App settings, in a sheet: a few switches and choices (see D20, D27). */
@Composable
fun SettingsDialog(
    settings: Settings,
    onKeepScreenOn: (Boolean) -> Unit,
    onVibrate: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    details: String? = null,
    onLoadDetails: () -> Unit = {},
    onDevelopMethod: (DevelopMethod) -> Unit = {},
    onDateStamp: (DateStamp) -> Unit = {},
    onOpenAfterShot: (OpenAfterShot) -> Unit = {},
    onDisconnect: () -> Unit = {},
    intervalRunning: Boolean = false,
    intervalDone: Int = 0,
    intervalCount: Int = 0,
) {
    Sheet(onDismiss = onDismiss, title = stringResource(R.string.settings), closeLabel = stringResource(R.string.done)) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Rule()
            SwitchRow(stringResource(R.string.settings_keep_screen_on), settings.keepScreenOn, onKeepScreenOn, "setting-screen")
            Rule()
            SwitchRow(stringResource(R.string.settings_vibrate), settings.vibrateOnShot, onVibrate, "setting-vibrate")
            Rule()
            DevelopMethodRow(settings.developMethod, onDevelopMethod)
            Rule()
            DateStampSection(settings.dateStamp, onDateStamp)
            Rule()
            OpenAfterShotRow(settings.openAfterShot, onOpenAfterShot)
            Rule()
            Text(
                stringResource(R.string.settings_plan_note),
                style = Shashinki.type.sm,
                color = Shashinki.colors.muted,
                modifier = Modifier.padding(top = 16.dp),
            )
            DisconnectRow(intervalRunning, intervalDone, intervalCount) {
                onDisconnect()
                onDismiss()
            }
            CameraDetails(details, onLoadDetails)
        }
    }
}

/**
 * Disconnect (formerly Eject in the header). While an interval runs it asks first, in place:
 * the shot in flight still finishes.
 */
@Composable
private fun DisconnectRow(running: Boolean, done: Int, count: Int, onDisconnect: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Meta(stringResource(R.string.settings_camera))
        if (confirming && running) {
            Text(
                stringResource(R.string.disconnect_confirm_body, done, count),
                style = Shashinki.type.sm,
                color = Shashinki.colors.muted,
                modifier = Modifier.testTag("disconnect-confirm-body"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentButton(stringResource(R.string.cancel), { confirming = false }, Modifier.weight(1f))
                InstrumentButton(
                    stringResource(R.string.disconnect),
                    onDisconnect,
                    Modifier.weight(1f).testTag("confirm-disconnect"),
                    style = ButtonStyle.Danger,
                )
            }
        } else {
            InstrumentButton(
                stringResource(R.string.disconnect),
                { if (running) confirming = true else onDisconnect() },
                Modifier.fillMaxWidth().testTag("disconnect"),
                style = ButtonStyle.Danger,
                icon = R.drawable.px_logout,
            )
        }
    }
}

/** A plain-text report of the camera's shutter encoding, to read or copy when checking a body. */
@Composable
private fun CameraDetails(details: String?, onLoad: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Meta(stringResource(R.string.settings_camera_details))
        if (details == null) {
            InstrumentButton(stringResource(R.string.settings_camera_details_read), onLoad, Modifier.fillMaxWidth().testTag("camera-details-read"))
        } else {
            Text(
                details,
                style = Shashinki.type.xs,
                color = Shashinki.colors.muted,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Shashinki.colors.rule, SquareShape)
                    .padding(12.dp)
                    .testTag("camera-details"),
            )
            InstrumentButton(
                stringResource(R.string.settings_camera_details_copy),
                {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("Camera details", details))
                },
                Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The date stamp printed on developed photos: on/off, then (when on) the corner and the format,
 * each format shown as a sample in the stamp's own segment face.
 */
@Composable
private fun DateStampSection(stamp: DateStamp, onChange: (DateStamp) -> Unit) {
    val c = Shashinki.colors
    Column(Modifier.fillMaxWidth()) {
        SwitchRow(stringResource(R.string.settings_date_stamp), stamp.enabled, { onChange(stamp.copy(enabled = it)) }, "setting-date-stamp")
        Text(stringResource(R.string.settings_date_stamp_note), style = Shashinki.type.sm, color = c.muted)
        if (!stamp.enabled) {
            Spacer(Modifier.height(12.dp))
            return@Column
        }
        Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Meta(stringResource(R.string.settings_date_stamp_position))
            for (row in StampPosition.entries.chunked(2)) {
                Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (position in row) {
                        Choice(
                            selected = position == stamp.position,
                            onSelect = { onChange(stamp.copy(position = position)) },
                            tag = "setting-stamp-${position.name}",
                            modifier = Modifier.weight(1f),
                        ) { color -> Text(stringResource(position.label).uppercase(), style = Shashinki.type.sm, color = color, maxLines = 1) }
                    }
                }
            }
            Meta(stringResource(R.string.settings_date_stamp_format), Modifier.padding(top = 8.dp))
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (format in StampFormat.entries) {
                    val selected = format == stamp.format
                    Choice(selected, { onChange(stamp.copy(format = format)) }, "setting-stamp-${format.name}", Modifier.fillMaxWidth()) { _ ->
                        Text(
                            format.format(SAMPLE_TIME),
                            style = TextStyle(fontFamily = Dseg14, fontSize = 18.sp, color = if (selected) Color(StampPainter.COLOR) else c.fg),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** A square option in the design's language: filled when selected. */
@Composable
private fun Choice(
    selected: Boolean,
    onSelect: () -> Unit,
    tag: String,
    modifier: Modifier,
    content: @Composable (Color) -> Unit,
) {
    val c = Shashinki.colors
    Box(
        modifier
            .heightIn(min = 48.dp)
            .background(if (selected) c.surface else c.bg, SquareShape)
            .border(1.dp, if (selected) c.fg else c.ruleStrong, SquareShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        content(if (selected) c.fg else c.muted)
    }
}

private val StampPosition.label: Int
    get() = when (this) {
        StampPosition.TOP_LEFT -> R.string.stamp_top_left
        StampPosition.TOP_RIGHT -> R.string.stamp_top_right
        StampPosition.BOTTOM_LEFT -> R.string.stamp_bottom_left
        StampPosition.BOTTOM_RIGHT -> R.string.stamp_bottom_right
    }

/** The date the format samples show. */
private val SAMPLE_TIME = LocalDateTime.of(2026, 12, 15, 14, 30)

/** "Develop NEFs from": the camera preview (fast) or the raw sensor data (slower, more latitude). */
@Composable
private fun DevelopMethodRow(current: DevelopMethod, onSelect: (DevelopMethod) -> Unit) {
    ChoiceRow(
        title = stringResource(R.string.settings_develop_method),
        choices = DevelopMethod.entries,
        current = current,
        label = { stringResource(if (it == DevelopMethod.PREVIEW) R.string.settings_develop_preview else R.string.settings_develop_raw) },
        note = stringResource(if (current == DevelopMethod.PREVIEW) R.string.settings_develop_preview_note else R.string.settings_develop_raw_note),
        tag = { "setting-develop-${it.name}" },
        onSelect = onSelect,
    )
}

/** Which single shots open in the Dark Room's LUT picker (D49). */
@Composable
private fun OpenAfterShotRow(current: OpenAfterShot, onSelect: (OpenAfterShot) -> Unit) {
    ChoiceRow(
        title = stringResource(R.string.settings_open_after_shot),
        choices = OpenAfterShot.entries,
        current = current,
        label = {
            stringResource(
                when (it) {
                    OpenAfterShot.OFF -> R.string.settings_open_after_shot_off
                    OpenAfterShot.APP -> R.string.settings_open_after_shot_app
                    OpenAfterShot.APP_AND_CAMERA -> R.string.settings_open_after_shot_both
                },
            )
        },
        note = stringResource(
            when (current) {
                OpenAfterShot.OFF -> R.string.settings_open_after_shot_off_note
                OpenAfterShot.APP -> R.string.settings_open_after_shot_app_note
                OpenAfterShot.APP_AND_CAMERA -> R.string.settings_open_after_shot_both_note
            },
        ),
        tag = { "setting-open-after-shot-${it.name}" },
        onSelect = onSelect,
    )
}

/** A title, a row of exclusive choices drawn as keys, and a note about the current one. */
@Composable
private fun <T> ChoiceRow(
    title: String,
    choices: List<T>,
    current: T,
    label: @Composable (T) -> String,
    note: String,
    tag: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val c = Shashinki.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = Shashinki.type.md)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in choices) {
                val selected = choice == current
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .background(if (selected) c.fg else c.bg, SquareShape)
                        .border(1.dp, if (selected) c.fg else c.ruleStrong, SquareShape)
                        .selectable(selected = selected, role = Role.RadioButton) { onSelect(choice) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag(tag(choice)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label(choice).uppercase(),
                        style = Shashinki.type.sm,
                        color = if (selected) c.bg else c.fg,
                        maxLines = 1,
                    )
                }
            }
        }
        Text(note, style = Shashinki.type.sm, color = c.muted)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(label, style = Shashinki.type.md, modifier = Modifier.weight(1f))
        Toggle(checked)
    }
}

/** A square on/off key in the design's language. */
@Composable
private fun Toggle(on: Boolean) {
    val c = Shashinki.colors
    Box(
        Modifier
            .size(width = 44.dp, height = 24.dp)
            .background(if (on) c.fg else c.bg, SquareShape)
            .border(1.dp, if (on) c.fg else c.ruleStrong, SquareShape)
            .padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(16.dp).background(if (on) c.bg else c.muted))
    }
}
