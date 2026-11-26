package dev.shashinki.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import dev.shashinki.app.ui.shoot.IntervalTab
import dev.shashinki.app.ui.shoot.exposureLine
import dev.shashinki.app.ui.shoot.SettingsDialog
import dev.shashinki.app.ui.shoot.SettingsViewModel
import dev.shashinki.app.ui.shoot.IntervalViewModel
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
private fun ShootRoute(
    viewModel: ShootViewModel = hiltViewModel(),
    intervalVm: IntervalViewModel = hiltViewModel(),
    settingsVm: SettingsViewModel = hiltViewModel(),
) {
    val interval by intervalVm.state.collectAsStateWithLifecycle()
    val settings by settingsVm.settings.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val view = LocalView.current
    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    if (showSettings) {
        SettingsDialog(
            settings = settings,
            onKeepScreenOn = settingsVm::setKeepScreenOn,
            onVibrate = settingsVm::setVibrate,
            onDismiss = { showSettings = false },
        )
    }
    // Ask once for notifications (API 33+) when a run starts; the run works either way.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { intervalVm.start() }
    val context = LocalContext.current
    val startInterval = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            intervalVm.start()
        }
    }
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
        onSettings = { showSettings = true },
        interval = { wide, goTo ->
            IntervalTab(
                state = interval,
                exposure = state.exposure?.let(::exposureLine),
                wide = wide,
                onEvery = intervalVm::onEvery,
                onCount = intervalVm::onCount,
                onDelay = intervalVm::onDelay,
                onStart = startInterval,
                onStop = intervalVm::stop,
                onNew = intervalVm::dismissSummary,
                goTo = goTo,
            )
        },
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
