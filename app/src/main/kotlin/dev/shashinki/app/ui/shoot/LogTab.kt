package dev.shashinki.app.ui.shoot

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.shashinki.app.R
import dev.shashinki.app.data.JournalEntry
import dev.shashinki.app.data.ShotSource
import dev.shashinki.app.data.ShotStatus
import dev.shashinki.app.ui.components.InstrumentButton
import dev.shashinki.app.ui.components.Meta
import dev.shashinki.app.ui.components.PxIcon
import dev.shashinki.app.ui.components.Rule
import dev.shashinki.app.ui.components.SectionHead
import dev.shashinki.app.ui.describeError
import dev.shashinki.app.ui.resolve
import dev.shashinki.app.ui.theme.Shashinki
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Every shot of this session, newest first; two columns on wide windows. */
@Composable
fun LogTab(entries: List<JournalEntry>, wide: Boolean, onTakePhoto: () -> Unit, contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val full = GridItemSpan(if (wide) 2 else 1)
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (wide) 2 else 1),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(32.dp),
        modifier = modifier.fillMaxSize().testTag("log"),
    ) {
        item(span = { full }) {
            SectionHead(stringResource(R.string.log_title)) {
                Meta(pluralStringResource(R.plurals.log_count, entries.size, entries.size))
            }
        }
        if (entries.isEmpty()) {
            item(span = { full }) { Empty(onTakePhoto) }
        } else {
            items(entries, key = { it.id }) { LogRow(it) }
        }
    }
}

@Composable
private fun Empty(onTakePhoto: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PxIcon(R.drawable.px_image, tint = Shashinki.colors.muted, size = 44.dp)
        Text(stringResource(R.string.log_empty_title), style = Shashinki.type.lg)
        Text(stringResource(R.string.log_empty_body), style = Shashinki.type.sm, color = Shashinki.colors.muted)
        InstrumentButton(stringResource(R.string.log_take_photo), onTakePhoto)
    }
}

@Composable
private fun LogRow(e: JournalEntry) {
    val c = Shashinki.colors
    Column(Modifier.fillMaxWidth().testTag("log-${e.id}")) {
        Rule()
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    shotStatusText(e),
                    style = Shashinki.type.md,
                    color = if (e.status == ShotStatus.FAILED) c.accent else c.fg,
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                val tag = if (e.source == ShotSource.INTERVAL) stringResource(R.string.tag_interval, e.index) else stringResource(R.string.tag_single)
                Meta(
                    tag,
                    color = if (e.source == ShotSource.INTERVAL) c.fg else c.muted,
                    modifier = Modifier.border(1.dp, c.ruleStrong).padding(horizontal = 4.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(e.exposure.orEmpty(), style = Shashinki.type.sm, color = c.muted, maxLines = 1, modifier = Modifier.weight(1f))
                Text(clockTime(e.atWallMs), style = Shashinki.type.sm, color = c.muted)
            }
        }
    }
}

/** How a shot ended, in words. */
@Composable
internal fun shotStatusText(e: JournalEntry): String = when (e.status) {
    ShotStatus.OK -> stringResource(R.string.shot_ok)
    ShotStatus.UNCONFIRMED -> stringResource(R.string.shot_unconfirmed)
    ShotStatus.FAILED -> e.error?.let { describeError(it).resolve() } ?: stringResource(R.string.shot_failed)
}

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss")

/** Local time of day for display. */
internal fun clockTime(wallMs: Long): String = Instant.ofEpochMilli(wallMs).atZone(ZoneId.systemDefault()).format(CLOCK)
