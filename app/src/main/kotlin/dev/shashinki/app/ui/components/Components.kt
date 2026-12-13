package dev.shashinki.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.SquareShape

/** Minimum touch target; also the size of the ± steppers. */
val Hit: Dp = 48.dp

/** A small uppercase label (section heads, field labels, metadata). */
@Composable
fun Meta(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Shashinki.colors.muted,
    maxLines: Int = 1,
    textAlign: TextAlign? = null,
) {
    Text(
        text.uppercase(),
        style = Shashinki.type.meta,
        textAlign = textAlign,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** A hairline. The design separates content with rules instead of cards. */
@Composable
fun Rule(modifier: Modifier = Modifier, color: Color = Shashinki.colors.rule) {
    Box(modifier.fillMaxWidth().height(1.dp).background(color))
}

/** Section title on the left, optional details on the right. */
@Composable
fun SectionHead(title: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 24.dp).padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Meta(title, Modifier.weight(1f).semantics { heading() })
        trailing()
    }
}

@Composable
fun PxIcon(@DrawableRes icon: Int, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = 22.dp) {
    Icon(
        painterResource(icon),
        contentDescription = null,
        tint = if (tint == Color.Unspecified) LocalContentColor.current else tint,
        modifier = modifier.size(size),
    )
}

enum class ButtonStyle { Primary, Outlined, Danger, Ghost }

/** The design's square, uppercase button. */
@Composable
fun InstrumentButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.Outlined,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) {
    val c = Shashinki.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val (bg, border, fg) = when {
        !enabled && style == ButtonStyle.Primary -> Triple(c.raise, c.raise, c.dim)
        !enabled -> Triple(Color.Transparent, if (style == ButtonStyle.Ghost) Color.Transparent else c.rule, c.dim)
        style == ButtonStyle.Primary -> Triple(if (pressed) Color.White else c.fg, c.fg, c.bg)
        style == ButtonStyle.Danger && pressed -> Triple(c.accent, c.accent, c.onAccent)
        style == ButtonStyle.Danger -> Triple(Color.Transparent, c.accent, c.accent)
        style == ButtonStyle.Ghost -> Triple(Color.Transparent, if (pressed) c.ruleStrong else Color.Transparent, c.fg)
        else -> Triple(if (pressed) c.raise else Color.Transparent, if (pressed) c.fg else c.ruleStrong, c.fg)
    }
    Row(
        modifier
            .heightIn(min = Hit)
            .widthIn(min = 44.dp)
            .background(bg, SquareShape)
            .border(BorderStroke(1.dp, border), SquareShape)
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (style == ButtonStyle.Ghost) 8.dp else 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) PxIcon(icon, tint = fg)
        Text(text.uppercase(), style = Shashinki.type.md.copy(letterSpacing = 0.06.em), color = fg, maxLines = 1)
    }
}

/** A square ± stepper key. */
@Composable
fun StepButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Shashinki.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier
            .size(Hit)
            .background(if (pressed && enabled) c.fg else Color.Transparent, SquareShape)
            .border(1.dp, if (enabled) c.ruleStrong else c.rule, SquareShape)
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        PxIcon(icon, tint = if (!enabled) c.dim else if (pressed) c.bg else c.fg)
    }
}

/** An underlined text link, as for "Edit" in the interval summary. */
@Composable
fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text,
        style = Shashinki.type.sm.copy(textDecoration = TextDecoration.Underline),
        maxLines = 1,
        modifier = modifier
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .wrapContentHeight(Alignment.CenterVertically)
            .padding(horizontal = 4.dp),
    )
}

/** A key / value line, as in the design's summary tables. */
@Composable
fun SummaryRow(key: String, modifier: Modifier = Modifier, value: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 32.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            key.uppercase(),
            style = Shashinki.type.sm.copy(letterSpacing = 0.04.em),
            color = Shashinki.colors.muted,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        value()
    }
}

