package dev.shashinki.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.ui.connect.ConnectScreen
import dev.shashinki.app.ui.connect.ConnectViewModel

/** Picks the screen from the connection state: Shoot while connected, Connect otherwise. */
@Composable
fun AppRoot(viewModel: ConnectViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (val s = state) {
        is CameraState.Connected -> Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(s.info.model)
        }
        else -> ConnectScreen(
            state = s,
            onConnect = viewModel::connect,
            onRetry = viewModel::retry,
            onDemo = viewModel::startDemo,
        )
    }
}
