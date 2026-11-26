package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.platform.testTag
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
    onSettings: () -> Unit = {},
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
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                    }
                    TextButton(onClick = onDisconnect) { Text(stringResource(R.string.disconnect)) }
                },
            )
        },
    ) { padding ->
        val exposureAndCapture: @Composable () -> Unit = {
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
        }
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            if (maxWidth >= TWO_PANE_MIN_WIDTH) {
                // Tablets and landscape: Exposure | Intervalometer, each pane scrolling on its own.
                Row(Modifier.fillMaxSize().testTag("two-pane"), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Pane(Modifier.weight(1f)) { exposureAndCapture() }
                    Pane(Modifier.weight(1f)) { interval() }
                }
            } else {
                Pane(Modifier.fillMaxSize().testTag("one-pane")) {
                    exposureAndCapture()
                    interval()
                }
            }
        }
    }
}

@Composable
private fun Pane(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

/** From this window width the screen shows two panes (Material's medium width class). */
private val TWO_PANE_MIN_WIDTH = 600.dp
