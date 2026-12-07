package ru.onlineproxy.kotlin

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpTimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * OnlineProxy API client: `suspend` functions in four sections. Immutable and thread-safe. Every call runs the
 * (blocking) [Transport] on [dispatcher].
 *
 * ```kotlin
 * val client = OnlineProxy(System.getenv("ONLINEPROXY_KEY"))
 * val balance = client.client.balance().balance // "97.50"
 * ```
 *
 * @param apiKey API token (`<id>|<secret>`), sent as `Authorization: Bearer <apiKey>`, never in the URL; `null` for
 *   `client.rotate`, `sale.catalog`, `sale.countries`, which need none
 * @param baseUrl API root; the client appends `client/v1/…` or `v1/…`. Trailing slash optional
 * @param lang language of server messages (`lang` query parameter), e.g. `en`, `ru`; sent only when set
 * @param timeout per-request timeout, positive
 * @param transport HTTP transport; `null` for the default [HttpTransport]
 * @param dispatcher where the blocking HTTP calls run; pass the test dispatcher under `runTest`
 */
public class OnlineProxy(
    apiKey: String? = null,
    baseUrl: String = DEFAULT_BASE_URL,
    lang: String? = null,
    timeout: Duration = DEFAULT_TIMEOUT,
    transport: Transport? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val requester = Requester(apiKey, baseUrl, lang, timeout, transport ?: HttpTransport(), dispatcher)

    /** Client API (`client/v1`): balance, tariffs, buying one proxy, managing proxies, rotation. */
    public val client: ClientApi = ClientApi(requester)

    /** Catalog and purchases (`v1/sale`, `v1/deferred-orders`). */
    public val sale: SaleApi = SaleApi(requester)

    /** Bought orders (`v1/orders`, `v1/proxy-recoveries`). */
    public val orders: OrdersApi = OrdersApi(requester)

    /** Balances and configuration (`v1/user`, `v1/config`). */
    public val account: AccountApi = AccountApi(requester)

    public companion object {
        /** Default API root. */
        public const val DEFAULT_BASE_URL: String = "https://onlineproxy.io/api/"

        /** Default per-request timeout. */
        public val DEFAULT_TIMEOUT: Duration = 30.seconds

        /** Package version, sent in `User-Agent: onlineproxy-kotlin-api/<VERSION>`. */
        public const val VERSION: String = "1.0.0"
    }
}

/**
 * The one way sections reach the network: builds the request (query, headers, JSON body), runs the transport on the
 * dispatcher and maps the answer (`CONVENTIONS.md` "Response handling").
 */
