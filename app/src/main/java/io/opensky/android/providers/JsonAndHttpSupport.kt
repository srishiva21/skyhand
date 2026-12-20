package io.opensky.android.providers

import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * AOSP-safe JSON accessors and shared OkHttp client pool.
 *
 * AOSP's `org.json.JSONObject.optString(key, fallback)` coerces `JSONObject.NULL` to the
 * 4-character literal `"null"` (unlike JVM Maven org.json). Always use these helpers so
 * `"refusal": null`, `"delta": null`, or `"transcript": null` never corrupt responses on Android.
 */
fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else opt(key) as? String

fun JSONObject.optStringSafe(key: String, fallback: String = ""): String =
    optStringOrNull(key) ?: fallback

fun JSONArray.optStringSafe(index: Int): String =
    if (isNull(index)) "" else (opt(index) as? String).orEmpty()

fun JSONObject.optNonNull(key: String): Any? =
    if (!has(key) || isNull(key)) null else opt(key)

object SharedHttpPool {
    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(GatewayUrlValidator.HttpsEnforcingInterceptor())
            .build()
    }

    val streamClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val probeClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val catalogClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    val webSocketClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Reads at most [maxBytes] UTF-8 bytes from a response body without unbounded memory allocation.
     */
    fun readBoundedUtf8(body: ResponseBody, maxBytes: Int = 1024 * 1024): String {
        val stream = body.byteStream()
        val out = ByteArrayOutputStream(minOf(maxBytes, 16_384))
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalStateException("The model response was too large.")
            }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
