package dev.shashinki.app.ui.develop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.LinkButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.develop.RawSettings
import androidx.compose.ui.graphics.Color
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The editor: the photo with the chosen LUT and a strength slider. The graded preview is drawn
 * over the original at `alpha = strength`, which is the same blend the export applies per pixel
 * (D42), so dragging the slider only redraws. Hold the photo to compare with the original;
 * pinch to zoom, double-tap to reset.
 */
@Composable
internal fun EditorPane(state: DevelopUiState, wide: Boolean, actions: DevelopActions, contentPadding: PaddingValues, modifier: Modifier) {
    val lut = state.lut ?: return
    // Local while dragging, so the slider doesn't wait for a round trip through the ViewModel.
    var strength by remember(lut.id) { mutableFloatStateOf(state.strength) }
    val onStrength = { v: Float ->
        strength = v
        actions.onStrength(v)
    }
    val ready = state.graded != null && state.exporting == null
    // Export stays pinned under the scrolling content, so it is always in reach.
    if (wide) {
        Row(modifier.padding(contentPadding).testTag("develop-editor"), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Box(Modifier.weight(1.6f).fillMaxHeight(), contentAlignment = Alignment.Center) { Preview(state, strength) }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    PhotoHeader(state, actions.onBack)
                    Controls(lut.name, strength, onStrength, actions.onChangeLut, ready)
                    state.raw?.let { RawControls(state.photo?.key, it, actions.onRaw, state.exporting == null) }
                }
                ExportRow(state.exporting, actions.onExport)
            }
        }
    } else {
        Column(modifier.padding(contentPadding).testTag("develop-editor")) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                PhotoHeader(state, actions.onBack)
                Preview(state, strength)
                Controls(lut.name, strength, onStrength, actions.onChangeLut, ready)
                state.raw?.let { RawControls(state.photo?.key, it, actions.onRaw, state.exporting == null) }
            }
            ExportRow(state.exporting, actions.onExport)
        }
    }
}

/** Raw adjustments (stage B): exposure, warmth, highlights. Applied before the look. */
@Composable
private fun RawControls(photoKey: String?, initial: RawSettings, onRaw: (RawSettings) -> Unit, enabled: Boolean) {
    var raw by remember(photoKey) { mutableStateOf(initial) }
    val set = { next: RawSettings ->
        raw = next
        onRaw(next)
    }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp).testTag("editor-raw"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Rule()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Meta(stringResource(R.string.develop_raw_title), Modifier.weight(1f))
            LinkButton(stringResource(R.string.develop_reset), { set(RawSettings()) }, Modifier.testTag("editor-raw-reset"))
        }
        RawSlider(
            stringResource(R.string.develop_exposure),
            stringResource(R.string.develop_ev, String.format(Locale.ROOT, "%+.1f", raw.exposure)),
            raw.exposure, -2f..2f, steps = 39, enabled, "editor-exposure",
        ) { set(raw.copy(exposure = (it * 10).roundToInt() / 10f)) }
        RawSlider(
            stringResource(R.string.develop_warmth),
            String.format(Locale.ROOT, "%+d", (raw.warmth * 100).roundToInt()),
            raw.warmth, -1f..1f, steps = 39, enabled, "editor-warmth",
        ) { set(raw.copy(warmth = (it * 20).roundToInt() / 20f)) }
        RawSlider(
            stringResource(R.string.develop_highlights),
            stringResource(R.string.develop_percent, (raw.highlights * 100).roundToInt()),
            raw.highlights, 0f..1f, steps = 19, enabled, "editor-highlights",
        ) { set(raw.copy(highlights = (it * 20).roundToInt() / 20f)) }
    }
}

@Composable
private fun RawSlider(
    label: String,
    value: String,
    current: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    tag: String,
    onChange: (Float) -> Unit,
) {
    val c = Shashinki.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Meta(label, Modifier.weight(1f))
        Meta(value, color = c.fg)
    }
    Slider(
        value = current,
        onValueChange = onChange,
        valueRange = range,
        steps = steps,
        enabled = enabled,
        colors = SliderDefaults.colors(
            thumbColor = c.fg,
            activeTrackColor = c.fg,
            inactiveTrackColor = c.ruleStrong,
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
            disabledThumbColor = c.dim,
            disabledActiveTrackColor = c.dim,
            disabledInactiveTrackColor = c.rule,
        ),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }.testTag(tag),
    )
}

