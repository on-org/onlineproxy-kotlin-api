package ru.onlineproxy.kotlin.mock

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import ru.onlineproxy.kotlin.ApiException
import ru.onlineproxy.kotlin.AuthException
import ru.onlineproxy.kotlin.AvailableFilters
import ru.onlineproxy.kotlin.BalanceCheck
import ru.onlineproxy.kotlin.BannedException
import ru.onlineproxy.kotlin.CatalogPeriod
import ru.onlineproxy.kotlin.CatalogTypePrice
import ru.onlineproxy.kotlin.Change
import ru.onlineproxy.kotlin.Credentials
import ru.onlineproxy.kotlin.ExternalIp
import ru.onlineproxy.kotlin.FilterCity
import ru.onlineproxy.kotlin.FilterOperator
import ru.onlineproxy.kotlin.NotFoundException
import ru.onlineproxy.kotlin.Offer
import ru.onlineproxy.kotlin.OfferRotate
import ru.onlineproxy.kotlin.OnlineProxy
import ru.onlineproxy.kotlin.OrderRotation
import ru.onlineproxy.kotlin.Pool
import ru.onlineproxy.kotlin.PoolFilters
import ru.onlineproxy.kotlin.Protocol
import ru.onlineproxy.kotlin.Proxy
import ru.onlineproxy.kotlin.ProxyFilter
import ru.onlineproxy.kotlin.ProxyType.PRIVATE
import ru.onlineproxy.kotlin.ProxyType.SHARED
import ru.onlineproxy.kotlin.RateLimitException
import ru.onlineproxy.kotlin.Tariff
import ru.onlineproxy.kotlin.TransportException
import ru.onlineproxy.kotlin.TransportRequest
import ru.onlineproxy.kotlin.ValidationException
import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** MockOnlineProxy through the real client: every operation, every control helper, errors and cooldowns. */
class MockOnlineProxyTest {
    private val de = ProxyFilter(geoCountry = listOf("DE"))
    private val us = ProxyFilter(geoCountry = listOf("US"))

    /** A client on runTest's scheduler: no real threads. */
    private fun TestScope.client(
        mock: MockOnlineProxy,
        apiKey: String? = mock.apiKey,
    ) = mock.client(apiKey = apiKey, dispatcher = StandardTestDispatcher(testScheduler))

    /** A mock with one DE private proxy bought for a day. */
    private suspend fun TestScope.withProxy(
        mock: MockOnlineProxy = MockOnlineProxy(),
    ): Triple<MockOnlineProxy, OnlineProxy, Proxy> {
        val client = client(mock)
        return Triple(mock, client, client.client.order(1, "2.50", de))
    }

    private fun raw(
        mock: MockOnlineProxy,
        path: String,
        method: String = "GET",
        body: String? = null,
    ) = mock.transport.send(
        TransportRequest(
            method,
            URI.create("https://x.test/api/$path"),
            mapOf("Authorization" to "Bearer ${mock.apiKey}"),
            body,
            1.seconds,
        ),
    )

    // ----- auth and transport -----

    @Test
    fun aMissingOrWrongTokenIs401Unauthenticated() =
        runTest {
            val mock = MockOnlineProxy()
            for (key in listOf("nope", "", null)) {
                val e = assertFailsWith<AuthException> { client(mock, key).client.balance() }
                assertEquals(401, e.status)
                assertEquals("Unauthenticated.", e.message)
            }
        }

    @Test
    fun rotateCatalogAndCountriesNeedNoToken() =
        runTest {
            val anon = client(MockOnlineProxy(), apiKey = null)
            assertEquals(2, anon.sale.catalog().size)
            assertEquals(listOf("DE", "US"), anon.sale.countries())
            assertEquals(400, assertFailsWith<ApiException> { anon.client.rotate("t".repeat(64)) }.status)
            assertFailsWith<AuthException> { anon.sale.pools() }
        }

    @Test
    fun worksAsTheTransportOfAHandBuiltClientWithAnyBaseUrlLogsRequests() =
        runTest {
            val mock = MockOnlineProxy(apiKey = "k", balance = "5.00")
            val client =
                OnlineProxy(
                    "k",
                    lang = "de",
                    transport = mock.transport,
                    dispatcher = StandardTestDispatcher(testScheduler),
                )
            assertEquals("5.00", client.client.balance().balance)
            client.client.tariffs(de)
            val (first, second) = mock.requests()
            assertEquals("GET", first.method)
            assertEquals("client/v1/balance", first.path)
            assertEquals(mapOf("lang" to listOf("de")), first.query)
            assertNull(first.body)
            assertEquals("Bearer k", first.headers["authorization"])
            assertEquals("application/json", first.headers["accept"])
            assertEquals("client/v1/tariffs", second.path)
            assertEquals(mapOf("geo_country[]" to listOf("DE"), "lang" to listOf("de")), second.query)
        }

