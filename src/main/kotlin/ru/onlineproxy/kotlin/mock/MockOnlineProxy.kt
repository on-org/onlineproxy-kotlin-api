package ru.onlineproxy.kotlin.mock

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import ru.onlineproxy.kotlin.OnlineProxy
import ru.onlineproxy.kotlin.ProxyType
import ru.onlineproxy.kotlin.Transport
import ru.onlineproxy.kotlin.TransportRequest
import ru.onlineproxy.kotlin.TransportResponse
import ru.onlineproxy.kotlin.json
import java.net.URLDecoder
import java.time.Instant
import kotlin.time.Duration

/**
 * In-process fake OnlineProxy API for tests: no network, no token, no money. Time stands still unless [advanceClock]
 * moves it. It is a [Transport] ([transport]) that answers like the real backend; [client] returns a normal
 * [OnlineProxy] wired to it. Control helpers change stock, balance and time, queue failures and expose the state.
 * Thread-safe: every request and helper runs under one lock on the mock's state.
 *
 * ```kotlin
 * val mock = MockOnlineProxy(balance = "10.00")
 * val client = mock.client()
 * val tariff = client.client.tariffs(ProxyFilter(geoCountry = listOf("DE"))).first()
 * val proxy = client.client.order(tariff.period, tariff.price, ProxyFilter(geoCountry = listOf("DE")))
 * client.client.rotate(proxy.rotateIpUrl!!)
 * ```
 *
 * @param apiKey token the mock accepts as `Authorization: Bearer <apiKey>`
 * @param balance starting balance, USD, a decimal string
 * @param offers what is on sale; [DEFAULT_OFFERS] by default
 * @param clock start of the mock clock; moves only with [advanceClock]
 */
