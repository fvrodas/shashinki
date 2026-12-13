package dev.shashinki.app.ui.develop

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.data.develop.CardPhoto
import dev.shashinki.app.data.develop.LibraryState
import dev.shashinki.app.data.develop.LutEntry
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.LinkButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.PxIcon
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.components.SectionHead
import dev.shashinki.app.ui.describeError
import dev.shashinki.app.ui.resolve
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.develop.RawSettings
import dev.shashinki.ptp.PtpDateTime
import java.util.Locale

/** What the Develop tab can ask for. Defaults do nothing, for previews and tests. */
class DevelopActions(
    val onSelect: (CardPhoto) -> Unit = {},
    /** The grid's tiles on screen, so their details are read first (L1). */
    val onVisible: (List<CardPhoto>) -> Unit = {},
    val onCancelDownload: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val thumbnail: suspend (CardPhoto) -> ImageBitmap? = { null },
    /** The open photo at picker size, unchanged. */
    val originalPreview: () -> ImageBitmap? = { null },
    /** The open photo through a LUT, at picker size. */
    val lutPreview: suspend (LutEntry) -> ImageBitmap? = { null },
    val onChooseLut: (LutEntry) -> Unit = {},
    /** Opens the system file picker for `.cube` files. */
    val onImport: () -> Unit = {},
    val onDeleteLut: (LutEntry) -> Unit = {},
    /** Editor: the LUT strength, 0..1. */
    val onStrength: (Float) -> Unit = {},
    /** Editor: back to the picker to choose another look. */
    val onChangeLut: () -> Unit = {},
    /** Editor: save the developed photo to the gallery. */
    val onExport: () -> Unit = {},
    /** Editor, raw sources only: exposure, warmth and highlights (stage B). */
    val onRaw: (RawSettings) -> Unit = {},
    /** Editor: which adjustment the slider controls. */
    val onEditorTab: (EditorTab) -> Unit = {},
)

/**
 * The Develop tab: the card's photos as a grid; a selected photo opens in the photo pane (the
 * LUT picker, then the editor). Phones show one at a time; wide windows put them side by side.
 * Stateless: [state] plus [actions].
 */
@Composable
fun DevelopTab(
    state: DevelopUiState,
    wide: Boolean,
    actions: DevelopActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val onBack = actions.onBack
    val onSelect = actions.onSelect
    val onRefresh = actions.onRefresh
    val thumbnail = actions.thumbnail
    val onCancelDownload = actions.onCancelDownload
    val photoPane: @Composable (Modifier) -> Unit = { m ->
        when (state.step) {
            DevelopStep.EDITOR -> EditorPane(state, wide, actions, contentPadding, m, state.editorTab, actions.onEditorTab)
            else -> LutPickerPane(state, wide, actions, contentPadding, m)
        }
    }
    BackHandler(enabled = state.step != DevelopStep.LIBRARY) { onBack() }
    Box(modifier.fillMaxSize().testTag("develop")) {
        when {
            // The editor takes the whole width: photo | controls.
            wide && state.step == DevelopStep.EDITOR && state.photo != null -> photoPane(Modifier.fillMaxSize())
            wide -> Row(Modifier.fillMaxSize()) {
                Library(state, wide = true, onSelect, onRefresh, thumbnail, actions.onVisible, contentPadding, Modifier.weight(1f).fillMaxHeight())
                if (state.photo != null) {
                    Box(Modifier.fillMaxHeight().width(1.dp).background(Shashinki.colors.rule))
                    photoPane(Modifier.weight(1f).fillMaxHeight())
                }
            }
            state.step == DevelopStep.LIBRARY || state.photo == null ->
                Library(state, wide = false, onSelect, onRefresh, thumbnail, actions.onVisible, contentPadding, Modifier.fillMaxSize())
            else -> photoPane(Modifier.fillMaxSize())
        }
        state.downloading?.let { DownloadOverlay(it, onCancelDownload) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Library(
    state: DevelopUiState,
    wide: Boolean,
    onSelect: (CardPhoto) -> Unit,
    onRefresh: () -> Unit,
    thumbnail: suspend (CardPhoto) -> ImageBitmap?,
    onVisible: (List<CardPhoto>) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier,
) {
    val lib = state.library
    val grid = rememberLazyGridState()
    val photos = (lib as? LibraryState.Ready)?.photos.orEmpty()
    val currentPhotos by rememberUpdatedState(photos)
    LaunchedEffect(grid) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.map { it.key } }
            .distinctUntilChanged()
            .collect { keys ->
                val byKey = currentPhotos.associateBy { it.key }
                onVisible(keys.mapNotNull { byKey[it] })
            }
    }
    val refreshing = lib is LibraryState.Loading || (lib as? LibraryState.Ready)?.refreshing == true
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = modifier.testTag("develop-library"),
    ) {
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Adaptive(if (wide) 104.dp else 96.dp),
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
            item(span = full) {
                Column {
                    SectionHead(stringResource(R.string.develop_card)) {
                        (lib as? LibraryState.Ready)?.let {
                            if (it.pending > 0) {
                                Meta(stringResource(R.string.develop_reading, it.photos.size - it.pending, it.photos.size), Modifier.testTag("develop-reading"))
                            } else {
                                Meta(pluralStringResource(R.plurals.develop_count, it.photos.size, it.photos.size))
                            }
                        }
                        LinkButton(stringResource(R.string.develop_refresh), onRefresh, Modifier.testTag("develop-refresh"))
                    }
                    if (state.paused) PausedNote()
                }
            }
            when (lib) {
                LibraryState.Idle, LibraryState.Loading -> item(span = full) { Message(stringResource(R.string.develop_loading)) }
                LibraryState.NoCard -> item(span = full) {
                    Message(stringResource(R.string.error_no_card), stringResource(R.string.develop_no_card_body))
                }
                LibraryState.Unsupported -> item(span = full) {
                    Message(stringResource(R.string.error_card_not_supported), stringResource(R.string.develop_unsupported_body))
                }
                is LibraryState.Failed -> item(span = full) {
                    Message(describeError(lib.error).resolve()) {
                        InstrumentButton(stringResource(R.string.develop_retry), onRefresh)
                    }
                }
                is LibraryState.Ready -> if (lib.photos.isEmpty()) {
                    item(span = full) { Message(stringResource(R.string.develop_empty_title), stringResource(R.string.develop_empty_body)) }
                } else {
                    items(lib.photos, key = { it.key }) { photo ->
                        PhotoTile(photo, selected = photo.key == state.photo?.key, paused = state.paused, thumbnail, onSelect)
                    }
                }
            }
        }
    }
}

