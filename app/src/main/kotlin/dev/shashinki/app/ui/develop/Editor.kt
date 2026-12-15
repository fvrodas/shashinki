package dev.shashinki.app.ui.develop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import dev.shashinki.app.data.develop.StampPainter
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.shashinki.app.R
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.LinkButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.SquareShape
import dev.shashinki.develop.RawSettings
import java.util.Locale
import kotlin.math.roundToInt

/** The adjustment the editor's one slider controls. The raw ones appear only for raw sources (stage B). */
enum class EditorTab(val label: Int, val raw: Boolean) {
    STRENGTH(R.string.develop_strength, raw = false),
    EXPOSURE(R.string.develop_exposure, raw = true),
    WARMTH(R.string.develop_warmth, raw = true),
    HIGHLIGHTS(R.string.develop_highlights, raw = true),
}

/**
 * The editor: the photo with the chosen look, and below it (beside it on wide windows) a fixed
 * control block that never scrolls: a tab row choosing what the slider adjusts (Strength, plus
 * Exposure, Warmth and Highlights for raw sources), the slider with its value, and a row with
 * the look (tap to change it) and Export. The preview takes all the remaining room.
 *
 * The graded preview is drawn over the original at `alpha = strength`, which is the same blend
 * the export applies per pixel (D42), so dragging the Strength slider only redraws. Hold the photo
 * to compare with the original; pinch to zoom, double-tap to reset.
 */
@Composable
internal fun EditorPane(
    state: DevelopUiState,
    wide: Boolean,
    actions: DevelopActions,
    contentPadding: PaddingValues,
    modifier: Modifier,
    tab: EditorTab = EditorTab.STRENGTH,
    onTab: (EditorTab) -> Unit = {},
) {
    val lut = state.lut ?: return
    // Local while dragging, so the sliders don't wait for a round trip through the ViewModel.
    var strength by remember(lut.id) { mutableFloatStateOf(state.strength) }
    var raw by remember(state.photo?.key) { mutableStateOf(state.raw ?: RawSettings()) }
    // "Original" has no look, so no strength; a JPEG original has no adjustments at all.
    val tabs = EditorTab.entries.filter { (!it.raw || state.raw != null) && !(it == EditorTab.STRENGTH && lut.isOriginal) }
    // Held in the ViewModel: portrait and landscape draw this pane from different branches, so local state would reset on rotation.
    val shown = if (tab in tabs) tab else tabs.firstOrNull()
    val lutName = if (lut.isOriginal) stringResource(R.string.develop_original) else lut.name
    val controls: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().testTag("editor-controls"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tabs.size > 1 && shown != null) TabRow(tabs, shown, onTab)
            if (shown != null) {
                ValueSlider(
                    tab = shown,
                    strength = strength,
                    raw = raw,
                    enabled = state.exporting == null && (shown != EditorTab.STRENGTH || state.graded != null),
                    onStrength = {
                        strength = it
                        actions.onStrength(it)
                    },
                    onRaw = {
                        raw = it
                        actions.onRaw(it)
                    },
                )
            } else {
                Text(
                    stringResource(if (state.stamp != null) R.string.develop_original_hint_stamp else R.string.develop_original_hint),
                    style = Shashinki.type.sm,
                    color = Shashinki.colors.muted,
                    modifier = Modifier.testTag("editor-original-hint"),
                )
            }
            BottomRow(lutName, actions.onChangeLut, state.exporting, actions.onExport)
        }
    }
    if (wide) {
        Row(modifier.padding(contentPadding).testTag("develop-editor"), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Preview(state, strength, !lut.isOriginal, Modifier.weight(1.5f).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight()) {
                EditorHeader(state, actions.onBack)
                Spacer(Modifier.weight(1f))
                controls()
            }
        }
    } else {
        Column(modifier.padding(contentPadding).testTag("develop-editor"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorHeader(state, actions.onBack)
            Preview(state, strength, !lut.isOriginal, Modifier.weight(1f).fillMaxWidth())
            controls()
        }
    }
}

