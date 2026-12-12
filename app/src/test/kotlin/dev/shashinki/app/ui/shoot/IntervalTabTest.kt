package dev.shashinki.app.ui.shoot

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.shashinki.app.R
import dev.shashinki.app.data.IntervalProgress
import dev.shashinki.app.data.PlanFields
import dev.shashinki.app.data.ShotLog
import dev.shashinki.app.data.ShotStatus
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.nikon.CaptureException
import dev.shashinki.ptp.nikon.IntervalPlan
import dev.shashinki.ptp.nikon.IntervalSummary
import dev.shashinki.ptp.nikon.PlanProblem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(qualifiers = "w411dp-h891dp")
class IntervalTabTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val calls = mutableListOf<String>()
    private val plan = IntervalPlan(every = 10.seconds, count = 5, delay = 5.seconds)

    private fun show(state: IntervalUiState) = rule.setContent {
        // The shell scrolls the tab.
        ShashinkiTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                IntervalTab(
                    state,
                    wide = false,
                    onEvery = { calls += "every $it" },
                    onCount = { calls += "count $it" },
                    onDelay = { calls += "delay $it" },
                    onStart = { calls += "start" },
                    onStop = { calls += "stop" },
                    onNew = { calls += "new" },
                    goTo = { calls += "go $it" },
                )
            }
        }
    }

    @Test
    fun validPlanShowsTheTotalAndStarts() {
        show(IntervalUiState(PlanFields("10", "5", "5"), plan))
        rule.onNodeWithText("0:45").assertExists()
        // Only digits reach the plan; the field shows them as MM:SS.
        rule.onNodeWithTag("field-every").performTextReplacement("1:30x")
        rule.onNodeWithContentDescription(context.getString(R.string.interval_more)).performClick()
        rule.onNodeWithTag("interval-start").performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf("every 130", "count 6", "start"), calls)
    }

    @Test
    fun problemsAreExplainedAndBlockStarting() {
        show(IntervalUiState(PlanFields("2", "5", "0"), plan, PlanInputProblem.Plan(PlanProblem.IntervalTooShort(2.5.seconds))))
        rule.onNodeWithText(context.getString(R.string.plan_too_short, "2.5")).assertExists()
        rule.onNodeWithTag("interval-start").assertIsNotEnabled()
    }

    @Test
    fun runningShowsProgressCountdownLogAndStop() {
        val progress = IntervalProgress(
            running = true, plan = plan, current = 3, taken = 1, failed = 1, late = 1, nextAtMs = 18_000,
            log = listOf(
                ShotLog(2, 10_000, ShotStatus.FAILED, late = true, error = CaptureException.OutOfFocus()),
                ShotLog(1, 5_000, ShotStatus.OK, late = false),
            ),
        )
        show(IntervalUiState(PlanFields("10", "5", "5"), plan, progress = progress, nowMs = 10_000))
        rule.onNodeWithTag("interval-current").assertTextEquals("002 / 005")
        rule.onNodeWithTag("interval-countdown").assertTextEquals("0:08")
        rule.onNodeWithText(context.getString(R.string.error_out_of_focus)).assertExists()
        rule.onNodeWithTag("field-every").assertDoesNotExist()
        // Stopping asks first.
        rule.onNodeWithTag("interval-stop").performScrollTo().performClick()
        assertEquals(emptyList<String>(), calls)
        rule.onNodeWithTag("confirm-stop").performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun finishedRunShowsTheSummary() {
        val summary = IntervalSummary(taken = 4, failed = 1, error = CaptureException.StoreFull())
        show(IntervalUiState(PlanFields(), plan, progress = IntervalProgress(plan = plan, summary = summary)))
        rule.onNodeWithTag("interval-summary").assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.error_store_full)).assertExists()
        rule.onNodeWithTag("interval-new").performScrollTo().performClick()
        assertEquals(listOf("new"), calls)
    }

    @Test
    fun aDismissedSummaryShowsThePlanAgain() {
        val summary = IntervalSummary(taken = 5)
        show(IntervalUiState(PlanFields(), plan, progress = IntervalProgress(plan = plan, summary = summary), summaryDismissed = true))
        rule.onNodeWithTag("interval-summary").assertDoesNotExist()
        rule.onNodeWithTag("field-every").assertExists()
    }

    @Test
    fun timeFieldsShowTheMask() {
        show(IntervalUiState(PlanFields("1500", "5", "30"), plan))
        rule.onNodeWithTag("field-every").assertTextEquals("15:00")
        rule.onNodeWithTag("field-delay").assertTextEquals("00:30")
    }

    @Test
    fun leavingATimeFieldCarriesSecondsIntoMinutes() {
        show(IntervalUiState(PlanFields("1580", "5", "0"), plan))
        rule.onNodeWithTag("field-every").assertTextEquals("15:80") // as typed, until the field is left
        rule.onNodeWithTag("field-every").performClick()
        rule.onNodeWithTag("field-count").performClick()
        assertEquals(listOf("every 1620"), calls)
    }
}