/** The Export button, or the export's progress while it runs. */
@Composable
private fun ExportRow(exporting: Float?, onExport: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (exporting != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Meta(stringResource(R.string.develop_exporting), Modifier.weight(1f))
                Meta(stringResource(R.string.develop_percent, (exporting * 100).roundToInt()), color = Shashinki.colors.fg)
            }
            ProgressLine(exporting, Modifier.testTag("editor-export-progress"))
        } else {
            InstrumentButton(
                stringResource(R.string.develop_export),
                onExport,
                Modifier.fillMaxWidth().testTag("editor-export"),
                style = ButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun Preview(state: DevelopUiState, strength: Float) {
    val original = state.preview ?: return
    var comparing by remember { mutableStateOf(false) }
    var scale by remember(state.photo?.key) { mutableFloatStateOf(1f) }
    var offset by remember(state.photo?.key) { mutableStateOf(Offset.Zero) }
    val comparingText = stringResource(R.string.develop_comparing)
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(original.width.toFloat() / original.height)
            .clipToBounds()
            .background(Shashinki.colors.surface)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        comparing = true
                        tryAwaitRelease()
                        comparing = false
                    },
                    onDoubleTap = {
                        scale = 1f
                        offset = Offset.Zero
                    },
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                    val maxX = size.width * (scale - 1) / 2
                    val maxY = size.height * (scale - 1) / 2
                    offset = Offset((offset.x + pan.x).coerceIn(-maxX, maxX), (offset.y + pan.y).coerceIn(-maxY, maxY))
                }
            }
            .semantics {
                contentDescription = state.photo?.filename ?: ""
                if (comparing) stateDescription = comparingText
            }
            .testTag("editor-preview"),
    ) {
        val layer = Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = offset.x
            translationY = offset.y
        }
        Image(original, contentDescription = null, contentScale = ContentScale.Fit, modifier = layer)
        state.graded?.let { graded ->
            Image(
                graded,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                // Alpha in a lambda: a slider drag changes only the draw phase.
                modifier = layer.graphicsLayer { alpha = if (comparing) 0f else strength }.testTag("editor-graded"),
            )
        }
        if (comparing) {
            Meta(
                stringResource(R.string.develop_original),
                color = Shashinki.colors.fg,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Shashinki.colors.bg).padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun Controls(lutName: String, strength: Float, onStrength: (Float) -> Unit, onChangeLut: () -> Unit, ready: Boolean) {
    val c = Shashinki.colors
    val percent = (strength * 100).roundToInt()
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Meta(stringResource(R.string.develop_strength), Modifier.weight(1f))
            Text(stringResource(R.string.develop_percent, percent), style = Shashinki.type.lg, modifier = Modifier.testTag("editor-percent"))
        }
        val strengthText = stringResource(R.string.develop_strength)
        Slider(
            value = strength,
            onValueChange = { onStrength((it * 100).roundToInt() / 100f) },
            enabled = ready,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = c.fg,
                activeTrackColor = c.fg,
                inactiveTrackColor = c.ruleStrong,
                disabledThumbColor = c.dim,
                disabledActiveTrackColor = c.dim,
                disabledInactiveTrackColor = c.rule,
            ),
            modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp).semantics { contentDescription = strengthText }.testTag("editor-slider"),
        )
        // The slider comes first: on a landscape phone it must stay in view.
        Rule()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Meta(stringResource(R.string.develop_look), Modifier.padding(end = 12.dp))
            Text(lutName, style = Shashinki.type.md, modifier = Modifier.weight(1f).testTag("editor-lut"), maxLines = 1)
            LinkButton(stringResource(R.string.develop_change_look), onChangeLut, Modifier.testTag("editor-change"))
        }
        Text(stringResource(R.string.develop_compare_hint), style = Shashinki.type.sm, color = c.muted)
        Text(stringResource(R.string.develop_export_hint), style = Shashinki.type.sm, color = c.muted)
    }
}

private const val MAX_ZOOM = 4f
