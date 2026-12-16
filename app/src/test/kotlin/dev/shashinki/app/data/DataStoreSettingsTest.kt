package dev.shashinki.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class DataStoreSettingsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun settingsAreSavedAndReadBack() = runBlocking<Unit> {
        val store = DataStoreSettings(ApplicationProvider.getApplicationContext<Context>(), scope)
        store.setVibrateOnShot(true)
        store.setKeepScreenOn(false)
        store.saveLastPlan(PlanFields("130", "120", "5"))
        val s = withTimeout(5_000) { store.settings.first { it.vibrateOnShot && !it.keepScreenOn && it.lastPlan.count == "120" } }
        assertEquals(PlanFields("130", "120", "5"), s.lastPlan)
        assertEquals(DevelopMethod.PREVIEW, s.developMethod)
        store.setDevelopMethod(DevelopMethod.RAW)
        withTimeout(5_000) { store.settings.first { it.developMethod == DevelopMethod.RAW } }
        assertEquals(OpenAfterShot.OFF, s.openAfterShot)
        store.setOpenAfterShot(OpenAfterShot.APP_AND_CAMERA)
        withTimeout(5_000) { store.settings.first { it.openAfterShot == OpenAfterShot.APP_AND_CAMERA } }
    }
}
