package dev.shashinki.app.ui.shoot

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.shashinki.app.R
import dev.shashinki.app.data.CameraInfo
import dev.shashinki.app.data.testCameraConfig
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.nikon.CaptureMethod
import dev.shashinki.ptp.nikon.CompletionMethod
import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.NikonCamera
import dev.shashinki.ptp.nikon.fake.FakeCamera
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class ShootScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val info = CameraInfo("D70", verified = true, demo = false, CaptureMethod.INITIATE_CAPTURE, CompletionMethod.INTERRUPT)
    private val calls = mutableListOf<String>()

    /** A real exposure snapshot, read from the emulated camera. */
    private fun exposure(setup: FakeCamera.() -> Unit = {}): Exposure = runBlocking {
        val fake = FakeCamera().apply(setup)
        val cam = NikonCamera.open(fake, fake.pid, testCameraConfig)
        try {
            cam.readExposure()
        } finally {
            cam.close()
        }
    }

    private fun show(state: ShootUiState) = rule.setContent {
        ShashinkiTheme(dynamicColor = false) {
            ShootScreen(
                state = state,
                snackbar = SnackbarHostState(),
                onStep = { k, d -> calls += "step $k $d" },
                onSelect = { k, v -> calls += "select $k $v" },
                onCapture = { calls += "capture" },
                onRefresh = { calls += "refresh" },
                onDisconnect = { calls += "disconnect" },
            )
        }
    }

    @Test
    fun valuesAreShownAndStepped() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("value-APERTURE").assertTextEquals("f/8")
        rule.onNodeWithTag("value-SHUTTER").assertTextEquals("1/250")
        rule.onNodeWithTag("value-ISO").assertTextEquals("ISO 200")
        rule.onNodeWithTag("minus-ISO").assertIsNotEnabled() // ISO 200 is the lowest
        rule.onNodeWithTag("plus-SHUTTER").performClick()
        assertEquals(listOf("step Shutter 1"), calls)
    }

    @Test
    fun pendingValuesAreShownBeforeTheyApply() {
        show(ShootUiState(info, exposure(), pending = mapOf(Kind.ISO to 400L)))
        rule.onNodeWithTag("value-ISO").assertTextEquals("ISO 400")
    }

    @Test
    fun modeDialLocksDisableRowsAndExplainWhy() {
        show(ShootUiState(info, exposure { mode = ExposureMode.APERTURE }))
        rule.onNodeWithTag("plus-SHUTTER").assertIsNotEnabled()
        rule.onNodeWithTag("plus-APERTURE").assertIsEnabled()
        val reason = context.getString(R.string.lock_mode_dial, "A", context.getString(R.string.lock_use_s_m))
        rule.onNodeWithText(reason).assertIsDisplayed()
    }

    @Test
    fun pickerSelectsAValue() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("value-APERTURE").performClick()
        rule.onNodeWithText("f/5.6").performClick()
        assertEquals(listOf("select Aperture 560"), calls)
    }

    @Test
    fun apertureHintIsShown() {
        show(ShootUiState(info, exposure(), apertureHint = true))
        rule.onNodeWithText(context.getString(R.string.aperture_ring_hint)).assertIsDisplayed()
    }

    @Test
    fun shutterButtonCapturesAndIsDisabledWhileBusy() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("shutter").performClick()
        assertEquals(listOf("capture"), calls)
    }

    @Test
    fun busyShutterIsDisabled() {
        show(ShootUiState(info, exposure(), capturing = true))
        rule.onNodeWithTag("shutter").assertIsNotEnabled()
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w411dp-h891dp")
    fun phoneShowsOnePane() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("one-pane").assertExists()
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeShowsTwoPanes() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("two-pane").assertExists()
        rule.onNodeWithTag("shutter").assertIsDisplayed()
    }

    @Test
    fun untestedModelIsLabelled() {
        show(ShootUiState(info.copy(model = "D2X", verified = false), exposure()))
        rule.onNodeWithText(context.getString(R.string.untested_model)).assertIsDisplayed()
    }
}