public class MockOnlineProxy(
    public val apiKey: String = DEFAULT_API_KEY,
    balance: String = "100.00",
    offers: List<MockOffer> = DEFAULT_OFFERS,
    clock: Instant = DEFAULT_CLOCK,
) {
    private val state =
        MockState(
            apiKey,
            requireNotNull(toCents(balance)) { "MockOnlineProxy: balance must be a decimal string, got $balance" },
            offers.toList(),
            clock.epochSecond,
        )

    /**
     * The fake transport, for a client built by hand (`OnlineProxy(transport = mock.transport)`); any base URL
     * works.
     */
    public val transport: Transport = Transport { request -> synchronized(state) { handle(request) } }

    /**
     * A normal client wired to the mock, at [MOCK_BASE_URL] with the mock's transport.
     *
     * @param apiKey the mock's token by default; another one (or `null`) to test a wrong one (401)
     * @param dispatcher where the calls run; pass the test dispatcher under `runTest`
     */
    public fun client(
        apiKey: String? = this.apiKey,
        lang: String? = null,
        timeout: Duration = OnlineProxy.DEFAULT_TIMEOUT,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): OnlineProxy = OnlineProxy(apiKey, MOCK_BASE_URL, lang, timeout, transport, dispatcher)

    /** Sets the balance, USD (`"5.00"`). */
    public fun setBalance(amount: String): Unit =
        synchronized(state) {
            state.balance =
                requireNotNull(toCents(amount)) { "MockOnlineProxy: amount must be a decimal string, got $amount" }
        }

    /** The balance, USD, as `client.balance()` reports it. */
    public fun balance(): String = synchronized(state) { fromCents(state.balance) }

    /** Puts an offer on sale. */
    public fun addOffer(offer: MockOffer): Unit = synchronized(state) { state.offers += offer }

    /**
     * Sets the stock of the offer of [country] and [type].
     *
     * @throws IllegalStateException when there is no such offer
     */
    public fun setStock(
        country: String,
        type: ProxyType,
        n: Int,
    ): Unit =
        synchronized(state) {
            val i = state.offers.indexOfFirst { it.country == country && it.type == type }
            check(i >= 0) { "MockOnlineProxy: no offer $country/${type.value}" }
            state.offers[i] = state.offers[i].copy(stock = n)
        }

    /** Moves the clock forward: cooldowns run down and orders expire. */
    public fun advanceClock(seconds: Long): Unit =
        synchronized(state) {
            require(seconds >= 0) { "MockOnlineProxy: advanceClock needs seconds >= 0" }
            state.now += seconds
        }

    /**
     * The order ends now: it moves to `proxies(expired = true)` and its operations answer 400.
     *
     * @throws IllegalStateException for an unknown order
     */
    public fun expire(orderId: Long): Unit =
        synchronized(state) {
            val order = checkNotNull(state.orders[orderId]) { "MockOnlineProxy: no order $orderId" }
            state.save(order.copy(stopAt = state.now))
        }

    /**
     * The next request (to [path] only, relative to `/api/`, e.g. `client/v1/order`, when given) answers [status] with
     * [body] (JSON text). Default bodies: `{"message": …}` per status, `{message, errors: {}}` for 422; 429 adds
     * `Retry-After: 60`. `failNext(200, """{"error":"WARNING_LOW_BALANCE"}""")` reproduces the billing quirk.
     */
    public fun failNext(
        status: Int,
        body: String? = null,
        path: String? = null,
    ): Unit =
        synchronized(state) {
            body?.let(json::parseToJsonElement) // a malformed body fails here, not in the request
            state.failures += MockFailure(path, status, body, transport = false)
        }

    /** The next request (to [path] only, when given) fails at transport level: a non-JSON body with HTTP [status]. */
    public fun failNextTransport(
        status: Int = 502,
        path: String? = null,
    ): Unit = synchronized(state) { state.failures += MockFailure(path, status, null, transport = true) }

    /** Bought orders, oldest first (immutable snapshots). */
    public fun orders(): List<MockOrder> = synchronized(state) { state.orders.values.toList() }

    /** Every request received, in order. */
    public fun requests(): List<MockRequest> = synchronized(state) { state.requests.toList() }

    /** Back to the constructor's state: balance, offers, clock; no orders, logs or failures. */
    public fun reset(): Unit = synchronized(state) { state.reset() }

    private fun handle(request: TransportRequest): TransportResponse {
        val req = parse(request)
        state.requests += req

        val failure = state.takeFailure(req.path)
        if (failure != null && failure.transport) return html(failure.status, "Mock transport failure")
        if (failure != null) {
            val extra = if (failure.status == 429) mapOf("Retry-After" to "60") else emptyMap()
            val body = failure.body ?: defaultBody(failure.status).toString()
            return TransportResponse(failure.status, body, mapOf("Content-Type" to "application/json") + extra)
        }

        var known = false
        for (route in ROUTES) {
            val match = route.pattern.find(req.path) ?: continue
            known = true
            if (req.method !in route.methods) continue
            if (!route.public && req.headers["authorization"] != "Bearer ${state.apiKey}") {
                return respond(Reply(401, json.parseToJsonElement("""{"message":"Unauthenticated."}""")))
            }
            return respond(route.handler(state, req, match.groupValues.drop(1).map { it.toLong() }))
        }
        return if (known) {
            respond(
                Reply(405, json.parseToJsonElement("""{"message":"The method is not supported for this route."}""")),
            )
        } else {
            html(404, "Not Found")
        }
    }

    public companion object {
        /** Base URL of clients made by [client]. Never contacted: the mock answers in-process. */
        public const val MOCK_BASE_URL: String = "https://mock.onlineproxy.invalid/api/"

        /** The default token. */
        public const val DEFAULT_API_KEY: String = "mock-key"

        /** The default start of the clock, 2026-01-01T00:00:00Z. */
        public val DEFAULT_CLOCK: Instant = Instant.parse("2026-01-01T00:00:00Z")

        /** DE private (Vodafone, Berlin) and US shared (Verizon, New York), stock 5 each. */
        public val DEFAULT_OFFERS: List<MockOffer> =
            listOf(
                MockOffer(
                    country = "DE",
                    type = ProxyType.PRIVATE,
                    operator = "Vodafone",
                    city = "Berlin",
                    region = "Land Berlin",
                    prices = mapOf(1 to "2.50", 7 to "12.00", 30 to "40.00"),
                    stock = 5,
                ),
                MockOffer(
                    country = "US",
                    type = ProxyType.SHARED,
                    operator = "Verizon",
                    city = "New York",
                    region = "New York",
                    prices = mapOf(1 to "0.90", 7 to "5.00", 30 to "18.00"),
                    stock = 5,
                ),
            )

        private fun parse(request: TransportRequest): MockRequest {
            val uri = request.uri
            val raw = uri.rawPath
            val at = raw.indexOf("/api/")
            val path = if (at < 0) raw.removePrefix("/") else raw.substring(at + "/api/".length)
            val query = linkedMapOf<String, MutableList<String>>()
            uri.rawQuery?.split('&')?.filter { it.isNotEmpty() }?.forEach {
                val (k, v) = (it.split('=', limit = 2) + "").take(2).map { s -> URLDecoder.decode(s, Charsets.UTF_8) }
                query.getOrPut(k) { mutableListOf() } += v
            }
            val body: JsonElement? =
                request.body?.let {
                    try {
                        json.parseToJsonElement(it)
                    } catch (_: SerializationException) {
                        null
                    }
                }
            return MockRequest(
                method = request.method.uppercase(),
                path = path,
                query = query.mapValues { it.value.toList() },
                body = body,
                headers = request.headers.mapKeys { it.key.lowercase() },
            )
        }

        private fun respond(reply: Reply): TransportResponse =
            when {
                reply.status == 204 -> {
                    TransportResponse(204, ByteArray(0), reply.headers)
                }

                reply.text != null -> {
                    TransportResponse(reply.status, reply.text, reply.headers)
                }

                else -> {
                    TransportResponse(
                        reply.status,
                        reply.json.toString(),
                        mapOf("Content-Type" to "application/json") + reply.headers,
                    )
                }
            }

        private fun html(
            status: Int,
            text: String,
        ) = TransportResponse(status, "<html><body>$status $text</body></html>", mapOf("Content-Type" to "text/html"))
    }
}
