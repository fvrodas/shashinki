package dev.shashinki.app.ui.shoot

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.shashinki.app.data.BuiltInPresets
import dev.shashinki.app.data.Preset
import dev.shashinki.app.data.PresetExposure
import dev.shashinki.app.data.PresetInterval
import dev.shashinki.app.data.Resolution
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.nikon.Kind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
class PresetsSheetTest {
    @get:Rule
    val rule = createComposeRule()

    private val mine = Preset("u1", "Orion", PresetExposure("f/2.8", "10\"", "ISO 1600"), PresetInterval(12.seconds, 100))
    private val day = BuiltInPresets.all.first { it.id == "b-day" }

    private fun state(runActive: Boolean = false) = PresetsUiState(
        saved = listOf(PresetRow(mine, Resolution.Unsupported(Kind.APERTURE, "f/2.8"), current = false)),
        builtIn = listOf(PresetRow(day, Resolution.Ready(emptyMap()), current = true)),
        runActive = runActive,
        exposureLine = "f/8 · 1/250 · ISO 200",
        interval = PresetInterval(5.seconds, 10),
    )

    private val calls = mutableListOf<String>()
    private var saveResult: SaveProblem? = null

    private fun show(s: PresetsUiState) = rule.setContent {
        ShashinkiTheme {
            PresetsSheet(
                state = s,
                onApply = { calls += "apply $it" },
                onSave = { name, e, i ->
                    calls += "save $name $e $i"
                    saveResult
                },
                onDelete = { calls += "delete $it" },
                onDismiss = {},
            )
        }
    }

    @Test
    fun rowsShowCurrentAndWhyTheyCantApply() {
        show(state())
        rule.onNodeWithTag("preset-current-b-day", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("preset-reason-u1", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("preset-apply-u1").assertIsNotEnabled()
        rule.onNodeWithTag("preset-apply-b-day").performScrollTo().performClick()
        assertEquals(listOf("apply b-day"), calls)
    }

    @Test
    fun applyIsBlockedDuringARun() {
        show(state(runActive = true))
        rule.onNodeWithTag("presets-run-lock", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("preset-apply-b-day").assertIsNotEnabled()
    }

    @Test
    fun saveFormShowsErrorsAndSaves() {
        show(state())
        rule.onNodeWithTag("preset-save-open").performScrollTo().performClick()
        saveResult = SaveProblem.NameMissing
        rule.onNodeWithTag("preset-save").performScrollTo().performClick()
        rule.onNodeWithTag("preset-name-error", useUnmergedTree = true).assertExists()

        saveResult = null
        rule.onNodeWithTag("preset-name").performTextInput("Moon")
        rule.onNodeWithTag("preset-include-interval").performScrollTo().performClick()
        rule.onNodeWithTag("preset-save").performScrollTo().performClick()
        assertEquals(listOf("save  true true", "save Moon true false"), calls)
        rule.onNodeWithTag("preset-save-open").assertExists() // the form closed
    }

    @Test
    fun deleteAsksFirst() {
        show(state())
        rule.onNodeWithTag("preset-delete-u1").performScrollTo().performClick()
        rule.onNodeWithText("Delete \"Orion\"? This can't be undone.").assertExists()
        rule.onNodeWithTag("preset-confirm-delete").performScrollTo().performClick()
        assertEquals(listOf("delete u1"), calls)
    }
}
