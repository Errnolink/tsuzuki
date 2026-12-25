package dev.errnolink.tsuzuki.reader.engine.decode

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.transformations
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The page on screen and the page fetched ahead are two requests for one picture. The memory cache joins them only
 * once the first has been decoded, so a page turned to while it was being fetched was read and decoded twice. Here
 * the second request waits for the first and then finds the picture in the memory cache. When the first is cancelled
 * or fails, the second goes on by itself.
 */
class OneDecodePerPage : Interceptor {
    private class Turn {
        val mutex = Mutex()
        var requests = 0
    }

    private val turns = HashMap<Any, Turn>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val page = request.data as? ReaderPage ?: return chain.proceed()
        // Only requests that the memory cache gives the same picture.
        val picture = listOf(page, chain.size, request.memoryCacheKeyExtras, request.transformations.map { it.cacheKey })
        val turn = synchronized(turns) { turns.getOrPut(picture, ::Turn).apply { requests++ } }
        try {
            return turn.mutex.withLock { chain.proceed() }
        } finally {
            synchronized(turns) { if (--turn.requests == 0) turns.remove(picture) }
        }
    }
}