    @Test
    fun anUnknownRouteIsANonJson404AWrongMethodIs405() =
        runTest {
            val mock = MockOnlineProxy()
            assertEquals(404, raw(mock, "nope").status)
            assertEquals(405, raw(mock, "client/v1/balance", "DELETE").status)
            assertFailsWith<NotFoundException> { client(mock).orders.recovery(1) }
        }

    // ----- client API -----

    @Test
    fun filtersValuesOfOffersInStockGeoCountryWithMoreThan2CountriesComesAsAnObject() =
        runTest {
            val mock = MockOnlineProxy()
            val client = client(mock)
            assertEquals(
                AvailableFilters(
                    geoCountry = listOf("DE", "US"),
                    geoRegion = listOf("Land Berlin", "New York"),
                    geoCity = listOf(FilterCity("Berlin", "DE"), FilterCity("New York", "US")),
                    geoOperator = listOf(FilterOperator("Vodafone", "DE"), FilterOperator("Verizon", "US")),
                    type = listOf(PRIVATE, SHARED),
                    protocol = listOf(Protocol.HTTP, Protocol.SOCKS5),
                ),
                client.client.filters(),
            )
            mock.addOffer(MockOffer("GB", SHARED, "EE", "London", mapOf(1 to "1.00"), 1, listOf(Protocol.HTTP)))
            val wire = json(raw(mock, "client/v1/filters").body.toString(Charsets.UTF_8))
            assertEquals(
                JsonObject(mapOf("0" to JsonPrimitive("DE"), "2" to JsonPrimitive("US"), "4" to JsonPrimitive("GB"))),
                wire.jsonObject["geo_country"],
            )
            assertEquals(listOf("DE", "US", "GB"), client.client.filters().geoCountry)
            assertEquals(
                listOf("US"),
                client.client
                    .filters(
                        ProxyFilter(type = listOf(SHARED), protocol = listOf(Protocol.SOCKS5)),
                    ).geoCountry,
            )
            mock.setStock("US", SHARED, 0)
            assertEquals(listOf("GB"), client.client.filters(ProxyFilter(type = listOf(SHARED))).geoCountry)
        }

    @Test
    fun tariffsMinimumPricePerPeriodAmongMatchingOffers() =
        runTest {
            val client = client(MockOnlineProxy())
            assertEquals(listOf(Tariff(1, "0.90"), Tariff(7, "5.00"), Tariff(30, "18.00")), client.client.tariffs())
            assertEquals(listOf(Tariff(1, "2.50"), Tariff(7, "12.00"), Tariff(30, "40.00")), client.client.tariffs(de))
            assertEquals(emptyList(), client.client.tariffs(ProxyFilter(geoCountry = listOf("FR"))))
        }

    @Test
    fun orderIs201ProxyStockMinus1BalanceMinusPriceDeterministicToken() =
        runTest {
            val (mock, client, proxy) = withProxy()
            assertEquals(
                Proxy(
                    id = 1,
                    login = "user1",
                    password = "pass1",
                    protocol = Protocol.HTTP,
                    host = "proxy1.mock.invalid",
                    port = 10001,
                    geoCountry = "DE",
                    geoCity = "Berlin",
                    geoOperator = "Vodafone",
                    private = true,
                    rotateIpUrl = "https://onlineproxy.io/api/client/v1/rotate?token=t${"1".padStart(63, '0')}",
                    rotateIpFreq = 0,
                    rotateIpFreqOptions = null,
                    cityRotation = true,
                    rotateCityFreq = 0,
                    startAt = "2026-01-01T00:00:00.000000Z",
                    stopAt = "2026-01-02T00:00:00.000000Z",
                ),
                proxy,
            )
            assertEquals("97.50", mock.balance())
            assertEquals("97.50", client.client.balance().balance)
            assertEquals(1, mock.orders().size)
            val socks = client.client.order(7, "5.00", us.copy(protocol = listOf(Protocol.SOCKS5)))
            assertEquals(Protocol.SOCKS5, socks.protocol)
            assertEquals(false, socks.private)
            assertEquals(false, socks.cityRotation)
        }

