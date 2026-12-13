package dev.shashinki.app.ui.shoot

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.shashinki.app.data.DevelopMethod
import dev.shashinki.app.data.Settings
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
}
