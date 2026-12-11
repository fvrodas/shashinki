package dev.shashinki.app.ui.connect

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.shashinki.app.R
import dev.shashinki.app.data.AttachedCamera
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.android.ConnectException
import dev.shashinki.ptp.android.UsbMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class ConnectScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val d70 = AttachedCamera("k", "D70", UsbMode.PTP, verified = true)
    private val calls = mutableListOf<String>()

    private fun show(state: CameraState) = rule.setContent {
        ShashinkiTheme {
            ConnectScreen(state, onConnect = { calls += "connect" }, onRetry = { calls += "retry" }, onDemo = { calls += "demo" })
        }
    }

    @Test
    fun noCameraShowsThePlugInHintAndDemo() {
        show(CameraState.NoCamera)
        rule.onNodeWithText(context.getString(R.string.connect_plug_in_title)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.connect_demo), ignoreCase = true).performScrollTo().performClick()
        assertEquals(listOf("demo"), calls)
    }

    @Test
    fun permissionButtonConnects() {
        show(CameraState.NeedsPermission(d70, denied = true))
        rule.onNodeWithText(context.getString(R.string.connect_permission_title, "D70")).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.connect_permission_denied)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.connect_permission_button), ignoreCase = true).performScrollTo().performClick()
        assertEquals(listOf("connect"), calls)
    }

    @Test
    fun massStorageExplainsTheSetting() {
        show(CameraState.MassStorage(d70.copy(mode = UsbMode.MASS_STORAGE)))
        rule.onNodeWithText(context.getString(R.string.connect_mass_storage_body)).assertIsDisplayed()
    }

    @Test
    fun failureShowsTheMappedMessageAndRetries() {
        show(CameraState.Failed(ConnectException.ClaimFailed(), d70))
        rule.onNodeWithText(context.getString(R.string.error_claim_failed)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.retry), ignoreCase = true).performScrollTo().performClick()
        assertEquals(listOf("retry"), calls)
    }

    @Test
    fun connectingHidesTheDemoButton() {
        show(CameraState.Connecting("D70"))
        rule.onNodeWithText(context.getString(R.string.connect_connecting, "D70")).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.connect_demo), ignoreCase = true).assertDoesNotExist()
    }
}