    @Test
    fun order422ForInvalidPeriodAndPrice400ForAWrongPriceNoStockOrLowBalance() =
        runTest {
            val mock = MockOnlineProxy(balance = "1.00")
            val client = client(mock)
            val invalid = assertFailsWith<ValidationException> { client.client.order(0, "1") }
            assertEquals(listOf("The selected period is invalid."), invalid.errors["period"])
            val e = assertFailsWith<ValidationException> { client.client.order(1, "") }
            assertEquals("The price field is required.", e.message)
            val wrong = assertFailsWith<ApiException> { client.client.order(1, "2.40", de) }
            assertEquals(400, wrong.status)
            assertEquals("No proxies available to order", wrong.message)
            assertEquals("Low Balance", assertFailsWith<ApiException> { client.client.order(1, "2.50", de) }.message)
            mock.setBalance("100.00")
            mock.setStock("DE", PRIVATE, 0)
            assertEquals(400, assertFailsWith<ApiException> { client.client.order(1, "2.50", de) }.status)
        }

    @Test
    fun aMissingPeriodAndPriceAre422WithBothErrors() =
        runTest {
            val mock = MockOnlineProxy()
            val res = raw(mock, "client/v1/order", "POST", "{}")
            assertEquals(422, res.status)
            val body = json(res.body.toString(Charsets.UTF_8)).jsonObject
            assertEquals(JsonPrimitive("The period field is required. (and 1 more error)"), body["message"])
            assertEquals(setOf("period", "price"), body["errors"]!!.jsonObject.keys)
        }

    @Test
    fun proxiesProxyExpireAdvanceClockActiveVsFinished() =
        runTest {
            val (mock, client, proxy) = withProxy()
            assertEquals(listOf(proxy.id), client.client.proxies().map { it.id })
            assertEquals(emptyList(), client.client.proxies(expired = true))
            mock.advanceClock(86_400)
            assertEquals(emptyList(), client.client.proxies())
            assertEquals(listOf(proxy.id), client.client.proxies(expired = true).map { it.id })
            assertEquals(proxy.id, client.client.proxy(proxy.id).id)
            val e = assertFailsWith<NotFoundException> { client.client.proxy(99) }
            assertEquals("Order not found.", e.message)

            val second = client.client.order(1, "2.50", de)
            mock.expire(second.id)
            assertEquals(emptyList(), client.client.proxies())
            assertFailsWith<IllegalStateException> { mock.expire(99) }
        }

    @Test
    fun updateProxyValuesChange422Above60OrUnsupportedCityRotation400WhenExpired() =
        runTest {
            val (mock, client, proxy) = withProxy()
            val updated = client.client.updateProxy(proxy.id, rotateIpFreq = 5, rotateCityFreq = 2)
            assertEquals(5, updated.rotateIpFreq)
            assertEquals(2, updated.rotateCityFreq)
            val e = assertFailsWith<ValidationException> { client.client.updateProxy(proxy.id, rotateIpFreq = 61) }
            assertEquals(mapOf("rotate_ip_freq" to listOf("The rotate ip freq must not be greater than 60.")), e.errors)
            val shared = client.client.order(1, "0.90", us)
            assertFailsWith<ValidationException> { client.client.updateProxy(shared.id, rotateCityFreq = 8) }
            mock.expire(proxy.id)
            val expired = assertFailsWith<ApiException> { client.client.updateProxy(proxy.id, rotateIpFreq = 0) }
            assertEquals(400, expired.status)
            assertEquals("Proxy expired.", expired.message)
        }

    @Test
    fun rotateCity202AgainWithin180sIs429ThenAllowedAfterAdvanceClock() =
        runTest {
            val (mock, client, proxy) = withProxy()
            client.client.rotateCity(proxy.id)
            mock.advanceClock(30)
            val e = assertFailsWith<RateLimitException> { client.client.rotateCity(proxy.id) }
            assertEquals(150L, e.retryAfter)
            assertEquals("Too many attempts. Try again in 150 seconds.", e.message)
            mock.advanceClock(150)
            client.client.rotateCity(proxy.id)
            val shared = client.client.order(1, "0.90", us)
            assertEquals(400, assertFailsWith<ApiException> { client.client.rotateCity(shared.id) }.status)
        }

