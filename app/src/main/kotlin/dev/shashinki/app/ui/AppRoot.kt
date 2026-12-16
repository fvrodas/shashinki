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
import dev.shashinki.app.ui.shoot.SettingsDialog
import dev.shashinki.app.ui.shoot.SettingsViewModel
import dev.shashinki.app.ui.shoot.IntervalViewModel
import dev.shashinki.app.ui.shoot.PresetMessage
import dev.shashinki.app.ui.shoot.PresetsSheet
import dev.shashinki.app.ui.shoot.PresetsViewModel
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
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import androidx.core.net.toUri
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.res.stringResource
import dev.shashinki.app.data.develop.ImportProblem
import dev.shashinki.app.data.develop.ImportSummary
import dev.shashinki.app.data.develop.importSources
import dev.shashinki.app.ui.develop.DevelopActions
import dev.shashinki.app.ui.develop.DevelopMessage
import dev.shashinki.app.ui.develop.DevelopStep
import dev.shashinki.develop.CubeException
import dev.shashinki.app.ui.develop.DevelopTab
import dev.shashinki.app.ui.develop.DevelopViewModel
import dev.shashinki.app.ui.shoot.ShootMessage
import dev.shashinki.app.ui.shoot.ShootScreen
import dev.shashinki.app.ui.shoot.ShootTab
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
    presetsVm: PresetsViewModel = hiltViewModel(),
    developVm: DevelopViewModel = hiltViewModel(),
) {
    val interval by intervalVm.state.collectAsStateWithLifecycle()
    val presets by presetsVm.state.collectAsStateWithLifecycle()
    var showPresets by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(ShootTab.CONTROL) }
    LaunchedEffect(interval.fields) { presetsVm.setPlanFields(interval.fields) }
    val settings by settingsVm.settings.collectAsStateWithLifecycle()
    val details by settingsVm.details.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val state by viewModel.state.collectAsStateWithLifecycle()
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
            details = details,
            onLoadDetails = settingsVm::loadDetails,
            onDevelopMethod = settingsVm::setDevelopMethod,
            onDateStamp = settingsVm::setDateStamp,
            onOpenAfterShot = settingsVm::setOpenAfterShot,
            onDisconnect = viewModel::disconnect,
            intervalRunning = state.intervalRunning,
            intervalDone = state.intervalDone,
            intervalCount = state.intervalCount,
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
    val snackbar = remember { SnackbarHostState() }
    val messageText = shootMessageText()
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(messageText(it)) }
    }
    val developText = developMessageText()
    val openLabel = stringResource(R.string.develop_open)
    LaunchedEffect(developVm) {
        developVm.messages.collect { m ->
            if (m is DevelopMessage.Exported) {
                val result = snackbar.showSnackbar(developText(m), actionLabel = openLabel, duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) openImage(context, m.result.uri.toUri())
            } else if (m is DevelopMessage.NewShot) {
                val result = snackbar.showSnackbar(developText(m), actionLabel = openLabel, duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) {
                    tab = ShootTab.DEVELOP
                    developVm.openCaptured(m.handle)
                }
            } else {
                snackbar.showSnackbar(developText(m))
            }
        }
    }
    val develop by developVm.state.collectAsStateWithLifecycle()
    // A new single shot opens in the Dark Room's LUT picker when Settings say so (D49).
    LaunchedEffect(viewModel) {
        viewModel.openInDarkRoom.collect { handle ->
            tab = ShootTab.DEVELOP
            developVm.openCaptured(handle)
        }
    }
    // Back from the picker of a photo opened after a shot returns to where it was taken.
    val developBack = {
        val toControl = developVm.state.value.let { it.fromShot && it.step == DevelopStep.PICKER }
        developVm.back()
        if (toControl) tab = ShootTab.CONTROL
    }
    // .cube has no registered MIME type, so the picker shows everything; the store checks the files.
    val importLuts = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        developVm.import(context.importSources(uris))
    }
    // Android 8–9 need the storage permission to write to Pictures; from 10, MediaStore needs none.
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) developVm.export() else developVm.exportDenied()
    }
    val export = {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            developVm.export()
        }
    }
    val developActions = remember(developVm) {
        DevelopActions(
            onSelect = developVm::select,
            onVisible = developVm::visible,
            onCancelDownload = developVm::cancelDownload,
            onBack = developBack,
            onRefresh = developVm::refresh,
            thumbnail = developVm::thumbnail,
            originalPreview = developVm::originalPreview,
            lutPreview = developVm::lutPreview,
            onChooseLut = developVm::chooseLut,
            onImport = { importLuts.launch(arrayOf("*/*")) },
            onDeleteLut = developVm::deleteLut,
            onStrength = developVm::setStrength,
            onChangeLut = { developVm.back() },
            onExport = export,
            onRaw = developVm::setRaw,
            onEditorTab = developVm::setEditorTab,
        )
    }
    val presetText = presetMessageText()
    LaunchedEffect(presetsVm) {
        presetsVm.messages.collect { snackbar.showSnackbar(presetText(it)) }
    }
    if (showPresets) {
        PresetsSheet(
            state = presets,
            onApply = { id ->
                presetsVm.apply(id)?.let { a ->
                    a.raws.forEach { (kind, raw) -> viewModel.select(kind, raw) }
                    a.interval?.let { intervalVm.applyPreset(it.every, it.count) }
                }
            },
            onSave = presetsVm::save,
            onDelete = presetsVm::delete,
            onDismiss = { showPresets = false },
        )
    }
    ShootScreen(
        state = state,
        snackbar = snackbar,
        onStep = viewModel::step,
        onSelect = viewModel::select,
        onCapture = viewModel::capture,
        onRefresh = viewModel::refresh,
        tab = tab,
        onTab = { tab = it },
        onSettings = { showSettings = true },
        onPresets = { showPresets = true },
        interval = { wide, goTo ->
            IntervalTab(
                state = interval,
                wide = wide,
                onEvery = intervalVm::onEvery,
                onCount = intervalVm::onCount,
                onDelay = intervalVm::onDelay,
                onStart = startInterval,
                onStop = intervalVm::stop,
                onNew = intervalVm::dismissSummary,
                goTo = goTo,
                onPresets = { showPresets = true },
            )
        },
        develop = { wide, padding, modifier ->
            DevelopTab(
                state = develop,
                wide = wide,
                actions = developActions,
                contentPadding = padding,
                modifier = modifier,
            )
        },
    )
}

