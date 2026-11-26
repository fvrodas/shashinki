package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.ptp.nikon.Kind

/** The connected screen: exposure controls, capture and (later) the intervalometer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShootScreen(
    state: ShootUiState,
    snackbar: SnackbarHostState,
    onStep: (Kind, Int) -> Unit,
    onSelect: (Kind, Long) -> Unit,
    onCapture: () -> Unit,
    onRefresh: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
    interval: @Composable () -> Unit = {},
) {
    val info = state.info
    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(info?.model ?: stringResource(R.string.app_name))
                        if (info != null && !info.verified && !info.demo) {
                            Text(stringResource(R.string.untested_model), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                    TextButton(onClick = onDisconnect) { Text(stringResource(R.string.disconnect)) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ExposureCard(
                exposure = state.exposure,
                pending = state.pending,
                apertureHint = state.apertureHint,
                onStep = onStep,
                onSelect = onSelect,
            )
            CaptureCard(
                capturing = state.capturing && !state.intervalRunning,
                enabled = state.exposure != null && !state.intervalRunning,
                onCapture = onCapture,
            )
            interval()
        }
    }
}
