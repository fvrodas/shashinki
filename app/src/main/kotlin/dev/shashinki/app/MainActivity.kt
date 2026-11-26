package dev.shashinki.app

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.ui.AppRoot
import dev.shashinki.app.ui.theme.ShashinkiTheme
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var repository: CameraRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        // The UI is always dark: light system-bar icons on a transparent bar.
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) repository.refreshDevices()
        setContent {
            ShashinkiTheme {
                AppRoot()
            }
        }
    }

    // singleTop: plugging the camera in while the app is open lands here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) repository.refreshDevices()
    }
}