@Composable
private fun PausedNote() {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("develop-paused"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(6.dp).background(Shashinki.colors.accent))
        Meta(stringResource(R.string.develop_paused), color = Shashinki.colors.fg, maxLines = 2)
    }
}

@Composable
private fun Message(title: String, body: String? = null, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PxIcon(R.drawable.px_image, tint = Shashinki.colors.muted, size = 44.dp)
        Text(title, style = Shashinki.type.lg)
        body?.let { Text(it, style = Shashinki.type.sm, color = Shashinki.colors.muted) }
        action()
    }
}

@Composable
private fun PhotoTile(
    photo: CardPhoto,
    selected: Boolean,
    paused: Boolean,
    thumbnail: suspend (CardPhoto) -> ImageBitmap?,
    onSelect: (CardPhoto) -> Unit,
) {
    val c = Shashinki.colors
    if (!photo.loaded) {
        PendingTile(photo)
        return
    }
    var image by remember(photo.key) { mutableStateOf<ImageBitmap?>(null) }
    // Paused tiles retry once the run ends.
    LaunchedEffect(photo.key, paused) { if (image == null) image = thumbnail(photo) }
    val time = photo.captured?.let(::clock) ?: ""
    val description = stringResource(
        when {
            photo.fromPreview -> R.string.develop_photo_description_raw
            photo.rawSibling -> R.string.develop_photo_description_pair
            else -> R.string.develop_photo_description
        },
        photo.filename,
        time,
    )
    Column(
        Modifier
            .clickable(role = Role.Button) { onSelect(photo) }
            .semantics(mergeDescendants = true) { contentDescription = description }
            .testTag("photo-${photo.filename}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .background(c.surface)
                .border(1.dp, if (selected) c.fg else c.rule),
            contentAlignment = Alignment.Center,
        ) {
            val img = image
            if (img != null) {
                Image(
                    img,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    alpha = if (photo.developable) 1f else 0.4f,
                    modifier = Modifier.fillMaxSize().padding(1.dp),
                )
            } else {
                PxIcon(R.drawable.px_image, tint = c.dim)
            }
            when {
                photo.fromPreview -> Badge(stringResource(R.string.develop_badge_raw), accent = false)
                photo.rawSibling -> Badge(stringResource(R.string.develop_badge_pair), accent = false)
            }
        }
        // Name and time on separate lines: three columns on a phone leave no room for both.
        Column {
            Meta(photo.filename.substringBeforeLast('.'), color = if (photo.developable) c.fg else c.muted)
            Meta(time)
        }
    }
}

