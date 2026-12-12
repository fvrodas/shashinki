package dev.shashinki.app.ui.shoot

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.shashinki.app.R
import dev.shashinki.app.ui.components.AppBar
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.PxIcon
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.components.Sheet
import dev.shashinki.app.ui.components.Toast
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.ptp.nikon.Kind

enum class ShootTab(@DrawableRes val icon: Int, val label: Int) {
    CONTROL(R.drawable.px_target, R.string.tab_control),
    INTERVAL(R.drawable.px_clock, R.string.tab_interval),
    LOG(R.drawable.px_journal, R.string.tab_log),
    DEVELOP(R.drawable.px_image, R.string.tab_develop),
}

/**
 * The connected screen: the header with live status, and four tabs (Control, Interval, Log, Develop).
 * Phones get a bottom tab bar; wide landscape windows get a side rail and two-column tabs.
 */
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
    onPresets: () -> Unit = {},
    interval: @Composable (wide: Boolean, goTo: (ShootTab) -> Unit) -> Unit = { _, _ -> },
    develop: @Composable (wide: Boolean, contentPadding: PaddingValues, modifier: Modifier) -> Unit = { _, _, _ -> },
) {
    var tab by rememberSaveable { mutableStateOf(ShootTab.CONTROL) }
    var confirmEject by rememberSaveable { mutableStateOf(false) }
    var backlight by rememberSaveable { mutableStateOf(false) }
    val eject = { if (state.intervalRunning) confirmEject = true else onDisconnect() }
    BoxWithConstraints(modifier.fillMaxSize().background(Shashinki.colors.bg)) {
        val wide = maxWidth >= WIDE && maxWidth > maxHeight
        val body: @Composable (Modifier) -> Unit = { m ->
            Box(m) {
                TabContent(tab, state, wide, onStep, onSelect, onCapture, onRefresh, onPresets, interval, develop, goTo = { tab = it })
                Toast(snackbar, Modifier.align(Alignment.BottomCenter))
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                Rail(tab, state.intervalRunning, onSelect = { tab = it })
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Header(state, compact = true, backlight, { backlight = it }, onSettings, eject)
                    body(Modifier.weight(1f).fillMaxWidth())
                }
            }
        } else {
            Column(Modifier.fillMaxSize().imePadding()) {
                Header(state, compact = false, backlight, { backlight = it }, onSettings, eject)
                body(Modifier.weight(1f).fillMaxWidth())
                TabBar(tab, state.intervalRunning, onSelect = { tab = it })
            }
        }
    }
    if (confirmEject) {
        Sheet(onDismiss = { confirmEject = false }, title = stringResource(R.string.disconnect_confirm_title)) { close ->
            Text(
                stringResource(R.string.disconnect_confirm_body, state.intervalDone, state.intervalCount),
                style = Shashinki.type.md,
                color = Shashinki.colors.muted,
                modifier = Modifier.padding(bottom = 24.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentButton(stringResource(R.string.cancel), close, Modifier.weight(1f))
                InstrumentButton(
                    stringResource(R.string.disconnect),
                    { onDisconnect(); close() },
                    Modifier.weight(1f).testTag("confirm-eject"),
                    style = ButtonStyle.Danger,
                )
            }
        }
    }
}

@Composable
private fun TabContent(
    tab: ShootTab,
    state: ShootUiState,
    wide: Boolean,
    onStep: (Kind, Int) -> Unit,
    onSelect: (Kind, Long) -> Unit,
    onCapture: () -> Unit,
    onRefresh: () -> Unit,
    onPresets: () -> Unit,
    interval: @Composable (Boolean, (ShootTab) -> Unit) -> Unit,
    develop: @Composable (Boolean, PaddingValues, Modifier) -> Unit,
    goTo: (ShootTab) -> Unit,
) {
    val sides = WindowInsets.safeDrawing.only(if (wide) WindowInsetsSides.End + WindowInsetsSides.Bottom else WindowInsetsSides.Horizontal)
    val padding = if (wide) PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp) else PaddingValues(16.dp)
    when (tab) {
        ShootTab.LOG -> LogTab(
            state.journal,
            wide,
            onTakePhoto = { goTo(ShootTab.CONTROL) },
            contentPadding = padding,
            modifier = Modifier.windowInsetsPadding(sides),
        )
        ShootTab.DEVELOP -> develop(wide, padding, Modifier.windowInsetsPadding(sides))
        else -> Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(sides)
                .padding(padding)
                .testTag("tab-content-${tab.name}"),
        ) {
            if (tab == ShootTab.CONTROL) {
                ControlTab(state, wide, onStep, onSelect, onCapture, onRefresh, onPresets = onPresets)
            } else {
                interval(wide, goTo)
            }
        }
    }
}