@Composable
fun SummaryRow(key: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Shashinki.colors.fg) {
    SummaryRow(key, modifier) { Text(value, style = Shashinki.type.sm, color = valueColor, maxLines = 1) }
}

/** A table of [SummaryRow]s between two rules. */
@Composable
fun Summary(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Rule()
        Column(Modifier.padding(vertical = 8.dp), content = content)
        Rule()
    }
}

/** A large, centred input on the surface colour, as for the interval fields. */
@Composable
fun BigField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    error: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Number,
    textStyle: TextStyle = Shashinki.type.xl,
    onDone: (() -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val c = Shashinki.colors
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        visualTransformation = visualTransformation,
        enabled = enabled,
        singleLine = true,
        interactionSource = source,
        textStyle = textStyle.copy(color = if (enabled) c.fg else c.muted, textAlign = TextAlign.Center),
        cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = modifier,
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .background(if (enabled) c.surface else Color.Transparent, SquareShape)
                    .border(
                        if (focused || error) 2.dp else 1.dp,
                        if (focused || error) c.accent else c.ruleStrong,
                        SquareShape,
                    )
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) { inner() }
        },
    )
}

/**
 * Shows up to four digits as `MM:SS`, filled from the right like a microwave keypad:
 * `30` reads `00:30`, `1500` reads `15:00`. The text itself stays digits only.
 */
object ClockMask : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val digits = text.text
        val n = digits.length.coerceAtMost(4)
        val p = digits.takeLast(4).padStart(4, '0')
        // Digit slot 0..3 sits at display position 0, 1, 3, 4 (the colon is at 2).
        fun pos(slot: Int) = if (slot < 2) slot else slot + 1
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                if (offset >= n) 5 else pos(4 - n + offset.coerceAtLeast(0))

            override fun transformedToOriginal(offset: Int): Int {
                val slot = if (offset <= 2) offset else offset - 1
                return (slot - (4 - n)).coerceIn(0, n)
            }
        }
        return TransformedText(AnnotatedString(p.take(2) + ":" + p.takeLast(2)), mapping)
    }
}

/**
 * A minutes:seconds field: digits only, shown through [ClockMask]. [onValueChange] gets the digits
 * (at most four); the number keypad opens. When the field loses focus or Done is pressed, the
 * digits are rewritten with [normalize] (e.g. seconds past 59 carried into minutes), not while
 * typing, so a digit typed next isn't shifted into an already-converted value.
 */
@Composable
fun ClockField(
    digits: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: Boolean = false,
    textStyle: TextStyle = Shashinki.type.xl,
    onDone: (() -> Unit)? = null,
    normalize: (String) -> String = { it },
) {
    var wasFocused by remember { mutableStateOf(false) }
    val tidy = { normalize(digits).let { if (it != digits) onValueChange(it) } }
    BigField(
        digits,
        { onValueChange(it.filter { ch -> ch in '0'..'9' }.take(4)) },
        modifier.onFocusChanged { f ->
            if (wasFocused && !f.isFocused) tidy()
            wasFocused = f.isFocused
        },
        error = error,
        keyboardType = KeyboardType.NumberPassword,
        textStyle = textStyle,
        onDone = onDone?.let { done -> { tidy(); done() } },
        visualTransformation = ClockMask,
    )
}

/** A single-line text field, left-aligned on the background colour, as for a preset name. */
@Composable
fun TextInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: Boolean = false,
    maxLength: Int = Int.MAX_VALUE,
    onDone: (() -> Unit)? = null,
) {
    val c = Shashinki.colors
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    BasicTextField(
        value = value,
        onValueChange = { onValueChange(it.take(maxLength)) },
        singleLine = true,
        interactionSource = source,
        textStyle = Shashinki.type.md.copy(color = c.fg),
        cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = Hit)
                    .background(c.bg, SquareShape)
                    .border(
                        if (focused || error) 2.dp else 1.dp,
                        if (focused || error) c.accent else c.ruleStrong,
                        SquareShape,
                    )
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) { inner() }
        },
    )
}

