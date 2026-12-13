package dev.shashinki.app.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.shashinki.app.R
import dev.shashinki.app.ui.theme.Shashinki

/**
 * The header: the wordmark with [actions] on the first line and a metadata [status] line below it.
 * In [compact] mode (landscape) everything sits on one line.
 */
@Composable
fun AppBar(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    /** Which window edges to pad for; beside a side rail, the start edge is already handled. */
    insetSides: WindowInsetsSides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
    actions: @Composable RowScope.() -> Unit = {},
    /** Small text after the wordmark, such as the camera model. */
    subtitle: @Composable RowScope.() -> Unit = {},
    /** Whether the one-line [compact] header still shows the wordmark. */
    showWordmarkCompact: Boolean = true,
    /** Whether to show [status] at all (the Dark Room tab hides the LCD). */
    showStatus: Boolean = true,
    status: @Composable RowScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(insetSides)),
    ) {
        if (compact) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // As in the design, landscape drops the wordmark to give the status (the LCD) room.
                if (showWordmarkCompact) Wordmark()
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (showStatus) status()
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { subtitle() }
                actions()
            }
        } else {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Wordmark()
                    Row(
                        Modifier.weight(1f).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) { subtitle() }
                    actions()
                }
                if (showStatus) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) { status() }
                }
            }
        }
        Rule()
    }
}

@Composable
private fun Wordmark(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.app_name).uppercase(),
        style = Shashinki.type.md.copy(letterSpacing = 0.18.em),
        modifier = modifier.semantics { heading() },
    )
}

/** The status square: green while connected, blinking accent while an interval records. */
@Composable
fun LiveDot(recording: Boolean, modifier: Modifier = Modifier) {
    val c = Shashinki.colors
    val alpha = if (recording) {
        val blink by rememberInfiniteTransition(label = "rec").animateFloat(
            initialValue = 1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                keyframes {
                    durationMillis = 1000
                    1f at 0
                    1f at 499
                    0.25f at 500
                    0.25f at 999
                },
                RepeatMode.Restart,
                StartOffset(0),
            ),
            label = "blink",
        )
        blink
    } else {
        1f
    }
    Box(
        modifier.size(8.dp).alpha(alpha).background(if (recording) c.accent else c.ok),
    )
}
