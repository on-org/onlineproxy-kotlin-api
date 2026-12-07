package ru.onlineproxy.kotlin

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Decodes [fixture] and encodes it back: equal JSON means every field of the capture is modelled. */
internal fun <T> assertRoundTrip(
    serializer: KSerializer<T>,
    fixture: JsonElement,
): T {
    val value = json.decodeFromJsonElement(serializer, fixture)
    assertEquals(fixture, json.encodeToJsonElement(serializer, value))
    return value
}

/** `client.client` (Client API) through a fake transport with the captures as answers. */
class ClientApiTest {
    private val proxyJson = Fake.fixtureText("get_api_client_v1_proxies_order_flow_200")
    private val proxy = assertRoundTrip(Proxy.serializer(), Fake.parse(proxyJson))

    @Test
    fun balanceGetMoneyStaysAString() =
        runTest {
            val f = Fake().fixture("get_api_client_v1_balance_200")
            assertEquals(Balance("97.50"), f.client.client.balance())
            assertEquals("GET", f.last().method)
            assertEquals("client/v1/balance", Fake.path(f.last()))
        }

    @Test
    fun filtersListsSentAsObjectsWithNumericKeysBecomeListsInOrder() =
        runTest {
            val f = Fake().fixture("get_api_client_v1_filters_200")
            val filters =
                f.client.client.filters(ProxyFilter(geoCountry = listOf("US", "DE"), type = listOf(ProxyType.PRIVATE)))
            assertEquals("client/v1/filters", Fake.path(f.last()))
            assertEquals(
                listOf("geo_country[]" to "US", "geo_country[]" to "DE", "type[]" to "private"),
                Fake.query(f.last()),
            )
            assertEquals(
                AvailableFilters(
                    geoCountry = listOf("US", "DE", "GB"),
                    geoRegion = listOf("New York", "Land Berlin", "England"),
                    geoCity =
                        listOf(
                            FilterCity("New York", "US"),
                            FilterCity("Berlin", "DE"),
                            FilterCity("London", "GB"),
                        ),
                    geoOperator =
                        listOf(
                            FilterOperator("Verizon", "US"),
                            FilterOperator("Telekom", "DE"),
                            FilterOperator("EE", "GB"),
                        ),
                    type = listOf(ProxyType.PRIVATE, ProxyType.SHARED),
                    protocol = listOf(Protocol.HTTP, Protocol.SOCKS5),
                ),
                filters,
            )
        }

    @Test
    fun filtersPlainArraysAndNullItemsStayAsTheyAreCityRotationIsNotSent() =
        runTest {
            val f =
                Fake().json(
                    """{"geo_country":["RU",null],"geo_region":[],"geo_city":[],"geo_operator":[],""" +
                        """"type":["shared"],"protocol":["http"]}""",
                )
            val filters = f.client.client.filters(ProxyFilter(cityRotation = true))
            assertEquals(listOf("RU", null), filters.geoCountry)
            assertEquals(emptyList(), filters.geoRegion)
            assertEquals(listOf(ProxyType.SHARED), filters.type)
            assertEquals(emptyList(), Fake.query(f.last()))
        }

    @Test
    fun tariffsGetWithFilters() =
        runTest {
            val f = Fake().fixture("get_api_client_v1_tariffs_200")
            val tariffs =
                f.client.client.tariffs(
                    ProxyFilter(geoCountry = listOf("UA"), protocol = listOf(Protocol.HTTP, Protocol.SOCKS5)),
                )
            assertEquals(Tariff(7, "3.25"), tariffs[1])
            assertRoundTrip(ListSerializer(Tariff.serializer()), Fake.fixtureJson("get_api_client_v1_tariffs_200"))
            assertEquals(
                listOf("geo_country[]" to "UA", "protocol[]" to "http", "protocol[]" to "socks5"),
                Fake.query(f.last()),
            )
        }

    @Test
    fun orderPostsAJsonBodyEmptyFiltersOmitted() =
        runTest {
            val f = Fake().json(proxyJson, 201).json(proxyJson, 201)
            val bought =
                f.client.client.order(
                    period = 1,
                    price = "2.50",
                    filters =
                        ProxyFilter(geoCountry = listOf("DE"), type = listOf(ProxyType.PRIVATE), cityRotation = false),
                )
            assertEquals(proxy, bought)
            val call = f.calls[0]
            assertEquals("POST", call.method)
            assertEquals("client/v1/order", Fake.path(call))
            assertEquals("application/json", call.headers["Content-Type"])
            assertEquals(
                Fake.parse(
                    """{"filters":{"geo_country":["DE"],"type":["private"],"city_rotation":false},""" +
                        """"period":1,"price":"2.50"}""",
                ),
                Fake.body(call),
            )
            f.client.client.order(7, "12.00")
            assertEquals(Fake.parse("""{"period":7,"price":"12.00"}"""), Fake.body(f.calls[1]))
        }