/** A file whose details are still being read: an empty frame, not selectable. */
@Composable
private fun PendingTile(photo: CardPhoto) {
    val c = Shashinki.colors
    val description = stringResource(R.string.develop_pending)
    Column(
        Modifier.semantics(mergeDescendants = true) { contentDescription = description }.testTag("pending-${photo.handle}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).border(1.dp, c.rule), contentAlignment = Alignment.Center) {
            PxIcon(R.drawable.px_image, tint = c.rule)
        }
        Column {
            Meta("·····", color = c.dim)
            Meta(" ")
        }
    }
}

@Composable
private fun BoxScope.Badge(text: String, accent: Boolean) {
    val c = Shashinki.colors
    Meta(
        text,
        color = if (accent) c.accent else c.fg,
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(4.dp)
            .background(c.bg)
            .border(1.dp, if (accent) c.accent else c.ruleStrong)
            .padding(horizontal = 4.dp),
    )
}

@Composable
private fun BoxScope.DownloadOverlay(d: DownloadUi, onCancel: () -> Unit) {
    val c = Shashinki.colors
    Box(
        Modifier
            .matchParentSize()
            .background(c.bg.copy(alpha = 0.85f))
            .clickable(enabled = true, onClick = {}) // swallow taps on the grid below
            .testTag("develop-download"),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.widthIn(max = 320.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Meta(stringResource(R.string.develop_downloading, d.photo.filename))
            Text(stringResource(R.string.develop_percent, (d.fraction * 100).toInt()), style = Shashinki.type.xl)
            ProgressLine(d.fraction)
            InstrumentButton(stringResource(R.string.develop_cancel), onCancel, Modifier.fillMaxWidth().testTag("develop-cancel"))
        }
    }
}

/** A flat progress bar in the design's style. */
@Composable
internal fun ProgressLine(fraction: Float, modifier: Modifier = Modifier) {
    val c = Shashinki.colors
    Box(modifier.fillMaxWidth().height(4.dp).background(c.rule)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(c.fg))
    }
}

/** The selected photo's name, capture details and a Back link. */
@Composable
internal fun PhotoHeader(state: DevelopUiState, onBack: () -> Unit) {
    val photo = state.photo ?: return
    val c = Shashinki.colors
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackKey(onBack)
            Text(photo.filename, style = Shashinki.type.md, modifier = Modifier.weight(1f).padding(start = 4.dp), maxLines = 1)
            Meta(photo.captured?.let(::clock) ?: "")
        }
        exifLine(state)?.let { Text(it, style = Shashinki.type.sm, color = c.muted, modifier = Modifier.padding(top = 4.dp)) }
        if (state.raw != null) {
            Text(stringResource(R.string.develop_from_raw), style = Shashinki.type.sm, color = c.muted, modifier = Modifier.testTag("develop-from-raw"))
        } else if (photo.fromPreview) {
            Text(stringResource(R.string.develop_from_preview), style = Shashinki.type.sm, color = c.muted, modifier = Modifier.testTag("develop-from-preview"))
        }
        Rule(Modifier.padding(top = 8.dp))
    }
}

/** The back arrow (48 dp target), read out as "Back". */
@Composable
internal fun BackKey(onBack: () -> Unit) {
    val back = stringResource(R.string.develop_back)
    Box(
        Modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClick = onBack)
            .semantics { contentDescription = back }
            .testTag("develop-back"),
        contentAlignment = Alignment.Center,
    ) { PxIcon(R.drawable.px_arrow_left, tint = Shashinki.colors.fg) }
}

/** "NIKON D70 · 1/250 · f/5.6 · ISO 400", from the original's EXIF. */
internal fun exifLine(state: DevelopUiState): String? {
    val e = state.exif ?: return null
    val parts = buildList {
        e.model?.let(::add)
        e.exposureTime?.toDouble()?.takeIf { it > 0 }?.let { s ->
            add(if (s < 0.3) "1/${Math.round(1 / s)}" else decimal(s) + "\"")
        }
        e.fNumber?.toDouble()?.takeIf { it > 0 }?.let { add("f/" + decimal(it)) }
        e.iso?.let { add("ISO $it") }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** One decimal, dropped when it is zero ("5.6", "8"), independent of the locale. */
private fun decimal(v: Double) = String.format(Locale.ROOT, "%.1f", v).removeSuffix(".0")

private fun clock(t: PtpDateTime) = "%02d:%02d".format(t.hour, t.minute)