/** A square checkbox with a title and an optional muted description. */
@Composable
fun CheckRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
) {
    val c = Shashinki.colors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Hit)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier
                .size(20.dp)
                .background(if (checked) c.fg else Color.Transparent, SquareShape)
                .border(1.dp, if (checked) c.fg else c.ruleStrong, SquareShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Box(Modifier.size(8.dp).background(c.bg))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = Shashinki.type.md)
            if (description != null) Text(description, style = Shashinki.type.xs, color = c.muted)
        }
    }
}

/** The design's toast: inverted, square, above the tab bar. Fed by a [SnackbarHostState]. */
@Composable
fun Toast(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .background(Shashinki.colors.fg)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                data.visuals.message,
                style = Shashinki.type.sm,
                color = Shashinki.colors.bg,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            data.visuals.actionLabel?.let { label ->
                Text(
                    label.uppercase(),
                    style = Shashinki.type.sm.copy(textDecoration = TextDecoration.Underline),
                    color = Shashinki.colors.bg,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clickable(role = Role.Button) { data.performAction() }
                        .wrapContentHeight(Alignment.CenterVertically)
                        .padding(horizontal = 8.dp)
                        .testTag("toast-action"),
                )
            }
        }
    }
}

/**
 * A modal sheet: slides up from the bottom on portrait phones, in from the right on wide landscape
 * windows. It runs in its own window so it can be opened from any composable. [content] gets a
 * `close` function that plays the exit animation and then calls [onDismiss].
 */
@Composable
fun Sheet(
    onDismiss: () -> Unit,
    title: String? = null,
    closeLabel: String? = null,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    val c = Shashinki.colors
    // Starts hidden and animates in once; close() animates out.
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    val close = { visible.targetState = false }
    LaunchedEffect(visible.isIdle, visible.currentState) {
        if (visible.isIdle && !visible.currentState && !visible.targetState) onDismiss()
    }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // The sheet draws its own scrim.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = maxWidth >= SIDE_SHEET_MIN_WIDTH && maxWidth > maxHeight
            AnimatedVisibility(visible, enter = fadeIn(tween(240)), exit = fadeOut(tween(160))) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.6f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = close),
                )
            }
            AnimatedVisibility(
                visible,
                modifier = Modifier.align(if (side) Alignment.CenterEnd else Alignment.BottomCenter),
                enter = if (side) slideInHorizontally(tween(240)) { it } else slideInVertically(tween(240)) { it },
                exit = if (side) slideOutHorizontally(tween(160)) { it } else slideOutVertically(tween(160)) { it },
            ) {
                val panel = if (side) {
                    Modifier.width(376.dp).fillMaxHeight()
                } else {
                    Modifier.fillMaxWidth().heightIn(max = this@BoxWithConstraints.maxHeight * 0.72f)
                }
                Column(
                    panel
                        .background(c.surface)
                        .then(if (side) Modifier.border(1.dp, c.ruleStrong) else Modifier.topRule(c.ruleStrong))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(if (side) WindowInsetsSides.Vertical + WindowInsetsSides.End else WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(horizontal = if (side) 24.dp else 16.dp, vertical = 16.dp),
                    verticalArrangement = if (side) Arrangement.Center else Arrangement.Top,
                ) {
                    if (title != null) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                title.uppercase(),
                                style = Shashinki.type.md.copy(letterSpacing = 0.1.em),
                                modifier = Modifier.weight(1f).semantics { heading() },
                            )
                            if (closeLabel != null) InstrumentButton(closeLabel, close, style = ButtonStyle.Ghost)
                        }
                    }
                    content(close)
                }
            }
        }
    }
}

private fun Modifier.topRule(color: Color) = drawBehind {
    drawRect(color, size = Size(size.width, 1.dp.toPx()))
}

private val SIDE_SHEET_MIN_WIDTH = 600.dp
