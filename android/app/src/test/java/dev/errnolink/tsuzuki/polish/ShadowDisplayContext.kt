package dev.errnolink.tsuzuki.polish

import android.hardware.display.DisplayManager
import android.view.Display
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContextImpl

/** On a device a configuration context keeps its activity's display; Robolectric's loses it. */
@Implements(className = "android.app.ContextImpl")
class ShadowDisplayContext : ShadowContextImpl() {
    @Implementation
    fun getDisplay(): Display =
        RuntimeEnvironment.getApplication().getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
}
