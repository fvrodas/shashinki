package dev.shashinki.app.ui.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectViewModel @Inject constructor(private val repository: CameraRepository) : ViewModel() {
    val state: StateFlow<CameraState> = repository.state

    fun connect() {
        viewModelScope.launch { repository.connectAttached() }
    }

    fun retry() {
        viewModelScope.launch { repository.retry() }
    }

    fun startDemo() {
        viewModelScope.launch { repository.connectDemo() }
    }
}