    @Test
    fun fingerprintProfilesSetResetUnknownValueSharedProxy() =
        runTest {
            val (_, client, proxy) = withProxy()
            val profiles = client.client.fingerprintProfiles(proxy.id)
            assertNull(profiles.current)
            assertTrue("Linux" in profiles.profiles)
            client.client.setFingerprint(proxy.id, "Linux")
            assertEquals("Linux", client.client.fingerprintProfiles(proxy.id).current)
            val e = assertFailsWith<ValidationException> { client.client.setFingerprint(proxy.id, "BeOS") }
            assertEquals(mapOf("fingerprint" to listOf("Invalid fingerprint value.")), e.errors)
            client.client.setFingerprint(proxy.id, null)
            assertNull(client.client.fingerprintProfiles(proxy.id).current)
            val shared = client.client.order(1, "0.90", us)
            val notSupported = assertFailsWith<ApiException> { client.client.fingerprintProfiles(shared.id) }
            assertEquals(400, notSupported.status)
            assertEquals("Provider doesn't support fingerprint.", notSupported.message)
            assertEquals(400, assertFailsWith<ApiException> { client.client.setFingerprint(shared.id, null) }.status)
            assertEquals(
                422,
                assertFailsWith<ValidationException> { client.client.setFingerprint(shared.id, "Linux") }.status,
            )
        }

    @Test
    fun rotateByToken202429Within120s400UnknownOrExpired422Missing() =
        runTest {
            val (mock, client, proxy) = withProxy()
            val url = proxy.rotateIpUrl!!
            client.client.rotate(url)
            assertNull(mock.requests().last().headers["authorization"])
            mock.advanceClock(119)
            val e = assertFailsWith<RateLimitException> { client.client.rotate(url) }
            assertEquals(1L, e.retryAfter)
            assertEquals("Too many attempts. Try again in 1 seconds.", e.message)
            mock.advanceClock(1)
            client.client.rotate(url)
            val unknown = assertFailsWith<ApiException> { client.client.rotate("u".repeat(64)) }
            assertEquals(400, unknown.status)
            assertEquals("Proxy expired or doesn't exist.", unknown.message)
            val missing = assertFailsWith<ValidationException> { client.client.rotate("") }
            assertEquals(mapOf("token" to listOf("The token field is required.")), missing.errors)
            mock.expire(proxy.id)
            mock.advanceClock(200)
            assertEquals(400, assertFailsWith<ApiException> { client.client.rotate(url) }.status)
        }

    // ----- sale -----

    @Test
    fun catalogSharedThenPrivatePeriods1_7_30NullWhenOutOfStock() =
        runTest {
            val (de, us) = client(MockOnlineProxy()).sale.catalog()
            assertEquals("DE", de.country)
            assertEquals(listOf(CatalogTypePrice(SHARED, null), CatalogTypePrice(PRIVATE, "2.50")), de.types)
            assertEquals(
                listOf(
                    CatalogPeriod(1, listOf(CatalogTypePrice(SHARED, null), CatalogTypePrice(PRIVATE, "2.50"))),
                    CatalogPeriod(7, listOf(CatalogTypePrice(SHARED, null), CatalogTypePrice(PRIVATE, "12.00"))),
                    CatalogPeriod(30, listOf(CatalogTypePrice(SHARED, null), CatalogTypePrice(PRIVATE, "40.00"))),
                ),
                de.periods,
            )
            assertEquals(listOf(CatalogTypePrice(SHARED, "0.90"), CatalogTypePrice(PRIVATE, null)), us.types)
        }

    @Test
    fun poolsOneItemPerPeriodCountryTypeAndPriceWithTheStock() =
        runTest {
            val client = client(MockOnlineProxy())
            assertEquals(listOf(Pool(PoolFilters("DE", PRIVATE), 5, "12.00", 7)), client.sale.pools(de, period = 7))
            assertEquals(6, client.sale.pools().size)
            assertEquals(3, client.sale.pools(ProxyFilter(cityRotation = true)).size)
        }

    @Test
    fun offerCharacteristics400WhenTheStockIsShort422ForABadCount() =
        runTest {
            val client = client(MockOnlineProxy())
            assertEquals(
                Offer(listOf("Berlin"), listOf("Vodafone"), OfferRotate(true, null), listOf("4g"), false, true),
                client.sale.offer(PRIVATE, 1, "2.50", 5),
            )
            assertEquals(400, assertFailsWith<ApiException> { client.sale.offer(PRIVATE, 1, "2.50", 6) }.status)
            val e = assertFailsWith<ValidationException> { client.sale.offer(PRIVATE, 1, "2.50", 11) }
            assertTrue("count" in e.errors)
        }

