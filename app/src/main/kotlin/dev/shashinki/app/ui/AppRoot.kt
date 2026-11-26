package dev.shashinki.app.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.shashinki.app.R
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.ui.connect.ConnectScreen
import dev.shashinki.app.ui.connect.ConnectViewModel
import dev.shashinki.app.ui.shoot.ShootMessage
import dev.shashinki.app.ui.shoot.ShootScreen
import dev.shashinki.app.ui.shoot.ShootViewModel

/** Picks the screen from the connection state: Shoot while connected, Connect otherwise. */
@Composable
fun AppRoot(viewModel: ConnectViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (val s = state) {
        is CameraState.Connected -> ShootRoute()
        else -> ConnectScreen(
            state = s,
            onConnect = viewModel::connect,
            onRetry = viewModel::retry,
            onDemo = viewModel::startDemo,
        )
    }
}

@Composable
private fun ShootRoute(viewModel: ShootViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val messageText = shootMessageText()
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(messageText(it)) }
    }
    ShootScreen(
        state = state,
        snackbar = snackbar,
        onStep = viewModel::step,
        onSelect = viewModel::select,
        onCapture = viewModel::capture,
        onRefresh = viewModel::refresh,
        onDisconnect = viewModel::disconnect,
    )
}

/** Resolves snackbar text for a message. */
@Composable
private fun shootMessageText(): (ShootMessage) -> String {
    val resources = LocalResources.current
    return { m ->
        when (m) {
            is ShootMessage.Captured ->
                resources.getString(if (m.result.confirmed) R.string.capture_confirmed else R.string.capture_unconfirmed)
            is ShootMessage.Failed -> describeError(m.error).resolve(resources)
        }
    }
}