    @Test
    fun proxiesGetExpiredAs1Or0OmittedWhenUnset() =
        runTest {
            val f =
                Fake()
                    .fixture("get_api_client_v1_proxies_flow_200")
                    .fixture("get_api_client_v1_proxies_200")
                    .json("[]")
            val list = f.client.client.proxies()
            assertEquals(3122L, list[0].id)
            assertNull(list[0].rotateIpFreqOptions)
            assertEquals(true, list[0].private)
            assertEquals(emptyList(), f.client.client.proxies(expired = true))
            f.client.client.proxies(expired = false)
            assertEquals(
                listOf(emptyList(), listOf("expired" to "1"), listOf("expired" to "0")),
                f.calls.map(Fake::query),
            )
        }

    @Test
    fun proxyGetById404IsNotFound() =
        runTest {
            val f = Fake().json(proxyJson).fixture("get_api_client_v1_proxies_order_404", 404)
            assertEquals(proxy, f.client.client.proxy(3122))
            assertEquals("client/v1/proxies/3122", Fake.path(f.calls[0]))
            assertEquals("Order not found.", assertFailsWith<NotFoundException> { f.client.client.proxy(1) }.message)
        }

    @Test
    fun updateProxyPuts422CarriesErrors() =
        runTest {
            val f =
                Fake()
                    .fixture("put_api_client_v1_proxies_order_flow_200")
                    .fixture("put_api_client_v1_proxies_order_flow_422", 422)
            assertEquals(
                3122L,
                f.client.client
                    .updateProxy(3122, rotateIpFreq = 0, rotateCityFreq = 2)
                    .id,
            )
            assertEquals("PUT", f.calls[0].method)
            assertEquals(Fake.parse("""{"rotate_ip_freq":0,"rotate_city_freq":2}"""), Fake.body(f.calls[0]))
            val e = assertFailsWith<ValidationException> { f.client.client.updateProxy(3122, rotateIpFreq = 61) }
            assertEquals(mapOf("rotate_ip_freq" to listOf("The rotate ip freq must not be greater than 60.")), e.errors)
            assertEquals(Fake.parse("""{"rotate_ip_freq":61}"""), Fake.body(f.calls[1]))
        }

    @Test
    fun rotateCityPostsWithoutABody() =
        runTest {
            val f = Fake().json("""{"message":"Proxy server within the city will be changed soon."}""", 202)
            f.client.client.rotateCity(3122)
            assertEquals("POST", f.last().method)
            assertEquals("client/v1/proxies/3122/rotate-city", Fake.path(f.last()))
            assertNull(f.last().body)
        }

    @Test
    fun fingerprintProfilesGetASharedProxyIs400() =
        runTest {
            val f =
                Fake()
                    .json("""{"profiles":["Windows 7","Linux"],"current":null}""")
                    .fixture("get_api_client_v1_proxies_order_fingerprint-profiles_flow_400", 400)
            assertEquals(
                FingerprintProfiles(listOf("Windows 7", "Linux"), null),
                f.client.client.fingerprintProfiles(5),
            )
            assertEquals("client/v1/proxies/5/fingerprint-profiles", Fake.path(f.calls[0]))
            val e = assertFailsWith<ApiException> { f.client.client.fingerprintProfiles(5) }
            assertEquals(400, e.status)
            assertEquals("Provider doesn't support fingerprint.", e.message)
        }

    @Test
    fun setFingerprintPutsTheValueOrNull() =
        runTest {
            val f = Fake().reply(204, "").reply(204, "")
            f.client.client.setFingerprint(5, "Linux")
            f.client.client.setFingerprint(5, null)
            assertEquals(
                listOf(
                    Triple("PUT", "client/v1/proxies/5/fingerprint", Fake.parse("""{"fingerprint":"Linux"}""")),
                    Triple("PUT", "client/v1/proxies/5/fingerprint", Fake.parse("""{"fingerprint":null}""")),
                ),
                f.calls.map { Triple(it.method, Fake.path(it), Fake.body(it)) },
            )
        }

    @Test
    fun rotateGetsByTokenWithoutABearerTokenAcceptsTheRotateIpUrl() =
        runTest {
            val token = "x".repeat(64)
            val f =
                Fake()
                    .fixture("get_api_client_v1_rotate_flow_202", 202)
                    .fixture("get_api_client_v1_rotate_flow_202", 202)
                    .fixture("get_api_client_v1_rotate_anon_422", 422)
            f.client.client.rotate(token)
            f.client.client.rotate(proxy.rotateIpUrl!!)
            for (call in f.calls) {
                assertEquals("GET", call.method)
                assertEquals("client/v1/rotate", Fake.path(call))
                assertEquals(listOf("token" to token), Fake.query(call))
                assertNull(call.headers["Authorization"])
            }
            assertEquals(422, assertFailsWith<ValidationException> { f.client.client.rotate("") }.status)
            assertEquals(emptyList(), Fake.query(f.calls[2]))
        }
}