    @Test
    fun orderManyAtThePoolPrice400ForAnotherPriceOrLowFunds422ForAShowcaseProxy() =
        runTest {
            val mock = MockOnlineProxy(balance = "3.00")
            val client = client(mock)
            val order = client.sale.orderMany(1, "2.50", de)
            assertEquals(1L, order.id)
            assertEquals("2.50", order.price)
            assertEquals("0.75", order.fee)
            assertEquals("1.75", order.income)
            assertEquals("IPv4", order.ipVersion)
            assertEquals("Land Berlin", order.geoRegion)
            assertNull(order.batchOrderId)
            assertEquals("0.50", mock.balance())
            assertEquals(
                "No proxies available to order",
                assertFailsWith<ApiException> { client.sale.orderMany(1, "2.49") }.message,
            )
            assertEquals(
                "Insufficient funds.",
                assertFailsWith<ApiException> { client.sale.orderMany(1, "2.50") }.message,
            )
            val e =
                assertFailsWith<ValidationException> {
                    client.sale.orderMany(1, "2.50", proxyId = 1, referrerShopId = "x")
                }
            assertEquals(listOf("The proxy_id is invalid."), e.errors["proxy_id"])
        }

    @Test
    fun batchOrderAllOrNothingCreatedOrdersCarryBatchOrderId() =
        runTest {
            val mock = MockOnlineProxy()
            val client = client(mock)
            val batch = client.sale.batchOrder(1, "0.90", 3, us)
            assertEquals(1L, batch.id)
            assertEquals(3, batch.count)
            assertEquals("new", batch.status)
            assertEquals("0.90", batch.price)
            assertEquals(listOf("US"), batch.filters.geoCountry)
            assertEquals(emptyList(), batch.filters.type)
            assertEquals(false, batch.filters.cityRotation)
            assertEquals(listOf(1L, 1L, 1L), mock.orders().map { it.batchOrderId })
            assertEquals("97.30", mock.balance())
            assertEquals(400, assertFailsWith<ApiException> { client.sale.batchOrder(1, "0.90", 3) }.status)
            assertEquals(3, mock.orders().size)
            assertEquals(
                listOf(1L, 1L, 1L),
                client.orders
                    .list()
                    .data
                    .map { it.order.batchOrderId },
            )
        }

    @Test
    fun subscribe201IdenticalOne200400WhileInStock429At25() =
        runTest {
            val mock = MockOnlineProxy()
            val client = client(mock)
            val inStock = assertFailsWith<ApiException> { client.sale.subscribe("me@example.com", de) }
            assertEquals(400, inStock.status)
            assertEquals("Proxy in stock", inStock.message)
            mock.setStock("DE", PRIVATE, 0)
            val sub = client.sale.subscribe("me@example.com", de, period = 7)
            assertEquals("me@example.com", sub.email)
            assertEquals(7, sub.period)
            assertNull(sub.satisfiedAt)
            assertEquals(listOf("DE"), sub.filters.geoCountry)
            assertEquals(sub, client.sale.subscribe("me@example.com", de, period = 7))
            for (i in 1 until 25) client.sale.subscribe("u$i@example.com", de)
            val limit = assertFailsWith<RateLimitException> { client.sale.subscribe("last@example.com", de) }
            assertNull(limit.retryAfter)
            assertFailsWith<ValidationException> { client.sale.subscribe("not-an-email") }
        }

    @Test
    fun deferredOrdersCreateWithoutDebitListFilterByStatusAndRecent() =
        runTest {
            val mock = MockOnlineProxy(balance = "0.00")
            val client = client(mock)
            val deferred = client.sale.createDeferredOrder(1, "2.50", de)
            assertEquals("new", deferred.status)
            assertEquals("2.50", deferred.price)
            assertNull(deferred.orderId)
            assertEquals(listOf("DE"), deferred.filters.geoCountry)
            assertEquals("0.00", mock.balance())
            assertEquals(listOf(deferred), client.sale.deferredOrders())
            assertEquals(emptyList(), client.sale.deferredOrders(status = "success"))
            mock.advanceClock(31 * 60)
            assertEquals(emptyList(), client.sale.deferredOrders(recent = true))
            assertEquals(400, assertFailsWith<ApiException> { client.sale.createDeferredOrder(1, "9.99") }.status)
        }

