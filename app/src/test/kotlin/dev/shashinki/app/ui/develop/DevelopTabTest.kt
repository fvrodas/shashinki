package dev.shashinki.app.ui.develop

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.shashinki.app.data.develop.CardPhoto
import dev.shashinki.app.data.develop.LibraryState
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.nikon.CardException
import dev.shashinki.ptp.nikon.ObjectKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class DevelopTabTest {
    @get:Rule
    val rule = createComposeRule()

    private val jpeg = CardPhoto(0x1001, "DSC_0001.JPG", "20260101T120500", 3008, 2000, 3_000_000, ObjectKind.JPEG)
    private val pair = CardPhoto(0x1002, "DSC_0002.JPG", "20260101T121000", 3008, 2000, 3_000_000, ObjectKind.JPEG, rawSibling = true)
    private val raw = CardPhoto(0x1003, "DSC_0003.NEF", "20260101T121500", 3008, 2000, 5_000_000, ObjectKind.RAW)

    private val selected = mutableListOf<CardPhoto>()
    private var cancelled = 0
    private var refreshed = 0
    private var backs = 0

    private fun show(state: DevelopUiState, wide: Boolean = false) = rule.setContent {
        ShashinkiTheme {
            DevelopTab(
                state = state,
                wide = wide,
                onSelect = { selected += it },
                onCancelDownload = { cancelled++ },
                onBack = { backs++ },
                onRefresh = { refreshed++ },
                thumbnail = { null },
                contentPadding = PaddingValues(),
            )
        }
    }

    @Test
    fun `the grid shows photos with badges and passes taps on`() {
        show(DevelopUiState(LibraryState.Ready(listOf(raw, pair, jpeg))))
        rule.onNodeWithText("3 PHOTOS").assertIsDisplayed()
        rule.onNodeWithText("RAW").assertIsDisplayed()
        rule.onNodeWithText("NEF+JPG").assertIsDisplayed()
        rule.onNodeWithTag("photo-DSC_0001.JPG").performClick()
        rule.onNodeWithTag("photo-DSC_0003.NEF").performClick()
        assertEquals(listOf(jpeg, raw), selected)
        rule.onNodeWithTag("develop-refresh").performClick()
        assertEquals(1, refreshed)
    }

    @Test
    fun `empty, no-card, unsupported and failed states`() {
        val states = listOf(
            LibraryState.Ready(emptyList()) to "No photos on the card",
            LibraryState.NoCard to "No memory card in the camera",
            LibraryState.Unsupported to "This camera can't send pictures to the phone",
            LibraryState.Failed(CardException.ObjectGone(1)) to "That photo is no longer on the card",
            LibraryState.Loading to "Reading the card…",
        )
        var current by androidx.compose.runtime.mutableStateOf<LibraryState>(states.first().first)
        rule.setContent { ShashinkiTheme { DevelopTab(DevelopUiState(current), false, {}, {}, {}, {}, { null }, PaddingValues()) } }
        for ((state, text) in states) {
            current = state
            rule.onNodeWithText(text).assertIsDisplayed()
        }
    }

    @Test
    fun `the paused note shows during an interval run`() {
        show(DevelopUiState(LibraryState.Ready(listOf(jpeg)), paused = true))
        rule.onNodeWithTag("develop-paused").assertIsDisplayed()
    }

    @Test
    fun `a download shows progress and can be cancelled`() {
        show(DevelopUiState(LibraryState.Ready(listOf(jpeg)), downloading = DownloadUi(jpeg, 0.42f)))
        rule.onNodeWithText("42%").assertIsDisplayed()
        rule.onNodeWithTag("develop-cancel").performClick()
        assertEquals(1, cancelled)
    }

    @Test
    fun `a selected photo replaces the grid on phones and sits beside it on wide windows`() {
        val open = DevelopUiState(LibraryState.Ready(listOf(jpeg)), step = DevelopStep.PICKER, photo = jpeg)
        var wide by androidx.compose.runtime.mutableStateOf(false)
        rule.setContent { ShashinkiTheme { DevelopTab(open, wide, {}, {}, { backs++ }, {}, { null }, PaddingValues()) } }
        rule.onNodeWithTag("develop-photo").assertIsDisplayed()
        rule.onNodeWithTag("develop-library").assertDoesNotExist()
        rule.onNodeWithTag("develop-back").performClick()
        assertEquals(1, backs)
        wide = true
        rule.onNodeWithTag("develop-photo").assertIsDisplayed()
        rule.onNodeWithTag("develop-library").assertIsDisplayed()
    }
}
