package ru.onlineproxy.kotlin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.ConnectException
import java.net.http.HttpTimeoutException
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Client options, request encoding and response handling. */
class ClientTest {
    @Test
    fun versionMatchesTheBuild() {
        val gradle = File("build.gradle.kts").readText()
        assertEquals(Regex("(?m)^version = \"(.*)\"$").find(gradle)!!.groupValues[1], OnlineProxy.VERSION)
    }

    @Test
    fun sendsTheTokenAsBearerHeaderAcceptUserAgentAndTheDefaultTimeoutNoLangUnlessSet() =
        runTest {
            val f = Fake().fixture("get_api_client_v1_balance_200")
            f.client.client.balance()
            val call = f.last()
            assertEquals("GET", call.method)
            assertEquals("Bearer test-key", call.headers["Authorization"])
            assertEquals("application/json", call.headers["Accept"])
            assertEquals("onlineproxy-kotlin-api/${OnlineProxy.VERSION}", call.headers["User-Agent"])
            assertNull(call.headers["Content-Type"])
            assertNull(call.body)
            assertEquals(emptyList(), Fake.query(call))
            assertEquals(30.seconds, call.timeout)
        }

    @Test
    fun appliesLangTimeoutAndABaseUrlWithoutTrailingSlash() =
        runTest {
            val f =
                Fake { t ->
                    OnlineProxy(
                        apiKey = "k",
                        baseUrl = "https://api.test/api",
                        lang = "ru",
                        timeout = 5.seconds,
                        transport = t,
                        dispatcher = Dispatchers.Unconfined,
                    )
                }.json("""{"balance":"1.00"}""")
            f.client.client.balance()
            val call = f.last()
            assertEquals("https://api.test/api/client/v1/balance", call.uri.toString().substringBefore('?'))
            assertEquals(listOf("lang" to "ru"), Fake.query(call))
            assertEquals(5.seconds, call.timeout)
        }

    @Test
    fun sendsNoAuthorizationWithoutATokenOrWithAnEmptyOne() =
        runTest {
            for (key in listOf(null, "")) {
                val f =
                    Fake {
                        OnlineProxy(
                            key,
                            "https://api.test/api/",
                            transport = it,
                            dispatcher = Dispatchers.Unconfined,
                        )
                    }.json("""{"balance":"1.00"}""")
                f.client.client.balance()
                assertNull(f.last().headers["Authorization"])
            }
        }

    @Test
    fun usesTheOnlineProxyHostByDefault() =
        runTest {
            val f =
                Fake {
                    OnlineProxy(
                        "k",
                        transport = it,
                        dispatcher = Dispatchers.Unconfined,
                    )
                }.json("""{"balance":"1.00"}""")
            f.client.client.balance()
            assertEquals("https://onlineproxy.io/api/client/v1/balance", f.last().uri.toString())
            assertEquals("https://onlineproxy.io/api/", OnlineProxy.DEFAULT_BASE_URL)
            assertEquals(30.seconds, OnlineProxy.DEFAULT_TIMEOUT)
        }

    @Test
    fun encodesListsWithBracketsBooleansAs1Or0AndNestedFiltersOmitsEmptyValues() =
        runTest {
            val f = Fake().json("""{"data":[]}""").fixture("get_api_v1_sale_offer_200")
            f.client.sale.pools(
                ProxyFilter(geoCountry = listOf("US", "DE"), protocol = listOf(Protocol.HTTP), cityRotation = false),
            )
            assertEquals(
                listOf(
                    "geo_country[]" to "US",
                    "geo_country[]" to "DE",
                    "protocol[]" to "http",
                    "city_rotation" to "0",
                ),
                Fake.query(f.calls[0]),
            )
            f.client.sale.offer(
                ProxyType.SHARED,
                period = 7,
                price = "1.50",
                count = 3,
                filters = ProxyFilter(geoCountry = listOf("US"), cityRotation = true),
            )
            assertEquals(
                listOf(
                    "filters[geo_country][]" to "US",
                    "filters[city_rotation]" to "1",
                    "filters[type]" to "shared",
                    "period" to "7",
                    "price" to "1.50",
                    "count" to "3",
                ),
                Fake.query(f.calls[1]),
            )
        }

    @Test
    fun rejectsANonPositivePathIdAndATypeInOfferFiltersBeforeSending() =
        runTest {
            val f = Fake()
            assertFailsWith<IllegalArgumentException> { f.client.client.proxy(0) }
            assertFailsWith<IllegalArgumentException> { f.client.orders.rotate(-1) }
            assertFailsWith<IllegalArgumentException> {
                f.client.sale.offer(ProxyType.SHARED, 1, "1.00", 1, ProxyFilter(type = listOf(ProxyType.PRIVATE)))
            }
            assertEquals(emptyList(), f.calls)
        }

    @Test
    fun rejectsABadTimeout() {
        assertFailsWith<IllegalArgumentException> { OnlineProxy(timeout = Duration.ZERO) }
    }

    @Test
    fun runsTheBlockingCallsOnTheInjectedDispatcher() =
        runTest {
            Executors.newSingleThreadExecutor { Thread(it, "sdk-io") }.asCoroutineDispatcher().use { io ->
                val f = Fake(io).json("""{"balance":"1.00"}""")
                f.client.client.balance()
                assertEquals(listOf("sdk-io"), f.threads)
            }
        }

    @Test
    fun http401IsAuthExceptionWithTheServerMessage() =
        runTest {
            val f = Fake().fixture("get_api_client_v1_balance_anon_401", 401)
            val e = assertFailsWith<AuthException> { f.client.client.balance() }
            assertIs<ApiException>(e)
            assertIs<OnlineProxyException>(e)
            assertEquals(401, e.status)
            assertEquals("Unauthenticated.", e.message)
            assertEquals(emptyMap(), e.errors)
            assertEquals(JsonPrimitive("Unauthenticated."), e.body!!.jsonObject["message"])
        }

