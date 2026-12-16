package dev.shashinki.app.ui.shoot

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.shashinki.app.R
import dev.shashinki.app.data.CameraInfo
import dev.shashinki.app.data.JournalEntry
import dev.shashinki.app.data.ShotSource
import dev.shashinki.app.data.ShotStatus
import dev.shashinki.ptp.nikon.CaptureException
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
@org.robolectric.annotation.Config(qualifiers = "w411dp-h891dp")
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
        ShashinkiTheme {
            val tab = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(ShootTab.CONTROL) }
            ShootScreen(
                tab = tab.value,
                onTab = { tab.value = it },
                state = state,
                snackbar = SnackbarHostState(),
                onStep = { k, d -> calls += "step $k $d" },
                onSelect = { k, v -> calls += "select $k $v" },
                onCapture = { calls += "capture" },
                onRefresh = { calls += "refresh" },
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
    fun phoneShowsTheTabBar() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("tabbar").assertExists()
        rule.onNodeWithTag("rail").assertDoesNotExist()
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeShowsTheRailAndTheShutterBesideTheRows() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("rail").assertExists()
        rule.onNodeWithTag("shutter").assertIsDisplayed()
        rule.onNodeWithTag("value-ISO").assertIsDisplayed()
    }

    @Test
    fun untestedModelIsLabelled() {
        show(ShootUiState(info.copy(model = "D2X", verified = false), exposure()))
        rule.onNodeWithText(context.getString(R.string.untested_model), ignoreCase = true).assertIsDisplayed()
    }

    @Test
    fun logTabListsTheJournalAndLeadsBackToControl() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("tab-LOG").performClick()
        rule.onNodeWithText(context.getString(R.string.log_empty_title)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.log_take_photo), ignoreCase = true).performClick()
        rule.onNodeWithTag("shutter").assertExists()
    }

    @Test
    fun journalEntriesAreShownNewestFirst() {
        val entries = listOf(
            JournalEntry(2, ShotSource.INTERVAL, 7, 0, "f/8", ShotStatus.FAILED, CaptureException.OutOfFocus()),
            JournalEntry(1, ShotSource.SINGLE, 0, 0, "f/8", ShotStatus.OK),
        )
        show(ShootUiState(info, exposure(), journal = entries))
        rule.onNodeWithTag("tab-LOG").performClick()
        rule.onNodeWithText(context.getString(R.string.error_out_of_focus)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.tag_interval, 7), ignoreCase = true).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.shot_ok)).assertIsDisplayed()
    }

    @Test
    fun theLcdIsHiddenOnTheDarkRoomTab() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("lcd").assertExists()
        rule.onNodeWithTag("tab-DEVELOP").performClick()
        rule.onNodeWithTag("lcd").assertDoesNotExist()
        rule.onNodeWithTag("settings").assertIsDisplayed()
        rule.onNodeWithTag("tab-CONTROL").performClick()
        rule.onNodeWithTag("lcd").assertExists()
    }

    @Test
    fun theHeaderHasSettingsButNoDisconnect() {
        show(ShootUiState(info, exposure()))
        rule.onNodeWithTag("settings").assertIsDisplayed()
        rule.onNodeWithTag("eject").assertDoesNotExist()
        rule.onNodeWithText(context.getString(R.string.tab_develop).uppercase()).assertIsDisplayed()
    }

    @Test
    fun lcdShowsTheCameraAndTogglesTheBacklight() {
        show(ShootUiState(info = info, exposure = exposure(), framesLeft = 412, intervalRunning = true, intervalDone = 3, intervalCount = 10))
        rule.onNodeWithTag("lcd-shutter", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("250", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("412", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("INT 003/010", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("lcd").assertIsOff().performClick().assertIsOn()
    }

    @Test
    fun lcdReadoutFollowsTheCamera() {
        val r = lcdReadout(ShootUiState(info = info, exposure = exposure { shutter = 300000 }, pending = mapOf(Kind.ISO to 400L), framesLeft = 12_345))
        assertEquals("30\"", r.shutter)
        assertEquals("8", r.aperture)
        assertEquals("400", r.iso) // the pending value, as on the controls
        assertEquals("M", r.mode)
        assertEquals(setOf(Kind.ISO), r.writing)
        assertEquals("12K", r.frames)
        assertEquals("--", lcdReadout(ShootUiState()).frames)
    }

    @Test
    fun anAmbiguousShutterReadingShowsBothSpeeds() {
        // The D70 reports 1 at 1/8000 and at 1/6400; a write of 1 sets 1/6400.
        val r = lcdReadout(ShootUiState(info = info, exposure = exposure { shutter = 1 }))
        assertEquals("8000|6400", r.shutter)
        assertEquals("1/8000 or 1/6400", r.shutterSpoken)
        val writing = lcdReadout(ShootUiState(info = info, exposure = exposure { shutter = 40 }, pending = mapOf(Kind.SHUTTER to 1L)))
        assertEquals("6400", writing.shutter)
    }
}
