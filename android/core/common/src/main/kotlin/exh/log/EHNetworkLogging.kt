package exh.log

import com.elvishew.xlog.XLog
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor

fun OkHttpClient.Builder.maybeInjectEHLogger(): OkHttpClient.Builder {
    // KMK -->
    if (EHLogLevel.isExtremeLogging()) {
        // KMK <--
        val xlogBorder = XLog.tag("||EH-NETWORK-JSON").build()
        val xlogNoBorder = XLog.tag("||EH-NETWORK-JSON").disableBorder().build()
        val logger: HttpLoggingInterceptor.Logger = HttpLoggingInterceptor.Logger { message ->
            try {
                Json.decodeFromString<Any>(message)
                xlogBorder.json(message)
            } catch (ex: Exception) {
                xlogNoBorder.d(message)
            }
        }
        return addInterceptor(
            HttpLoggingInterceptor(logger).redactCookies().apply { level = HttpLoggingInterceptor.Level.BODY },
        )
    }
    return this
}

/** A login cookie is the account, so it never reaches a log, whatever the log level or the redaction setting. */
fun HttpLoggingInterceptor.redactCookies() = apply {
    redactHeader("Cookie")
    redactHeader("Set-Cookie")
}
