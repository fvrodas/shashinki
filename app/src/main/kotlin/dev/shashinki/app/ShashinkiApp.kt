package dev.shashinki.app

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import dev.shashinki.app.data.develop.PhotoLibrary
import javax.inject.Inject

@HiltAndroidApp
class ShashinkiApp : Application() {
    @Inject
    lateinit var photoLibrary: dagger.Lazy<PhotoLibrary>

    /** Photo data lives only in memory (D44); give it back when the system asks. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        photoLibrary.get().onTrimMemory(level)
    }
}
