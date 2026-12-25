package dev.errnolink.tsuzuki.polish

import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Skips loading androidx.graphics.path's Android-only native library; API 34 and up reads paths through the platform. */
@Implements(className = "androidx.graphics.path.PathIteratorImpl", isInAndroidSdk = false)
class ShadowPathIterator {
    companion object {
        @JvmStatic
        @Implementation
        @Suppress("ktlint:standard:function-naming", "FunctionName")
        fun __staticInitializer__() = Unit
    }
}
