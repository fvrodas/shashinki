package dev.shashinki.app.ui.shoot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.shashinki.app.data.Settings
import dev.shashinki.app.data.SettingsStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(private val store: SettingsStore) : ViewModel() {
    val settings: StateFlow<Settings> = store.settings

    fun setKeepScreenOn(on: Boolean) {
        viewModelScope.launch { store.setKeepScreenOn(on) }
    }

    fun setVibrate(on: Boolean) {
        viewModelScope.launch { store.setVibrateOnShot(on) }
    }
}
