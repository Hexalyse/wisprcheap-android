package io.github.hexalyse.wisprcheap.core.http

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** An API call failed; the message is shown to the user and stored in the history. */
open class ApiException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** No complete HTTP response arrived (connection problem or [timeout]). */
class NetworkException(message: String, cause: Throwable? = null, val timeout: Boolean = false) : ApiException(message, cause)

/** The server answered with a non-2xx status. */
class HttpStatusException(
    val code: Int,
    message: String,
    /** The error may go away by itself (overloaded server, too many requests). */
    val temporary: Boolean = false,
    /** How long the server asks to wait. */
    val retryAfterMs: Long? = null,
) : ApiException(message)

object Http {
    const val TIMEOUT_MESSAGE = "The operation was aborted due to timeout"

    /** Pauses before the second and third attempts, unless the server says when to come back. */
    private val RETRY_DELAYS_MS = longArrayOf(400, 1200)

    /** The user is waiting: when the server asks for a longer pause, give up instead. */
    private const val MAX_RETRY_AFTER_MS = 5_000L

    /** 429 also means "no credit left", which waiting doesn't fix. */
    private val OUT_OF_CREDIT = listOf("insufficient_quota", "quota_exceeded")

    /**
     * Shared client (keeps connections alive between dictations). Only the per-call timeout applies, so a slow
     * transcription of a long recording isn't cut by a read timeout.
     */
    fun client(userAgent: String): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
        .build()

    /** Keep API keys, request bodies and pairing codes at the configured endpoint. */
    fun noRedirects(client: OkHttpClient): OkHttpClient =
        if (!client.followRedirects && !client.followSslRedirects) client else client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

    /**
     * Sends [request] with an overall [timeoutMs] and returns the response body as text.
     * Non-2xx → [HttpStatusException] ("$label: HTTP 401 Unauthorized: <body>"); no response → [NetworkException].
     */
    suspend fun fetch(client: OkHttpClient, request: Request, timeoutMs: Long, label: String): String =
        withContext(Dispatchers.IO) {
            val response = try {
                noRedirects(client).newCall(request).also { it.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS) }.await()
            } catch (e: IOException) {
                throw networkError(e)
            }
            response.use { r ->
                val body = try {
                    r.body.string()
                } catch (e: IOException) {
                    throw networkError(e)
                }
                if (!r.isSuccessful) {
                    throw HttpStatusException(
                        r.code,
                        "$label: ${statusMessage(r.code, r.message, body)}",
                        temporary = (r.code == 408 || r.code == 425 || r.code == 429 || r.code >= 500) &&
                            OUT_OF_CREDIT.none { it in body },
                        retryAfterMs = r.header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(0, 86_400)?.times(1000),
                    )
                }
                body
            }
        }

    /**
     * Runs [request] up to three times when it fails for a reason that may be temporary: connection problems, an
     * overloaded server, too many requests (same rules as the desktop `with_retries`). After a timeout the user
     * already waited for the whole of it: it's tried once more only with [retryTimeouts].
     */
    suspend fun <T> withRetries(what: String, retryTimeouts: Boolean, log: (String) -> Unit, request: suspend () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return request()
            } catch (e: ApiException) {
                val wait = retryDelayMs(e, attempt, retryTimeouts) ?: throw e
                log("$what failed, trying again... (${e.message})")
                delay(wait)
                attempt++
            }
        }
    }

    /** The pause before sending the request again, or null to give up. [attempt]: how many failed so far. */
    internal fun retryDelayMs(e: ApiException, attempt: Int, retryTimeouts: Boolean): Long? {
        val delay = RETRY_DELAYS_MS.getOrNull(attempt - 1) ?: return null
        return when (e) {
            is NetworkException -> delay.takeIf { !e.timeout || (retryTimeouts && attempt == 1) }
            is HttpStatusException -> maxOf(delay, e.retryAfterMs ?: 0).takeIf { e.temporary && it <= MAX_RETRY_AFTER_MS }
            else -> null
        }
    }

    /** "HTTP 401 Unauthorized: <first 500 chars of the body>". */
    fun statusMessage(code: Int, reason: String, body: String): String {
        val phrase = reason.ifBlank { REASONS[code] ?: "" }
        return buildString {
            append("HTTP ").append(code).append(' ').append(phrase)
            if (body.isNotEmpty()) append(": ").append(body.take(500))
        }
    }

    fun networkError(e: IOException): NetworkException =
        if (e is InterruptedIOException) {
            NetworkException(TIMEOUT_MESSAGE, e, timeout = true)
        } else {
            NetworkException(describe(e), e)
        }

    private fun describe(e: Throwable): String {
        val parts = mutableListOf<String>()
        var t: Throwable? = e
        while (t != null && parts.size < 4) {
            val text = t.message ?: t.javaClass.simpleName
            if (parts.none { it.contains(text) }) parts += text
            t = t.cause
        }
        return "error sending request: " + parts.joinToString(": ")
    }

    /** Parses a JSON response body; a malformed body is not retried. */
    fun parseJson(body: String): JsonElement = try {
        Json.parseToJsonElement(body)
    } catch (e: Exception) {
        throw ApiException("error decoding response body: ${e.message}", e)
    }

    fun trimSlash(url: String): String = url.trim().removeSuffix("/")

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private val REASONS = mapOf(
        400 to "Bad Request", 401 to "Unauthorized", 402 to "Payment Required", 403 to "Forbidden",
        404 to "Not Found", 405 to "Method Not Allowed", 408 to "Request Timeout", 409 to "Conflict",
        413 to "Payload Too Large", 415 to "Unsupported Media Type", 422 to "Unprocessable Entity",
        429 to "Too Many Requests", 500 to "Internal Server Error", 502 to "Bad Gateway",
        503 to "Service Unavailable", 504 to "Gateway Timeout",
    )
}
