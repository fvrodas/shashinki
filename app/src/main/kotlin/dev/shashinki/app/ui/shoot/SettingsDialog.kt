package dev.shashinki.app.ui.shoot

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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.data.Settings
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.components.Sheet
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.SquareShape

/** App settings, in a sheet: there are only two switches (see D20). */
@Composable
fun SettingsDialog(
    settings: Settings,
    onKeepScreenOn: (Boolean) -> Unit,
    onVibrate: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    Sheet(onDismiss = onDismiss, title = stringResource(R.string.settings), closeLabel = stringResource(R.string.done)) {
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Rule()
            SwitchRow(stringResource(R.string.settings_keep_screen_on), settings.keepScreenOn, onKeepScreenOn, "setting-screen")
            Rule()
            SwitchRow(stringResource(R.string.settings_vibrate), settings.vibrateOnShot, onVibrate, "setting-vibrate")
            Rule()
            Text(
                stringResource(R.string.settings_plan_note),
                style = Shashinki.type.sm,
                color = Shashinki.colors.muted,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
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
