package ru.onlineproxy.kotlin

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/**
 * Sends one HTTP request; inject your own (proxy, TLS, a fake in tests). Blocking: the client runs it on its
 * dispatcher. Throw an [IOException] for a network failure ([java.net.http.HttpTimeoutException] for a timeout).
 */
public fun interface Transport {
    public fun send(request: TransportRequest): TransportResponse
}

/**
 * A request built by the client.
 *
 * @property headers header names as sent (`Accept`, `Authorization`, `Content-Type`, `User-Agent`)
 * @property body JSON text, `null` without a body
 * @property timeout per-request timeout the transport must apply
 */
public data class TransportRequest(
    val method: String,
    val uri: URI,
    val headers: Map<String, String>,
    val body: String?,
    val timeout: Duration,
)

/**
 * A response for the client.
 *
 * @property headers header names in lowercase (`retry-after`, `content-type`, `content-disposition`)
 */
public class TransportResponse(
    public val status: Int,
    public val body: ByteArray,
    headers: Map<String, String> = emptyMap(),
) {
    public val headers: Map<String, String> = headers.mapKeys { it.key.lowercase() }

    /** A UTF-8 text body. */
    public constructor(status: Int, body: String, headers: Map<String, String> = emptyMap()) :
        this(status, body.toByteArray(Charsets.UTF_8), headers)

    override fun toString(): String = "TransportResponse(status=$status, ${body.size} bytes, headers=$headers)"
}

/** The default [Transport]: `java.net.http`. */
public class HttpTransport(
    private val http: HttpClient = HttpClient.newHttpClient(),
) : Transport {
    override fun send(request: TransportRequest): TransportResponse {
        val publisher =
            request.body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val builder =
            HttpRequest
                .newBuilder(request.uri)
                .timeout(request.timeout.toJavaDuration())
                .method(request.method, publisher)
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val response =
            try {
                http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("interrupted", e)
            }
        val headers = response.headers().map().mapValues { it.value.firstOrNull().orEmpty() }
        return TransportResponse(response.statusCode(), response.body(), headers)
    }
}
