package dev.shashinki.app.ui.shoot

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.shashinki.app.data.Settings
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
            ShashinkiTheme(dynamicColor = false) {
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
}
