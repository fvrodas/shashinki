package dev.shashinki.app.ui.connect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.data.AttachedCamera
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.ui.describeError
import dev.shashinki.app.ui.resolve
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.android.UsbMode

/** Everything before a camera is connected: plug-in hint, permission, Mass Storage, errors, demo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(
    state: CameraState,
    onConnect: () -> Unit,
    onRetry: () -> Unit,
    onDemo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (state) {
                    CameraState.Lost -> Message(
                        icon = Icons.Filled.Warning,
                        title = stringResource(R.string.error_disconnected),
                        body = stringResource(R.string.connect_lost_body),
                    )
                    CameraState.NoCamera -> Message(
                        icon = Icons.Filled.Info,
                        title = stringResource(R.string.connect_plug_in_title),
                        body = stringResource(R.string.connect_plug_in_body),
                    )
                    is CameraState.NeedsPermission -> {
                        Message(
                            icon = Icons.Filled.Lock,
                            title = stringResource(R.string.connect_permission_title, state.camera.name),
                            body = stringResource(
                                if (state.denied) R.string.connect_permission_denied else R.string.connect_permission_body,
                            ),
                        )
                        Button(onClick = onConnect) { Text(stringResource(R.string.connect_permission_button)) }
                    }
                    is CameraState.Available -> {
                        Message(
                            icon = Icons.Filled.Info,
                            title = stringResource(R.string.connect_available_title, state.camera.name),
                            body = null,
                        )
                        Button(onClick = onConnect) { Text(stringResource(R.string.connect_button)) }
                    }
                    is CameraState.MassStorage -> Message(
                        icon = Icons.Filled.Warning,
                        title = stringResource(R.string.connect_mass_storage_title),
                        body = stringResource(R.string.connect_mass_storage_body),
                    )
                    is CameraState.Connecting -> {
                        CircularProgressIndicator()
                        Text(
                            stringResource(R.string.connect_connecting, state.name),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    is CameraState.Failed -> {
                        Message(
                            icon = Icons.Filled.Warning,
                            title = stringResource(R.string.connect_failed_title),
                            body = describeError(state.error).resolve(),
                        )
                        Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                    }
                    is CameraState.Connected -> Unit
                }
                if (state !is CameraState.Connecting && state !is CameraState.Connected) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onDemo) { Text(stringResource(R.string.connect_demo)) }
                }
            }
        }
    }
}

@Composable
private fun Message(icon: ImageVector, title: String, body: String?) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
    Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    if (body != null) {
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Preview
@Composable
private fun ConnectPreview() {
    ShashinkiTheme(dynamicColor = false) {
        ConnectScreen(
            CameraState.NeedsPermission(AttachedCamera("k", "D70", UsbMode.PTP, true)),
            onConnect = {}, onRetry = {}, onDemo = {},
        )
    }
}
