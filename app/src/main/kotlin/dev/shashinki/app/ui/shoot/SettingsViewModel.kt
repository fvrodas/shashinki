package dev.shashinki.app.ui.shoot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.DevelopMethod
import dev.shashinki.app.data.OpenAfterShot
import dev.shashinki.app.data.Settings
import dev.shashinki.app.data.SettingsStore
import dev.shashinki.app.data.develop.DateStamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val store: SettingsStore,
    private val repository: CameraRepository,
) : ViewModel() {
    val settings: StateFlow<Settings> = store.settings

    private val _details = MutableStateFlow<String?>(null)

    /** The camera details report once loaded (see [CameraRepository.cameraDetails]). */
    val details: StateFlow<String?> = _details.asStateFlow()

    fun loadDetails() {
        viewModelScope.launch {
            _details.value = try {
                repository.cameraDetails()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Reading the camera failed: ${e.message}"
            }
        }
    }

    fun setKeepScreenOn(on: Boolean) {
        viewModelScope.launch { store.setKeepScreenOn(on) }
    }

    fun setVibrate(on: Boolean) {
        viewModelScope.launch { store.setVibrateOnShot(on) }
    }

    fun setDevelopMethod(method: DevelopMethod) {
        viewModelScope.launch { store.setDevelopMethod(method) }
    }

    fun setDateStamp(stamp: DateStamp) {
        viewModelScope.launch { store.setDateStamp(stamp) }
    }

    fun setOpenAfterShot(value: OpenAfterShot) {
        viewModelScope.launch { store.setOpenAfterShot(value) }
    }
}
