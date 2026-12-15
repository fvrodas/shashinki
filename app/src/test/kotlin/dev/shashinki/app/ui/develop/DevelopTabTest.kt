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
import dev.shashinki.app.data.develop.LutEntry
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.ImageBitmap
import dev.shashinki.app.ui.theme.ShashinkiTheme
import dev.shashinki.ptp.nikon.CardException
import dev.shashinki.ptp.nikon.ObjectKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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
    private val chosen = mutableListOf<LutEntry>()
    private val deleted = mutableListOf<LutEntry>()
    private var imports = 0
    private val actions = DevelopActions(
        onSelect = { selected += it },
        onCancelDownload = { cancelled++ },
        onBack = { backs++ },
        onRefresh = { refreshed++ },
        onChooseLut = { chosen += it },
        onImport = { imports++ },
        onDeleteLut = { deleted += it },
        onStrength = { strengths += it },
        onChangeLut = { changes++ },
        onExport = { exports++ },
    )
    private val strengths = mutableListOf<Float>()
    private var changes = 0
    private var exports = 0

    private fun show(state: DevelopUiState, wide: Boolean = false) = rule.setContent {
        ShashinkiTheme {
            DevelopTab(state = state, wide = wide, actions = actions, contentPadding = PaddingValues())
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
        rule.setContent { ShashinkiTheme { DevelopTab(DevelopUiState(current), false, DevelopActions(), PaddingValues()) } }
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
        rule.setContent { ShashinkiTheme { DevelopTab(open, wide, actions, PaddingValues()) } }
        rule.onNodeWithTag("develop-photo").assertIsDisplayed()
        rule.onNodeWithTag("develop-library").assertDoesNotExist()
        rule.onNodeWithTag("develop-back").performClick()
        assertEquals(1, backs)
        wide = true
        rule.onNodeWithTag("develop-photo").assertIsDisplayed()
        rule.onNodeWithTag("develop-library").assertIsDisplayed()
    }

    private val looks = listOf(
        LutEntry("film:golden_200", "Golden 200", builtIn = true, size = 33),
        LutEntry("film:silver_400", "Silver 400", builtIn = true, size = 33),
        LutEntry("mine", "Mine", builtIn = false, size = 17),
    )

    @Test
    fun `the picker offers the original, each look and an import tile`() {
        show(DevelopUiState(LibraryState.Ready(listOf(jpeg)), step = DevelopStep.PICKER, photo = jpeg, luts = looks))
        rule.onNodeWithTag("lut-original").performClick()
        rule.onNodeWithTag("lut-Silver 400").performClick()
        assertEquals(listOf(LutEntry.ORIGINAL, looks[1]), chosen)
        rule.onNodeWithTag("develop-photo").performScrollToNode(hasTestTag("lut-import"))
        rule.onNodeWithTag("lut-import").performClick()
        assertEquals(1, imports)
    }

    @Test
    fun `long-pressing an imported LUT asks before deleting it`() {
        show(DevelopUiState(LibraryState.Ready(listOf(jpeg)), step = DevelopStep.PICKER, photo = jpeg, luts = looks))
        // Built-ins have no delete.
        rule.onNodeWithTag("lut-Golden 200").performTouchInput { longClick() }
        rule.onNodeWithTag("confirm-lut-delete").assertDoesNotExist()
        rule.onNodeWithTag("develop-photo").performScrollToNode(hasTestTag("lut-Mine"))
        rule.onNodeWithTag("lut-Mine").performTouchInput { longClick() }
        rule.onNodeWithTag("confirm-lut-delete").performClick()
        assertEquals(listOf(looks[2]), deleted)
    }

    @Test
    fun `the editor shows the look and strength and reports slider moves`() {
        val image = ImageBitmap(30, 20)
        show(
            DevelopUiState(
                LibraryState.Ready(listOf(jpeg)), step = DevelopStep.EDITOR, photo = jpeg, luts = looks,
                lut = looks[1], strength = 0.7f, preview = image, graded = image,
            ),
        )
        rule.onNodeWithTag("editor-lut", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Silver 400").assertIsDisplayed()
        rule.onNodeWithText("70%").assertIsDisplayed()
        rule.onNodeWithTag("editor-graded").assertExists()
        rule.onNodeWithTag("editor-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
        assertEquals(listOf(0.25f), strengths)
        rule.onNodeWithText("25%").assertIsDisplayed()
        rule.onNodeWithTag("editor-change").performClick()
        assertEquals(1, changes)
    }

    @Test
    fun `placeholders show while details are read, and can't be opened`() {
        val pending = CardPhoto.pending(0x2001)
        show(DevelopUiState(LibraryState.Ready(listOf(pending, jpeg), pending = 1)))
        rule.onNodeWithTag("develop-reading").assertIsDisplayed()
        rule.onNodeWithText("READING 1 OF 2").assertIsDisplayed()
        rule.onNodeWithTag("pending-${0x2001}").performClick()
        assertEquals(emptyList(), selected)
    }

    @Test
    fun `raw sources get tabs that switch what the one slider adjusts`() {
        val image = ImageBitmap(30, 20)
        val raws = mutableListOf<dev.shashinki.develop.RawSettings>()
        var tab by androidx.compose.runtime.mutableStateOf(EditorTab.STRENGTH)
        rule.setContent {
            ShashinkiTheme {
                DevelopTab(
                    DevelopUiState(
                        LibraryState.Ready(listOf(raw)), step = DevelopStep.EDITOR, photo = raw, luts = looks, lut = looks[0],
                        preview = image, graded = image, raw = dev.shashinki.develop.RawSettings(), editorTab = tab,
                    ),
                    wide = false,
                    actions = DevelopActions(onRaw = { raws += it }, onEditorTab = { tab = it }),
                    contentPadding = PaddingValues(),
                )
            }
        }
        rule.onNodeWithTag("editor-tab-STRENGTH").assertIsSelected()
        rule.onNodeWithTag("editor-slider").assertExists()
        rule.onNodeWithTag("editor-tab-EXPOSURE").performClick().assertIsSelected()
        rule.onNodeWithTag("editor-slider").assertDoesNotExist()
        rule.onNodeWithTag("editor-exposure").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        assertEquals(1f, raws.last().exposure)
        rule.onNodeWithText("+1.0 EV").assertIsDisplayed()
        rule.onNodeWithTag("editor-reset").performClick()
        assertEquals(0f, raws.last().exposure)
        // JPEG sources have only Strength, so no tab row.
    }

    @Test
    fun `JPEG sources show no tab row`() {
        val image = ImageBitmap(30, 20)
        show(DevelopUiState(LibraryState.Ready(listOf(jpeg)), step = DevelopStep.EDITOR, photo = jpeg, luts = looks, lut = looks[0], preview = image, graded = image))
        rule.onNodeWithTag("editor-tab-STRENGTH").assertDoesNotExist()
        rule.onNodeWithTag("editor-slider").assertExists()
        rule.onNodeWithTag("editor-export").assertIsDisplayed()
    }

    @Test
    fun `Original on a JPEG shows the photo with no slider, and exports`() {
        val image = ImageBitmap(30, 20)
        show(DevelopUiState(LibraryState.Ready(listOf(jpeg)), step = DevelopStep.EDITOR, photo = jpeg, luts = looks, lut = LutEntry.ORIGINAL, preview = image))
        rule.onNodeWithTag("editor-preview").assertIsDisplayed()
        rule.onNodeWithText("Hold to compare", substring = true, ignoreCase = true).assertDoesNotExist()
        rule.onNodeWithTag("editor-slider").assertDoesNotExist()
        rule.onNodeWithTag("editor-original-hint").assertIsDisplayed()
        rule.onNodeWithText("Original").assertIsDisplayed()
        rule.onNodeWithTag("editor-export").performClick()
        assertEquals(1, exports)
    }

    @Test
    fun `Original on a raw source keeps the raw adjustments but not Strength`() {
        val image = ImageBitmap(30, 20)
        show(
            DevelopUiState(
                LibraryState.Ready(listOf(raw)), step = DevelopStep.EDITOR, photo = raw, luts = looks, lut = LutEntry.ORIGINAL,
                preview = image, raw = dev.shashinki.develop.RawSettings(),
            ),
        )
        rule.onNodeWithTag("editor-tab-STRENGTH").assertDoesNotExist()
        rule.onNodeWithTag("editor-tab-EXPOSURE").assertIsSelected()
        rule.onNodeWithTag("editor-exposure").assertExists()
    }
}