    // ----- orders -----

    @Test
    fun listNewestFirst15PerPageLinksAndMetaFromToFilter() =
        runTest {
            val mock =
                MockOnlineProxy(
                    balance = "1000.00",
                    offers =
                        listOf(
                            MockOffer("DE", PRIVATE, "O2", "Munich", mapOf(1 to "1.00"), 20, listOf(Protocol.HTTP)),
                        ),
                )
            val client = client(mock)
            repeat(16) {
                client.client.order(1, "1.00")
                mock.advanceClock(60)
            }
            val first = client.orders.list()
            assertEquals(15, first.data.size)
            assertEquals(16L, first.data[0].order.id)
            assertEquals(1, first.meta.currentPage)
            assertEquals(2, first.meta.lastPage)
            assertEquals(1, first.meta.from)
            assertEquals(15, first.meta.to)
            assertEquals(16, first.meta.total)
            assertEquals(15, first.meta.perPage)
            assertEquals("https://onlineproxy.io/api/v1/orders/buyer?page=2", first.links.next)
            assertEquals(
                listOf(1L),
                client.orders
                    .list(page = 2)
                    .data
                    .map { it.order.id },
            )
            val empty = client.orders.list(page = 3)
            assertNull(empty.meta.from)
            assertNull(empty.meta.to)
            val window = client.orders.list(from = "2026-01-01T00:01:00Z", to = "2026-01-01T00:02:00Z")
            assertEquals(listOf(3L, 2L), window.data.map { it.order.id })
            val msk = client.orders.list(from = "2026-01-01 03:01:00", to = "2026-01-01 03:02:00")
            assertEquals(listOf(3L, 2L), msk.data.map { it.order.id })
            assertFailsWith<ValidationException> { client.orders.list(from = "yesterday") }
        }

    @Test
    fun updateRotationAndProlongPeriod422ForAnUnavailablePeriod400WhenExpired() =
        runTest {
            val (mock, client, proxy) = withProxy()
            val order = client.orders.update(proxy.id, rotateIpFreq = 10, prolongPeriod = 7)
            assertEquals(10, order.rotateIpFreq)
            assertEquals(7, order.prolongPeriod)
            assertNull(client.orders.update(proxy.id, prolongPeriod = 0).prolongPeriod)
            val e = assertFailsWith<ValidationException> { client.orders.update(proxy.id, prolongPeriod = 14) }
            assertEquals(mapOf("prolong_period" to listOf("The selected renewal period is not available.")), e.errors)
            mock.expire(proxy.id)
            val expired = assertFailsWith<ApiException> { client.orders.update(proxy.id) }
            assertEquals(400, expired.status)
            assertEquals("Proxy expired.", expired.message)
        }

    @Test
    fun rotate202With429Within60sIpRotatedAtSet() =
        runTest {
            val (mock, client, proxy) = withProxy()
            assertEquals(OrderRotation(60), client.orders.rotate(proxy.id))
            mock.advanceClock(59)
            assertEquals(1L, assertFailsWith<RateLimitException> { client.orders.rotate(proxy.id) }.retryAfter)
            mock.advanceClock(1)
            assertEquals(OrderRotation(60), client.orders.rotate(proxy.id))
            assertEquals(
                "2026-01-01T00:01:00.000000Z",
                client.orders
                    .list()
                    .data[0]
                    .order.ipRotatedAt,
            )
        }

    @Test
    fun credentialsExternalIpAndVpnConfig400OnceExpired() =
        runTest {
            val (mock, client, proxy) = withProxy()
            assertEquals(
                Credentials(Protocol.HTTP, "proxy1.mock.invalid", 10001, "user1", "pass1"),
                client.orders.credentials(proxy.id),
            )
            assertEquals(ExternalIp("192.0.2.1"), client.orders.externalIp(proxy.id))
            val vpn = client.orders.vpnConfig(proxy.id)
            assertEquals("text/plain", vpn.contentType)
            assertEquals("config.ovpn", vpn.filename)
            assertTrue(vpn.bytes.toString(Charsets.UTF_8).contains("remote proxy1.mock.invalid"))
            mock.expire(proxy.id)
            val calls: List<suspend () -> Any> =
                listOf(
                    { client.orders.credentials(proxy.id) },
                    { client.orders.externalIp(proxy.id) },
                    { client.orders.vpnConfig(proxy.id) },
                )
            for (call in calls) {
                val e = assertFailsWith<ApiException> { call() }
                assertEquals(400, e.status)
                assertEquals("Order is not on sale", e.message)
            }
            assertFailsWith<NotFoundException> { client.orders.vpnConfig(99) }
        }

