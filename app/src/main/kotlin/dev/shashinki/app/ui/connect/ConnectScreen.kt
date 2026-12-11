package dev.shashinki.app.ui.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.data.AttachedCamera
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.ui.components.AppBar
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.LiveDot
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.describeError
import dev.shashinki.app.ui.resolve
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.android.UsbMode

/** Everything before a camera is connected: plug-in hint, permission, Mass Storage, errors, demo. */
@Composable
fun ConnectScreen(
    state: CameraState,
    onConnect: () -> Unit,
    onRetry: () -> Unit,
    onDemo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val copy = copyFor(state)
    BoxWithConstraints(modifier.fillMaxSize().background(Shashinki.colors.bg)) {
        val wide = maxWidth >= WIDE && maxWidth > maxHeight
        Column(Modifier.fillMaxSize()) {
            AppBar(compact = wide) {
                val connecting = state is CameraState.Connecting
                Meta(stringResource(if (connecting) R.string.status_connecting else R.string.status_no_camera))
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // At least the viewport tall, so the actions sit at the bottom when there is room.
                val body = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                if (wide) {
                    Row(body.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) { Headline(copy) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Details(state, copy)
                            Actions(state, onConnect, onRetry, onDemo)
                        }
                    }
                } else {
                    Column(
                        body.padding(start = 16.dp, end = 16.dp, top = 48.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                            Headline(copy)
                            Details(state, copy)
                        }
                        Actions(state, onConnect, onRetry, onDemo, Modifier.padding(top = 24.dp))
                    }
                }
            }
        }
    }
}

/** Title, lead paragraph and whether to show the setup steps, per state. */
private data class Copy(val title: String, val lead: String?, val error: String? = null, val steps: Boolean = false)

@Composable
private fun copyFor(state: CameraState): Copy = when (state) {
    CameraState.NoCamera, is CameraState.Connected ->
        Copy(stringResource(R.string.connect_plug_in_title), stringResource(R.string.connect_plug_in_body), steps = true)
    CameraState.Lost ->
        Copy(stringResource(R.string.connect_lost_title), stringResource(R.string.connect_lost_body), steps = true)
    is CameraState.NeedsPermission -> Copy(
        stringResource(R.string.connect_permission_title, state.camera.name),
        stringResource(if (state.denied) R.string.connect_permission_denied else R.string.connect_permission_body),
    )
    is CameraState.Available -> Copy(stringResource(R.string.connect_available_title, state.camera.name), null)
    is CameraState.MassStorage ->
        Copy(stringResource(R.string.connect_mass_storage_title), stringResource(R.string.connect_mass_storage_body), steps = true)
    is CameraState.Connecting -> Copy(stringResource(R.string.connect_connecting_title), null)
    is CameraState.Failed -> Copy(stringResource(R.string.connect_failed_title), null, error = describeError(state.error).resolve())
}

@Composable
private fun Headline(copy: Copy) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Meta(stringResource(R.string.connect_tagline))
        Text(copy.title, style = Shashinki.type.xl.copy(letterSpacing = Shashinki.type.xl.fontSize * 0.06f), modifier = Modifier.semantics { heading() })
    }
    if (copy.lead != null) {
        Text(copy.lead, style = Shashinki.type.md, color = Shashinki.colors.muted, modifier = Modifier.widthIn(max = 420.dp))
    }
}

@Composable
private fun Details(state: CameraState, copy: Copy) {
    if (copy.error != null) {
        Text(
            copy.error,
            style = Shashinki.type.sm,
            color = Shashinki.colors.accent,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
    }
    if (copy.steps) Steps()
    if (state is CameraState.Connecting) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Shashinki.colors.surface)
                .padding(16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveDot(recording = true)
            Text(stringResource(R.string.connect_connecting, state.name), style = Shashinki.type.sm)
        }
    }
}

@Composable
private fun Steps() {
    Column(Modifier.fillMaxWidth()) {
        Rule()
        listOf(R.string.connect_step_ptp, R.string.connect_step_card, R.string.connect_step_power).forEachIndexed { i, step ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("%02d".format(i + 1), style = Shashinki.type.sm, color = Shashinki.colors.muted, modifier = Modifier.width(40.dp))
                Text(stringResource(step), style = Shashinki.type.sm, modifier = Modifier.weight(1f))
            }
            Rule()
        }
    }
}

@Composable
private fun Actions(
    state: CameraState,
    onConnect: () -> Unit,
    onRetry: () -> Unit,
    onDemo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val block = Modifier.fillMaxWidth()
        when (state) {
            is CameraState.NeedsPermission ->
                InstrumentButton(stringResource(R.string.connect_permission_button), onConnect, block, ButtonStyle.Primary)
            is CameraState.Available ->
                InstrumentButton(stringResource(R.string.connect_button), onConnect, block, ButtonStyle.Primary)
            is CameraState.Failed ->
                InstrumentButton(stringResource(R.string.retry), onRetry, block, ButtonStyle.Primary)
            else -> Unit
        }
        if (state !is CameraState.Connecting && state !is CameraState.Connected) {
            InstrumentButton(stringResource(R.string.connect_demo), onDemo, block)
        }
        Text(stringResource(R.string.connect_note), style = Shashinki.type.sm, color = Shashinki.colors.muted)
    }
}

private val WIDE = 600.dp

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun ConnectPreview() {
    ShashinkiTheme {
        ConnectScreen(
            CameraState.NeedsPermission(AttachedCamera("k", "D70", UsbMode.PTP, true)),
            onConnect = {}, onRetry = {}, onDemo = {},
        )
    }
}
