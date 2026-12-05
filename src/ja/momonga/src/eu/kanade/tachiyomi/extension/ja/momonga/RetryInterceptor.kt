package eu.kanade.tachiyomi.extension.ja.momonga

import okhttp3.Interceptor
import okhttp3.Response
import java.net.SocketTimeoutException

/** Retries timeouts and transient gateway errors; the site and its image hosts drop requests under load. */
class RetryInterceptor(private val maxRetries: Int = 2) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var attempt = 0
        while (true) {
            val response = try {
                chain.proceed(chain.request())
            } catch (e: SocketTimeoutException) {
                if (attempt >= maxRetries || chain.call().isCanceled()) throw e
                null
            }

            if (response != null && (response.code !in RETRY_CODES || attempt >= maxRetries)) return response
            response?.close()
            attempt++
            Thread.sleep(BACKOFF_MS * attempt)
        }
    }

    companion object {
        private val RETRY_CODES = setOf(408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524)
        private const val BACKOFF_MS = 1_000L
    }
}
