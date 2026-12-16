package dev.shashinki.app.ui.shoot

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.shashinki.app.data.DevelopMethod
import dev.shashinki.app.data.Settings
import dev.shashinki.app.data.develop.DateStamp
import dev.shashinki.app.data.develop.StampFormat
import dev.shashinki.app.data.develop.StampPosition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import dev.shashinki.app.ui.theme.ShashinkiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class SettingsDialogTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun switchesReflectAndChangeTheSettings() {
        val calls = mutableListOf<String>()
        rule.setContent {
            ShashinkiTheme {
                SettingsDialog(
                    Settings(keepScreenOn = true, vibrateOnShot = false),
                    onKeepScreenOn = { calls += "screen $it" },
                    onVibrate = { calls += "vibrate $it" },
                    onDismiss = {},
                )
            }
        }
        rule.onNodeWithTag("setting-screen").assertIsOn().performClick()
        rule.onNodeWithTag("setting-vibrate").assertIsOff().performClick()
        assertEquals(listOf("screen false", "vibrate true"), calls)
    }

    private fun showWith(running: Boolean, calls: MutableList<String>) = rule.setContent {
        ShashinkiTheme {
            SettingsDialog(
                Settings(), onKeepScreenOn = {}, onVibrate = {}, onDismiss = { calls += "dismiss" },
                onDisconnect = { calls += "disconnect" }, intervalRunning = running, intervalDone = 3, intervalCount = 10,
            )
        }
    }

    @Test
    fun disconnectAsksFirstWhileAnIntervalRuns() {
        val calls = mutableListOf<String>()
        showWith(running = true, calls)
        rule.onNodeWithTag("disconnect").performScrollTo().performClick()
        assertEquals(emptyList<String>(), calls)
        rule.onNodeWithTag("disconnect-confirm-body", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("confirm-disconnect").performClick()
        assertEquals(listOf("disconnect", "dismiss"), calls)
    }

    @Test
    fun disconnectIsImmediateWhenIdle() {
        val calls = mutableListOf<String>()
        showWith(running = false, calls)
        rule.onNodeWithTag("disconnect").performScrollTo().performClick()
        assertEquals(listOf("disconnect", "dismiss"), calls)
    }

    @Test
    fun openingShotsInTheDarkRoomIsChosenFromThreeOptions() {
        val chosen = mutableListOf<dev.shashinki.app.data.OpenAfterShot>()
        rule.setContent {
            ShashinkiTheme {
                SettingsDialog(Settings(), onKeepScreenOn = {}, onVibrate = {}, onDismiss = {}, onOpenAfterShot = { chosen += it })
            }
        }
        rule.onNodeWithTag("setting-open-after-shot-OFF").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("setting-open-after-shot-APP").assertIsNotSelected().performClick()
        rule.onNodeWithTag("setting-open-after-shot-APP_AND_CAMERA").performClick()
        assertEquals(listOf(dev.shashinki.app.data.OpenAfterShot.APP, dev.shashinki.app.data.OpenAfterShot.APP_AND_CAMERA), chosen)
    }

    @Test
    fun theDevelopMethodIsChosenFromTwoOptions() {
        val chosen = mutableListOf<DevelopMethod>()
        rule.setContent {
            ShashinkiTheme {
                SettingsDialog(Settings(), onKeepScreenOn = {}, onVibrate = {}, onDismiss = {}, onDevelopMethod = { chosen += it })
            }
        }
        rule.onNodeWithTag("setting-develop-PREVIEW").assertIsSelected()
        rule.onNodeWithTag("setting-develop-RAW").assertIsNotSelected().performClick()
        assertEquals(listOf(DevelopMethod.RAW), chosen)
    }

    @Test
    fun theDateStampShowsItsOptionsOnlyWhenOn() {
        val changes = mutableListOf<DateStamp>()
        var stamp by mutableStateOf(DateStamp())
        rule.setContent {
            ShashinkiTheme {
                SettingsDialog(Settings(dateStamp = stamp), onKeepScreenOn = {}, onVibrate = {}, onDismiss = {}, onDateStamp = { changes += it; stamp = it })
            }
        }
        rule.onNodeWithTag("setting-stamp-TOP_LEFT").assertDoesNotExist()
        rule.onNodeWithTag("setting-date-stamp").performScrollTo().assertIsOff().performClick()
        rule.onNodeWithTag("setting-stamp-BOTTOM_RIGHT").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("setting-stamp-TOP_LEFT").performScrollTo().assertIsNotSelected().performClick()
        rule.onNodeWithTag("setting-stamp-YMD_TIME").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("setting-stamp-DMY_TIME").performScrollTo().performClick()
        assertEquals(
            listOf(
                DateStamp(enabled = true),
                DateStamp(enabled = true, position = StampPosition.TOP_LEFT),
                DateStamp(enabled = true, position = StampPosition.TOP_LEFT, format = StampFormat.DMY_TIME),
            ),
            changes,
        )
        rule.onNodeWithTag("setting-stamp-DMY_TIME").assertIsSelected()
    }
}