    @Test
    fun http403IsAuthException() =
        runTest {
            val f = Fake().json("""{"message":"This action is unauthorized."}""", 403)
            assertEquals(403, assertFailsWith<AuthException> { f.client.client.proxy(1) }.status)
        }

    @Test
    fun http404IsNotFoundException() =
        runTest {
            val f = Fake().fixture("get_api_v1_proxy-recoveries_proxy_recovery_404", 404)
            val e = assertFailsWith<NotFoundException> { f.client.orders.recovery(9) }
            assertEquals(404, e.status)
            assertEquals("ProxyRecovery not found.", e.message)
        }

    @Test
    fun http422IsValidationExceptionWithErrors() =
        runTest {
            val f = Fake().fixture("get_api_v1_sale_offer_422", 422)
            val e = assertFailsWith<ValidationException> { f.client.sale.offer(ProxyType.SHARED, 1, "1.00", 1) }
            assertEquals(422, e.status)
            assertEquals(listOf("filters.type", "period", "price", "count"), e.errors.keys.toList())
            assertEquals(listOf("The filters.type field is required."), e.errors["filters.type"])
        }

    @Test
    fun http429IsRateLimitExceptionWithRetryAfterNullWithoutTheHeader() =
        runTest {
            val f =
                Fake()
                    .reply(429, Fake.fixtureText("post_api_client_v1_rotate_flow_429"), mapOf("Retry-After" to "120"))
                    .json("""{"message":"The limit of 25 active subscriptions has been reached"}""", 429)
            val first = assertFailsWith<RateLimitException> { f.client.client.rotate("t".repeat(64)) }
            assertEquals(120L, first.retryAfter)
            assertEquals("Too many attempts. Try again in 120 seconds.", first.message)
            val second = assertFailsWith<RateLimitException> { f.client.sale.subscribe("a@b.c") }
            assertNull(second.retryAfter)
        }

    @Test
    fun http456IsBannedException() =
        runTest {
            val f = Fake().json("""{"message":"Banned"}""", 456)
            val e = assertFailsWith<BannedException> { f.client.client.balance() }
            assertIs<ApiException>(e)
            assertEquals(456, e.status)
            assertEquals("Banned", e.message)
        }

    @Test
    fun http400And500AreApiExceptionABodyWithoutMessageGetsTheHttpReason() =
        runTest {
            val f = Fake().fixture("get_api_client_v1_rotate_anon_400", 400).json("{}", 500)
            val first = assertFailsWith<ApiException> { f.client.client.rotate("t".repeat(64)) }
            assertEquals(ApiException::class, first::class)
            assertEquals(400, first.status)
            assertEquals("Proxy expired or doesn't exist.", first.message)
            val second = assertFailsWith<ApiException> { f.client.client.balance() }
            assertEquals(500, second.status)
            assertEquals("Internal Server Error", second.message)
        }

    @Test
    fun billingQuirkHttp200ErrorIsApiExceptionWithStatus200() =
        runTest {
            val f =
                Fake()
                    .json("""{"error":"Payment not found!"}""")
                    .json("""{"error":"WARNING_LOW_BALANCE"}""")
            val e = assertFailsWith<ApiException> { f.client.sale.orderMany(1, "1.00") }
            assertEquals(ApiException::class, e::class)
            assertEquals(200, e.status)
            assertEquals("Payment not found!", e.message)
            assertEquals(emptyMap(), e.errors)
            assertEquals(Fake.parse("""{"error":"Payment not found!"}"""), e.body)
            assertEquals(
                "WARNING_LOW_BALANCE",
                assertFailsWith<ApiException> { f.client.account.checkBalance("1.00", 1) }.message,
            )
        }

    @Test
    fun aNonJsonBodyIsTransportExceptionWithStatusAndBodyExcerpt() =
        runTest {
            val html = "<html>${"x".repeat(600)}</html>"
            val f = Fake().reply(502, html).reply(200, "<html>ok</html>")
            val e = assertFailsWith<TransportException> { f.client.client.balance() }
            assertEquals(502, e.status)
            assertEquals(html.take(500), e.body)
            assertEquals(200, assertFailsWith<TransportException> { f.client.client.balance() }.status)
        }

    @Test
    fun anUnexpectedShapeIsTransportException() =
        runTest {
            val f = Fake().json("""{"nope":1}""")
            val e = assertFailsWith<TransportException> { f.client.client.balance() }
            assertEquals(200, e.status)
            assertTrue(e.message!!.startsWith("HTTP 200: unexpected response shape"))
        }

    @Test
    fun aNetworkFailureIsTransportExceptionWithoutStatus() =
        runTest {
            val f = Fake().fail(ConnectException("refused"))
            val e = assertFailsWith<TransportException> { f.client.client.balance() }
            assertNull(e.status)
            assertEquals("Network error: refused", e.message)
        }

    @Test
    fun aTimeoutIsTransportExceptionNamingTheTimeout() =
        runTest {
            val f = Fake().fail(HttpTimeoutException("request timed out"))
            val e = assertFailsWith<TransportException> { f.client.client.balance() }
            assertNull(e.status)
            assertEquals("Request timed out after 30000 ms", e.message)
        }

    @Test
    fun http204ParsesNoBody() =
        runTest {
            val f = Fake().reply(204, "")
            f.client.client.setFingerprint(5, null)
            assertEquals("client/v1/proxies/5/fingerprint", Fake.path(f.last()))
        }
}
