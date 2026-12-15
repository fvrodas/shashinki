package dev.shashinki.app.ui.develop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.data.develop.LutEntry
import dev.shashinki.app.ui.components.ButtonStyle
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.PxIcon
import dev.shashinki.app.ui.components.SectionHead
import dev.shashinki.app.ui.components.Sheet
import dev.shashinki.app.ui.theme.Shashinki

/**
 * The LUT picker: the open photo rendered through each LUT. First the original (no look: edit or
 * export the photo as it is), then the film looks, then imported LUTs, and an Import tile. Long-press an imported LUT to delete it.
 */
@Composable
internal fun LutPickerPane(state: DevelopUiState, wide: Boolean, actions: DevelopActions, contentPadding: PaddingValues, modifier: Modifier) {
    var confirmDelete by rememberSaveable { mutableStateOf<String?>(null) }
    val photoKey = state.photo?.key ?: return
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (wide) 120.dp else 104.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize().testTag("develop-photo"),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                PhotoHeader(state, actions.onBack)
                SectionHead(stringResource(R.string.develop_luts))
            }
        }
        item(key = "original") {
            LutCell(
                name = stringResource(R.string.develop_original),
                key = photoKey,
                load = { actions.originalPreview() },
                selected = state.lut?.isOriginal == true,
                tag = "lut-original",
                onClick = { actions.onChooseLut(LutEntry.ORIGINAL) },
            )
        }
        items(state.luts, key = { it.id }) { lut ->
            LutCell(
                name = lut.name,
                key = photoKey + lut.id,
                load = { actions.lutPreview(lut) },
                selected = lut.id == state.lut?.id,
                tag = "lut-${lut.name}",
                onClick = { actions.onChooseLut(lut) },
                onLongClick = if (lut.builtIn) null else ({ confirmDelete = lut.id }),
                deleteLabel = if (lut.builtIn) null else stringResource(R.string.develop_lut_delete),
            )
        }
        item(key = "import") { ImportCell(actions.onImport) }
    }
    val doomed = state.luts.firstOrNull { it.id == confirmDelete }
    if (doomed != null) {
        Sheet(onDismiss = { confirmDelete = null }, title = stringResource(R.string.develop_lut_delete_title)) { close ->
            Text(
                stringResource(R.string.develop_lut_delete_body, doomed.name),
                style = Shashinki.type.md,
                color = Shashinki.colors.muted,
                modifier = Modifier.padding(bottom = 24.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentButton(stringResource(R.string.cancel), close, Modifier.weight(1f))
                InstrumentButton(
                    stringResource(R.string.develop_lut_delete),
                    { actions.onDeleteLut(doomed); close() },
                    Modifier.weight(1f).testTag("confirm-lut-delete"),
                    style = ButtonStyle.Danger,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LutCell(
    name: String,
    key: String,
    load: suspend () -> ImageBitmap?,
    selected: Boolean,
    tag: String,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)? = null,
    deleteLabel: String? = null,
) {
    val c = Shashinki.colors
    var image by remember(key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(key) { image = load() }
    Column(
        Modifier
            .then(
                if (onClick != null) {
                    Modifier.combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .semantics(mergeDescendants = true) {
                contentDescription = name
                if (onLongClick != null && deleteLabel != null) onLongClick(deleteLabel) { onLongClick(); true }
            }
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 2f)
                .background(c.surface)
                .border(1.dp, if (selected) c.fg else c.rule),
            contentAlignment = Alignment.Center,
        ) {
            val img = image
            if (img != null) {
                Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().padding(1.dp))
            } else {
                PxIcon(R.drawable.px_image, tint = c.dim)
            }
        }
        Meta(name, color = if (onClick == null) c.muted else c.fg, maxLines = 2)
    }
}

@Composable
private fun ImportCell(onImport: () -> Unit) {
    val c = Shashinki.colors
    Column(
        Modifier
            .combinedClickable(role = Role.Button, onClick = onImport)
            .testTag("lut-import"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(3f / 2f).border(1.dp, c.ruleStrong),
            contentAlignment = Alignment.Center,
        ) { PxIcon(R.drawable.px_plus, tint = c.fg) }
        Meta(stringResource(R.string.develop_import), color = c.fg, maxLines = 2)
    }
}
