package dev.shashinki.app.ui.shoot

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
class IntervalCardTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val calls = mutableListOf<String>()
    private val plan = IntervalPlan(every = 10.seconds, count = 5, delay = 5.seconds)

    private fun show(state: IntervalUiState) = rule.setContent {
        ShashinkiTheme(dynamicColor = false) {
            IntervalCard(
                state,
                onEvery = { calls += "every $it" },
                onCount = { calls += "count $it" },
                onDelay = { calls += "delay $it" },
                onStart = { calls += "start" },
                onStop = { calls += "stop" },
            )
        }
    }

    @Test
    fun validPlanShowsTheTotalAndStarts() {
        show(IntervalUiState(PlanFields("10", "5", "5"), plan))
        rule.onNodeWithText(context.getString(R.string.interval_total, "0:45")).assertIsDisplayed()
        rule.onNodeWithTag("field-every").performTextReplacement("1:30")
        rule.onNodeWithTag("interval-start").assertIsEnabled().performClick()
        assertEquals(listOf("every 1:30", "start"), calls)
    }

    @Test
    fun problemsAreExplainedAndBlockStarting() {
        show(IntervalUiState(PlanFields("2", "5", "0"), plan, PlanInputProblem.Plan(PlanProblem.IntervalTooShort(2.5.seconds))))
        rule.onNodeWithText(context.getString(R.string.plan_too_short, "2.5")).assertIsDisplayed()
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
        rule.onNodeWithTag("interval-current").assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.notif_shot_of, 3, 5)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.interval_next_in, "0:08")).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.error_out_of_focus)).assertIsDisplayed()
        rule.onNodeWithTag("field-every").assertIsNotEnabled()
        rule.onNodeWithTag("interval-stop").performClick()
        assertEquals(listOf("stop"), calls)
    }

    @Test
    fun finishedRunShowsTheSummary() {
        val summary = IntervalSummary(taken = 4, failed = 1, error = CaptureException.StoreFull())
        show(IntervalUiState(PlanFields(), plan, progress = IntervalProgress(plan = plan, summary = summary)))
        rule.onNodeWithTag("interval-summary").assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.error_store_full), substring = true).assertIsDisplayed()
    }
}