    @Test
    fun changeProtocol201WithChanges422ForTheSameProtocol400AfterTwoChanges() =
        runTest {
            val (_, client, proxy) = withProxy()
            val change = client.orders.changeProtocol(proxy.id, Protocol.SOCKS5)
            assertEquals(proxy.id, change.orderId)
            assertEquals(Change(Protocol.HTTP, Protocol.SOCKS5), change.changes.protocol)
            assertEquals(Change(10001, 20001), change.changes.port)
            assertNull(change.changes.login)
            val credentials = client.orders.credentials(proxy.id)
            assertEquals(Protocol.SOCKS5, credentials.protocol)
            assertEquals(20001, credentials.port)
            assertFailsWith<ValidationException> { client.orders.changeProtocol(proxy.id, Protocol.SOCKS5) }
            client.orders.changeProtocol(proxy.id, Protocol.HTTP)
            val e = assertFailsWith<ApiException> { client.orders.changeProtocol(proxy.id, Protocol.SOCKS5) }
            assertEquals(400, e.status)
            assertEquals("Protocol change is not available.", e.message)
        }

    @Test
    fun recoverAndRecoverySuccessAtOnce400ForASharedProxy404UnknownRecovery() =
        runTest {
            val (_, client, proxy) = withProxy()
            val recovery = client.orders.recover(proxy.id, replaceAllowed = true)
            assertEquals(proxy.id, recovery.orderId)
            assertEquals(true, recovery.replaceAllowed)
            assertEquals("success", recovery.status)
            assertEquals(0, recovery.availableIn)
            assertEquals(recovery, client.orders.recovery(recovery.id))
            val e = assertFailsWith<NotFoundException> { client.orders.recovery(999) }
            assertEquals("ProxyRecovery not found.", e.message)
            val shared = client.client.order(1, "0.90", us)
            val notSupported =
                assertFailsWith<ApiException> { client.orders.recover(shared.id, replaceAllowed = false) }
            assertEquals(400, notSupported.status)
            assertEquals("Recovery is not supported.", notSupported.message)
        }

    @Test
    fun feedback201FirstThenAnUpdateKeepsOmittedFields422ForAShortReview() =
        runTest {
            val (mock, client, proxy) = withProxy()
            val created = client.orders.feedback(proxy.id, rating = true)
            assertEquals(proxy.id, created.orderId)
            assertEquals(true, created.rating)
            assertNull(created.review)
            val updated = client.orders.feedback(proxy.id, review = "Works fine")
            assertEquals(created.id, updated.id)
            assertEquals(true, updated.rating)
            assertEquals("Works fine", updated.review)
            assertEquals(200, raw(mock, "v1/orders/${proxy.id}/feedback", "POST", """{"rating":false}""").status)
            assertEquals(
                422,
                assertFailsWith<ValidationException> { client.orders.feedback(proxy.id, review = "no") }.status,
            )
        }

    // ----- account -----

    @Test
    fun paymentNumbersCheckBalancePeriodsFee() =
        runTest {
            val (_, client, _) = withProxy()
            val balances = client.account.payment()
            assertEquals(0, BigDecimal("97.5").compareTo(balances.payment!!.balance))
            assertEquals(0, BigDecimal("2.5").compareTo(balances.payment.spent))
            assertNull(balances.bonus)
            assertEquals(
                BalanceCheck(false, "22.50", "0.00", "0.00", "0.00", "97.50", "0.00"),
                client.account.checkBalance("40.00", 3),
            )
            val enough = client.account.checkBalance("1.00", 2)
            assertEquals(true, enough.enough)
            assertEquals("2.00", enough.balanceUsage)
            assertEquals("95.50", enough.balanceLeft)
            assertFailsWith<ValidationException> { client.account.checkBalance("1.00", 11) }
            assertEquals(listOf(1, 7, 14, 30), client.account.periods())
            val fee = client.account.fee()
            assertEquals(0, BigDecimal(30).compareTo(fee.percent))
            assertEquals("0.30", fee.min)
        }

    // ----- control API -----