/** One line: back, file name and time; a second, small: the camera details (and RAW for raw sources). */
@Composable
private fun EditorHeader(state: DevelopUiState, onBack: () -> Unit) {
    val photo = state.photo ?: return
    val c = Shashinki.colors
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackKey(onBack)
            Text(photo.filename, style = Shashinki.type.md, modifier = Modifier.weight(1f).padding(start = 4.dp), maxLines = 1)
            Meta(photo.captured?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "")
        }
        val source = when {
            state.raw != null -> stringResource(R.string.develop_source_raw)
            photo.fromPreview -> stringResource(R.string.develop_source_preview)
            else -> null
        }
        val line = listOfNotNull(exifLine(state), source).joinToString(" · ")
        if (line.isNotEmpty()) {
            Text(
                line,
                style = Shashinki.type.sm,
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp).testTag(if (state.raw != null) "develop-from-raw" else "develop-from-preview"),
            )
        }
    }
}

/** The photo, fitted in whatever room is left, with pinch-to-zoom and (with a look, [compare]) hold-to-compare. */
@Composable
private fun Preview(state: DevelopUiState, strength: Float, compare: Boolean, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        val original = state.preview ?: return@Box
        var comparing by remember { mutableStateOf(false) }
        var scale by remember(state.photo?.key) { mutableFloatStateOf(1f) }
        var offset by remember(state.photo?.key) { mutableStateOf(Offset.Zero) }
        val comparingText = stringResource(R.string.develop_comparing)
        Box(
            Modifier
                .aspectRatio(original.width.toFloat() / original.height)
                .clipToBounds()
                .background(Shashinki.colors.surface)
                .pointerInput(compare) {
                    detectTapGestures(
                        onPress = {
                            if (!compare) return@detectTapGestures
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
            state.stamp?.let { stamp ->
                val context = LocalContext.current
                val typeface = remember { StampPainter.typeface(context) }
                // Drawn with the export's own painter, sized from the shown image, so the preview matches the file.
                Spacer(
                    layer
                        .drawBehind { drawIntoCanvas { StampPainter.draw(it.nativeCanvas, size.width, size.height, stamp, typeface) } }
                        .testTag("editor-stamp")
                        .semantics { contentDescription = stamp.text },
                )
            }
            if (compare) {
                val c = Shashinki.colors
                Meta(
                    stringResource(if (comparing) R.string.develop_original else R.string.develop_hold_to_compare),
                    color = if (comparing) c.fg else c.muted,
                    modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).background(c.bg.copy(alpha = 0.7f)).padding(horizontal = 4.dp),
                )
            }
        }
    }
}

/** Segmented tabs: which adjustment the slider below controls. */
@Composable
private fun TabRow(tabs: List<EditorTab>, current: EditorTab, onSelect: (EditorTab) -> Unit) {
    val c = Shashinki.colors
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (t in tabs) {
            val selected = t == current
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .background(if (selected) c.fg else c.bg, SquareShape)
                    .border(1.dp, if (selected) c.fg else c.ruleStrong, SquareShape)
                    .selectable(selected = selected, role = Role.Tab) { onSelect(t) }
                    .padding(horizontal = 4.dp)
                    .testTag("editor-tab-${t.name}"),
                contentAlignment = Alignment.Center,
            ) {
                // Shrinks to fit narrow columns (four tabs beside the photo in landscape).
                BasicText(
                    stringResource(t.label).uppercase(),
                    style = Shashinki.type.xs.copy(color = if (selected) c.bg else c.fg, textAlign = TextAlign.Center),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 13.sp, stepSize = 0.5.sp),
                )
            }
        }
    }
}