internal class Requester(
    apiKey: String?,
    baseUrl: String,
    lang: String?,
    private val timeout: Duration,
    private val transport: Transport,
    private val dispatcher: CoroutineDispatcher,
) {
    private val apiKey = apiKey?.takeIf { it.isNotEmpty() }
    private val lang = lang?.takeIf { it.isNotEmpty() }
    private val base = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"

    init {
        require(timeout.isPositive()) { "timeout must be positive, got $timeout" }
        URI.create(base) // fails early on a malformed base URL
    }

    /**
     * Sends a request and decodes the JSON answer (its `data` member with [data]). `path` is relative to the base
     * URL (`client/v1/balance`, `v1/sale/pools`).
     */
    suspend fun <T> call(
        method: String,
        path: String,
        result: DeserializationStrategy<T>,
        query: List<Pair<String, String>> = emptyList(),
        body: JsonObject? = null,
        auth: Boolean = true,
        data: Boolean = false,
    ): T {
        val response = send(method, path, query, body, auth)
        val element = parse(response)
        val value = (if (data) (element as? JsonObject)?.get("data") else element) ?: JsonNull
        return try {
            json.decodeFromJsonElement(result, value)
        } catch (e: SerializationException) {
            throw shapeError(response, e)
        } catch (e: IllegalArgumentException) {
            throw shapeError(response, e)
        }
    }

    /** Sends a request whose answer carries nothing the caller needs (202 message, 204). */
    suspend fun unit(
        method: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        body: JsonObject? = null,
        auth: Boolean = true,
    ) {
        parse(send(method, path, query, body, auth))
    }

    /** A file answer (`vpn-config`): bytes as they are; a JSON error body maps as usual. */
    suspend fun download(path: String): VpnConfig {
        val response = send("GET", path, emptyList(), null, true)
        if (response.status !in 200..299) throw toApiError(response, parseJson(response))
        val disposition = response.headers["content-disposition"].orEmpty()
        val filename = FILENAME.find(disposition)?.groupValues?.get(1)
        val contentType = (response.headers["content-type"] ?: "application/octet-stream").substringBefore(';').trim()
        return VpnConfig(contentType, filename, response.body)
    }

    private suspend fun send(
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        body: JsonObject?,
        auth: Boolean,
    ): TransportResponse {
        val params = if (lang == null) query else query + ("lang" to lang)
        val queryString = params.joinToString("&") { (k, v) -> "${encode(k)}=${encode(v)}" }
        val uri = URI.create(base + path + if (queryString.isEmpty()) "" else "?$queryString")
        val headers = linkedMapOf("Accept" to "application/json", "User-Agent" to USER_AGENT)
        if (auth && apiKey != null) headers["Authorization"] = "Bearer $apiKey"
        if (body != null) headers["Content-Type"] = "application/json"
        val request = TransportRequest(method, uri, headers, body?.toString(), timeout)
        return try {
            withContext(dispatcher) { transport.send(request) }
        } catch (e: HttpTimeoutException) {
            throw TransportException("Request timed out after ${timeout.inWholeMilliseconds} ms", cause = e)
        } catch (e: IOException) {
            throw TransportException("Network error: ${e.message}", cause = e)
        }
    }

    /** The JSON of a JSON answer: `null` for 204, [ApiException] for an error status or the billing quirk. */
    private fun parse(response: TransportResponse): JsonElement? {
        if (response.status == 204) return null
        val element = parseJson(response)
        if (response.status !in 200..299) throw toApiError(response, element)
        // Billing quirk: HTTP 200 {"error": "Payment not found!"} instead of an error status.
        val obj = element as? JsonObject
        val error = obj?.get("error")
        if (obj != null && error is JsonPrimitive && error.isString &&
            obj.keys.all { it == "error" || it == "message" }
        ) {
            throw ApiException(response.status, error.content, emptyMap(), element)
        }
        return element
    }

    private fun parseJson(response: TransportResponse): JsonElement {
        val text = response.body.toString(Charsets.UTF_8)
        val notJson = { cause: Throwable? ->
            TransportException(
                "HTTP ${response.status}: response is not JSON",
                response.status,
                text.take(BODY_EXCERPT),
                cause,
            )
        }
        val element =
            try {
                json.parseToJsonElement(text)
            } catch (e: SerializationException) {
                throw notJson(e)
            }
        // The parser takes any unquoted top-level token (`<html>…`) as a literal; only true/false/null/numbers are JSON.
        if (element is JsonPrimitive && !element.isString && element !is JsonNull) {
            if (element.booleanOrNull == null && JSON_NUMBER.matchEntire(element.content) == null) throw notJson(null)
        }
        return element
    }

    private fun shapeError(
        response: TransportResponse,
        cause: Exception,
    ) = TransportException(
        "HTTP ${response.status}: unexpected response shape: ${cause.message}",
        response.status,
        response.body.toString(Charsets.UTF_8).take(BODY_EXCERPT),
        cause,
    )

    private companion object {
        const val BODY_EXCERPT = 500
        const val USER_AGENT = "onlineproxy-kotlin-api/${OnlineProxy.VERSION}"
        val FILENAME = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
        val DIGITS = Regex("\\d+")
        val JSON_NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")

        fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

        /** Non-2xx JSON answer → the exception of its status. */
        fun toApiError(
            response: TransportResponse,
            element: JsonElement,
        ): ApiException {
            val status = response.status
            val body = element as? JsonObject ?: JsonObject(emptyMap())
            val message = (body["message"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }
            val text = message?.content ?: reason(status)
            val errors = errors(body["errors"])
            return when (status) {
                401, 403 -> {
                    AuthException(status, text, errors, element)
                }

                456 -> {
                    BannedException(status, text, errors, element)
                }

                404 -> {
                    NotFoundException(status, text, errors, element)
                }

                422 -> {
                    ValidationException(status, text, errors, element)
                }

                429 -> {
                    val header = response.headers["retry-after"]?.trim()
                    val seconds = header?.takeIf { DIGITS.matches(it) }?.toLongOrNull()
                    RateLimitException(status, text, errors, element, seconds)
                }

                else -> {
                    ApiException(status, text, errors, element)
                }
            }
        }

        /** `errors: {field: [messages]}`; a single string counts as one message, anything else is dropped. */
        fun errors(value: JsonElement?): Map<String, List<String>> {
            if (value !is JsonObject) return emptyMap()
            return value.mapValues { (_, v) ->
                when (v) {
                    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.content }
                    is JsonPrimitive -> listOf(v.content)
                    else -> emptyList()
                }
            }
        }

        fun reason(status: Int): String =
            when (status) {
                400 -> "Bad Request"
                401 -> "Unauthorized"
                403 -> "Forbidden"
                404 -> "Not Found"
                422 -> "Unprocessable Entity"
                429 -> "Too Many Requests"
                456 -> "Banned"
                500 -> "Internal Server Error"
                502 -> "Bad Gateway"
                503 -> "Service Unavailable"
                else -> "HTTP $status"
            }
    }
}