/** Resolves snackbar text for a Develop message. */
@Composable
private fun developMessageText(): (DevelopMessage) -> String {
    val resources = LocalResources.current
    return { m ->
        when (m) {
            is DevelopMessage.Failed -> describeError(m.error).resolve(resources)
            DevelopMessage.RawOnly -> resources.getString(R.string.develop_raw_only)
            DevelopMessage.Paused -> resources.getString(R.string.develop_paused_message)
            is DevelopMessage.Deleted -> resources.getString(R.string.develop_lut_deleted, m.name)
            is DevelopMessage.Imported -> importSummaryText(m.summary, resources)
            is DevelopMessage.Exported -> resources.getString(R.string.develop_exported, m.result.displayName)
            is DevelopMessage.RawFallback -> resources.getString(R.string.develop_raw_fallback, m.error.message ?: m.error.javaClass.simpleName)
            DevelopMessage.ShotNotFound -> resources.getString(R.string.develop_shot_not_found)
            is DevelopMessage.NewShot -> resources.getString(R.string.develop_new_shot)
        }
    }
}

/** Shows an exported photo in the gallery app. */
private fun openImage(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // No gallery app: the photo is saved all the same.
    }
}

/** "Imported 2 LUTs · 1 file skipped: broken.cube isn't a valid LUT (expected 8 entries, found 1)". */
internal fun importSummaryText(summary: ImportSummary, resources: Resources): String {
    val parts = mutableListOf<String>()
    if (summary.imported.isNotEmpty() || summary.skipped.isEmpty()) {
        parts += resources.getQuantityString(R.plurals.develop_imported, summary.imported.size, summary.imported.size)
    }
    summary.skipped.firstOrNull()?.let { first ->
        val why = when (val p = first.problem) {
            ImportProblem.NotCube -> resources.getString(R.string.develop_import_not_cube, first.name)
            ImportProblem.Unreadable -> resources.getString(R.string.develop_import_unreadable, first.name)
            ImportProblem.Duplicate -> resources.getString(R.string.develop_import_duplicate, first.name)
            is ImportProblem.Invalid -> resources.getString(R.string.develop_import_invalid, first.name, cubeErrorText(p.error, resources))
        }
        parts += resources.getQuantityString(R.plurals.develop_import_skipped, summary.skipped.size, summary.skipped.size, why)
    }
    return parts.joinToString(" · ")
}

private fun cubeErrorText(e: CubeException, resources: Resources): String = when (e) {
    is CubeException.MissingSize -> resources.getString(R.string.cube_missing_size)
    is CubeException.SizeOutOfRange -> resources.getString(R.string.cube_size_out_of_range, e.size)
    is CubeException.Both1DAnd3D -> resources.getString(R.string.cube_both)
    is CubeException.WrongEntryCount -> resources.getString(R.string.cube_wrong_count, e.expected, e.got)
    is CubeException.BadNumber -> resources.getString(R.string.cube_bad_number, e.line)
    is CubeException.BadDomain -> resources.getString(R.string.cube_bad_domain)
    is CubeException.TooLarge -> resources.getString(R.string.cube_too_large)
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

/** Resolves snackbar text for a preset message. */
@Composable
private fun presetMessageText(): (PresetMessage) -> String {
    val resources = LocalResources.current
    return { m ->
        val id = when (m) {
            is PresetMessage.Saved -> R.string.presets_msg_saved
            is PresetMessage.Deleted -> R.string.presets_msg_deleted
            is PresetMessage.Applied -> R.string.presets_msg_applied
        }
        resources.getString(id, m.name)
    }
}