/** The selected adjustment: its name, value and Reset, and the slider. */
@Composable
private fun ValueSlider(
    tab: EditorTab,
    strength: Float,
    raw: RawSettings,
    enabled: Boolean,
    onStrength: (Float) -> Unit,
    onRaw: (RawSettings) -> Unit,
) {
    val label = stringResource(tab.label)
    val (value, range, steps) = when (tab) {
        EditorTab.STRENGTH -> Triple(strength, 0f..1f, 0)
        EditorTab.EXPOSURE -> Triple(raw.exposure, -2f..2f, 39)
        EditorTab.WARMTH -> Triple(raw.warmth, -1f..1f, 39)
        EditorTab.HIGHLIGHTS -> Triple(raw.highlights, 0f..1f, 19)
    }
    val text = when (tab) {
        EditorTab.STRENGTH -> stringResource(R.string.develop_percent, (strength * 100).roundToInt())
        EditorTab.EXPOSURE -> stringResource(R.string.develop_ev, String.format(Locale.ROOT, "%+.1f", raw.exposure))
        EditorTab.WARMTH -> String.format(Locale.ROOT, "%+d", (raw.warmth * 100).roundToInt())
        EditorTab.HIGHLIGHTS -> stringResource(R.string.develop_percent, (raw.highlights * 100).roundToInt())
    }
    fun set(v: Float) = when (tab) {
        EditorTab.STRENGTH -> onStrength((v * 100).roundToInt() / 100f)
        EditorTab.EXPOSURE -> onRaw(raw.copy(exposure = (v * 10).roundToInt() / 10f))
        EditorTab.WARMTH -> onRaw(raw.copy(warmth = (v * 20).roundToInt() / 20f))
        EditorTab.HIGHLIGHTS -> onRaw(raw.copy(highlights = (v * 20).roundToInt() / 20f))
    }
    val default = when (tab) {
        EditorTab.STRENGTH -> 1f
        else -> 0f
    }
    val c = Shashinki.colors
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
            Meta(label, Modifier.weight(1f))
            if (value != default) {
                LinkButton(stringResource(R.string.develop_reset), { set(default) }, Modifier.testTag("editor-reset"))
            }
            Text(text, style = Shashinki.type.lg, modifier = Modifier.padding(start = 8.dp).testTag("editor-value"))
        }
        Slider(
            value = value,
            onValueChange = ::set,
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
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label }
                .testTag(
                    when (tab) {
                        EditorTab.STRENGTH -> "editor-slider"
                        EditorTab.EXPOSURE -> "editor-exposure"
                        EditorTab.WARMTH -> "editor-warmth"
                        EditorTab.HIGHLIGHTS -> "editor-highlights"
                    },
                ),
        )
    }
}

/** The look (tap to choose another) and Export, or the export's progress while it runs. */
@Composable
private fun BottomRow(lutName: String, onChangeLut: () -> Unit, exporting: Float?, onExport: () -> Unit) {
    val c = Shashinki.colors
    Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .border(1.dp, c.ruleStrong, SquareShape)
                .clickable(role = Role.Button, enabled = exporting == null, onClick = onChangeLut)
                .padding(horizontal = 12.dp)
                .testTag("editor-change"),
            verticalArrangement = Arrangement.Center,
        ) {
            Meta(stringResource(R.string.develop_look))
            Text(lutName, style = Shashinki.type.sm, maxLines = 1, modifier = Modifier.testTag("editor-lut"))
        }
        if (exporting != null) {
            Column(Modifier.weight(1f).fillMaxHeight().testTag("editor-export-progress"), verticalArrangement = Arrangement.Center) {
                Row {
                    Meta(stringResource(R.string.develop_exporting), Modifier.weight(1f))
                    Meta(stringResource(R.string.develop_percent, (exporting * 100).roundToInt()), color = c.fg)
                }
                ProgressLine(exporting, Modifier.padding(top = 6.dp))
            }
        } else {
            InstrumentButton(
                stringResource(R.string.develop_export_short),
                onExport,
                Modifier.weight(1f).fillMaxHeight().testTag("editor-export"),
                style = ButtonStyle.Primary,
            )
        }
    }
}

private const val MAX_ZOOM = 4f