@Composable
private fun Header(
    state: ShootUiState,
    compact: Boolean,
    backlight: Boolean,
    onBacklight: (Boolean) -> Unit,
    onSettings: () -> Unit,
    onEject: () -> Unit,
) {
    val c = Shashinki.colors
    val info = state.info
    val ejectDescription = stringResource(R.string.disconnect_description)
    AppBar(
        compact = compact,
        insetSides = if (compact) WindowInsetsSides.Top + WindowInsetsSides.End else WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
        showWordmarkCompact = false,
        actions = {
            IconKey(R.drawable.px_sliders, stringResource(R.string.settings), onSettings)
            if (compact) {
                // Icon only in the one-line landscape header, as in the design, so the LCD keeps its room.
                IconKey(R.drawable.px_logout, ejectDescription, onEject, Modifier.testTag("eject"))
            } else {
                InstrumentButton(
                    stringResource(R.string.disconnect),
                    onEject,
                    Modifier.semantics { contentDescription = ejectDescription }.testTag("eject"),
                    style = ButtonStyle.Ghost,
                    icon = R.drawable.px_logout,
                )
            }
        },
        subtitle = {
            // The model and the untested warning; the LCD below carries the live status.
            // In the one-line landscape header the LCD needs the room; only the warning stays.
            if (!compact) Meta(info?.model ?: "", Modifier.weight(1f, fill = false).testTag("status"))
            if (info != null && !info.verified && !info.demo) {
                Meta(stringResource(R.string.untested_model), color = c.accent, modifier = Modifier.weight(1f, fill = false))
            }
        },
    ) {
        Lcd(
            lcdReadout(state),
            backlight = backlight,
            onBacklight = onBacklight,
            modifier = Modifier.weight(1f).padding(top = if (compact) 0.dp else 4.dp),
            compact = compact,
        )
    }
}

@Composable
private fun IconKey(@DrawableRes icon: Int, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { PxIcon(icon, tint = Shashinki.colors.fg) }
}


@Composable
private fun TabBar(current: ShootTab, running: Boolean, onSelect: (ShootTab) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Shashinki.colors.bg).testTag("tabbar")) {
        Rule()
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .selectableGroup(),
        ) {
            ShootTab.entries.forEach { t ->
                TabKey(t, t == current, running && t == ShootTab.INTERVAL, vertical = false, Modifier.weight(1f).heightIn(min = 60.dp)) { onSelect(t) }
            }
        }
    }
}

@Composable
private fun Rail(current: ShootTab, running: Boolean, onSelect: (ShootTab) -> Unit) {
    Row(Modifier.fillMaxHeight().testTag("rail")) {
        Column(
            Modifier
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                .width(88.dp)
                .selectableGroup(),
            verticalArrangement = Arrangement.Center,
        ) {
            ShootTab.entries.forEach { t ->
                TabKey(t, t == current, running && t == ShootTab.INTERVAL, vertical = true, Modifier.fillMaxWidth().height(72.dp)) { onSelect(t) }
            }
        }
        Box(Modifier.fillMaxHeight().width(1.dp).background(Shashinki.colors.rule))
    }
}

@Composable
private fun TabKey(tab: ShootTab, selected: Boolean, badge: Boolean, vertical: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Shashinki.colors
    val color = if (selected) c.fg else c.muted
    val running = stringResource(R.string.tab_running)
    Box(
        modifier
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics { if (badge) stateDescription = running }
            .testTag("tab-${tab.name}"),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                Modifier
                    .align(if (vertical) Alignment.CenterStart else Alignment.TopCenter)
                    .then(if (vertical) Modifier.size(2.dp, 32.dp) else Modifier.size(32.dp, 2.dp))
                    .background(c.fg),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PxIcon(tab.icon, tint = color)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(tab.label).uppercase(), style = Shashinki.type.xs.copy(letterSpacing = 0.08.em), color = color)
                if (badge) Box(Modifier.padding(start = 4.dp).offset(y = (-1).dp).size(6.dp).background(c.accent))
            }
        }
    }
}

private val WIDE = 600.dp