    @Test
    fun failNextStatusWithDefaultBodiesAPathFilter429RetryAfter60456Billing200Error() =
        runTest {
            val mock = MockOnlineProxy()
            val client = client(mock)
            mock.failNext(401)
            assertEquals("Unauthenticated.", assertFailsWith<AuthException> { client.client.balance() }.message)
            mock.failNext(404)
            assertFailsWith<NotFoundException> { client.client.balance() }
            mock.failNext(422, """{"message":"Bad.","errors":{"period":["Bad."]}}""")
            assertEquals(
                mapOf("period" to listOf("Bad.")),
                assertFailsWith<ValidationException> { client.client.balance() }.errors,
            )
            mock.failNext(429)
            val limited = assertFailsWith<RateLimitException> { client.client.balance() }
            assertEquals(60L, limited.retryAfter)
            assertEquals("Too Many Attempts.", limited.message)
            mock.failNext(456)
            assertFailsWith<BannedException> { client.client.balance() }
            mock.failNext(400, """{"message":"Nope"}""")
            val nope = assertFailsWith<ApiException> { client.client.balance() }
            assertEquals(400, nope.status)
            assertEquals("Nope", nope.message)

            mock.failNext(200, """{"error":"WARNING_LOW_BALANCE"}""", path = "v1/sale/order")
            assertEquals("100.00", client.client.balance().balance)
            val billing = assertFailsWith<ApiException> { client.sale.orderMany(1, "2.50") }
            assertEquals(ApiException::class, billing::class)
            assertEquals(200, billing.status)
            assertEquals("WARNING_LOW_BALANCE", billing.message)
            assertEquals(emptyList(), mock.orders())
        }

    @Test
    fun failNextTransportANonJsonBodyOnce() =
        runTest {
            val mock = MockOnlineProxy()
            val client = client(mock)
            mock.failNextTransport()
            assertEquals(502, assertFailsWith<TransportException> { client.client.balance() }.status)
            mock.failNextTransport(503, path = "v1/config/fee")
            client.client.balance()
            assertEquals(503, assertFailsWith<TransportException> { client.account.fee() }.status)
            client.account.fee()
        }

    @Test
    fun setBalanceBalanceAddOfferSetStockThrowsForAnUnknownOfferOptionsValidated() =
        runTest {
            val mock = MockOnlineProxy()
            mock.setBalance("0.50")
            assertEquals("0.50", mock.balance())
            assertFailsWith<IllegalArgumentException> { mock.setBalance("1.234") }
            assertFailsWith<IllegalStateException> { mock.setStock("FR", PRIVATE, 1) }
            assertFailsWith<IllegalArgumentException> { mock.advanceClock(-1) }
            assertFailsWith<IllegalArgumentException> { MockOnlineProxy(balance = "x") }
            assertFailsWith<IllegalArgumentException> { mock.failNext(400, "not json") }
            mock.addOffer(MockOffer("FR", SHARED, "Orange", "Paris", mapOf(14 to "0.40"), 1, listOf(Protocol.HTTP)))
            assertEquals(
                listOf(Tariff(14, "0.40")),
                client(mock).client.tariffs(ProxyFilter(geoCountry = listOf("FR"))),
            )
        }

    @Test
    fun clockOptionSetsTheStartResetRestoresBalanceOffersClockAndClearsOrdersAndLogs() =
        runTest {
            val mock = MockOnlineProxy(clock = Instant.parse("2030-05-01T12:00:00Z"))
            val client = client(mock)
            val proxy = client.client.order(7, "12.00", de)
            assertEquals("2030-05-01T12:00:00.000000Z", proxy.startAt)
            assertEquals("2030-05-08T12:00:00.000000Z", proxy.stopAt)
            mock.advanceClock(100)
            mock.failNext(500)
            mock.reset()
            assertEquals(emptyList(), mock.orders())
            assertEquals(emptyList(), mock.requests())
            assertEquals("100.00", mock.balance())
            assertEquals("100.00", client.client.balance().balance)
            val again = client.client.order(7, "12.00", de)
            assertEquals(1L, again.id)
            assertEquals("2030-05-01T12:00:00.000000Z", again.startAt)
        }

    @Test
    fun ordersAreImmutableSnapshots() =
        runTest {
            val (mock, client, proxy) = withProxy()
            val before = mock.orders().single()
            client.orders.update(proxy.id, rotateIpFreq = 5)
            assertEquals(0, before.rotateIpFreq)
            assertEquals(5, mock.orders().single().rotateIpFreq)
            assertEquals(proxy.id, before.id)
        }

    private fun json(text: String) = Json.parseToJsonElement(text)
}
