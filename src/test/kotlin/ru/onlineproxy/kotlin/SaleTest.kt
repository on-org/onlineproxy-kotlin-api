package ru.onlineproxy.kotlin

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `client.sale` through a fake transport with the captures as answers. */
class SaleTest {
    private val orderJson = Fake.fixtureData("put_api_v1_orders_order_flow_200")
    private val order = assertRoundTrip(Order.serializer(), orderJson)
    private val saleFilters =
        """{"geo_country":["DE"],"geo_region":[],"geo_city":[],"geo_operator":[],""" +
            """"type":["private"],"protocol":[],"city_rotation":false}"""

    private fun data(json: String) = """{"data":$json}"""

    @Test
    fun catalogGetsWithoutABearerTokenNoDataWrapper() =
        runTest {
            val f = Fake().fixture("get_api_v1_sale_catalog_anon_200")
            val catalog = f.client.sale.catalog()
            assertEquals(
                assertRoundTrip(
                    ListSerializer(CatalogItem.serializer()),
                    Fake.fixtureJson("get_api_v1_sale_catalog_anon_200"),
                ),
                catalog,
            )
            assertEquals(listOf(1, 7, 30), catalog[0].periods.map { it.period })
            assertEquals("v1/sale/catalog", Fake.path(f.last()))
            assertNull(f.last().headers["Authorization"])
        }

    @Test
    fun countriesGetWithoutATokenUnwrapped() =
        runTest {
            val f = Fake().fixture("get_api_v1_sale_countries_anon_200")
            assertEquals(listOf("AD", "AE", "AF"), f.client.sale.countries())
            assertEquals("v1/sale/countries", Fake.path(f.last()))
            assertNull(f.last().headers["Authorization"])
        }

    @Test
    fun poolsGetWithFiltersPeriodAndCityRotation() =
        runTest {
            val f = Fake().fixture("get_api_v1_sale_pools_200")
            val pools =
                f.client.sale.pools(
                    ProxyFilter(type = listOf(ProxyType.SHARED, ProxyType.PRIVATE), cityRotation = true),
                    period = 1,
                )
            assertEquals(Pool(PoolFilters("US", ProxyType.PRIVATE), 2, "4.00", 1), pools[2])
            assertEquals("Bearer test-key", f.last().headers["Authorization"])
            assertEquals(
                listOf("type[]" to "shared", "type[]" to "private", "period" to "1", "city_rotation" to "1"),
                Fake.query(f.last()),
            )
        }

    @Test
    fun offerGetsFiltersNestedTypeSingle() =
        runTest {
            val f = Fake().fixture("get_api_v1_sale_offer_200")
            val offer = f.client.sale.offer(ProxyType.SHARED, 7, "3.25", 1, ProxyFilter(geoCity = listOf("Kyiv")))
            assertEquals(assertRoundTrip(Offer.serializer(), Fake.fixtureJson("get_api_v1_sale_offer_200")), offer)
            assertEquals(listOf("Kyiv"), offer.geoCity)
            assertEquals(OfferRotate(false, listOf(3)), offer.rotate)
            assertEquals("v1/sale/offer", Fake.path(f.last()))
            assertEquals(
                listOf(
                    "filters[geo_city][]" to "Kyiv",
                    "filters[type]" to "shared",
                    "period" to "7",
                    "price" to "3.25",
                    "count" to "1",
                ),
                Fake.query(f.last()),
            )
        }

    @Test
    fun orderManyPostsAndUnwrapsTheOrder() =
        runTest {
            val f = Fake().json(data(orderJson.toString()), 201).json(data(orderJson.toString()), 201)
            assertEquals(order, f.client.sale.orderMany(1, "2.50", ProxyFilter(geoCountry = listOf("DE"))))
            assertEquals("POST", f.calls[0].method)
            assertEquals("v1/sale/order", Fake.path(f.calls[0]))
            assertEquals(
                Fake.parse("""{"filters":{"geo_country":["DE"]},"period":1,"price":"2.50"}"""),
                Fake.body(f.calls[0]),
            )
            f.client.sale.orderMany(
                7,
                "1.00",
                ProxyFilter(type = listOf(ProxyType.PRIVATE)),
                proxyId = 9,
                referrerShopId = "shop1",
            )
            assertEquals(
                Fake.parse(
                    """{"filters":{"type":["private"]},"period":7,"price":"1.00",""" +
                        """"proxy_id":9,"referrer_shop_id":"shop1"}""",
                ),
                Fake.body(f.calls[1]),
            )
        }

    @Test
    fun batchOrderPosts() =
        runTest {
            val batch =
                """{"id":4,"user_id":1,"filters":$saleFilters,"period":7,"price":"12.00","count":3,""" +
                    """"status":"new","created_at":"x","updated_at":"x"}"""
            val f = Fake().json(data(batch), 201)
            val result = f.client.sale.batchOrder(7, "12.00", 3, ProxyFilter(geoCountry = listOf("DE")))
            assertEquals(Fake.parse(batch), json.encodeToJsonElement(BatchOrder.serializer(), result))
            assertEquals("v1/sale/batchOrder", Fake.path(f.last()))
            assertEquals(
                Fake.parse("""{"filters":{"geo_country":["DE"]},"period":7,"price":"12.00","count":3}"""),
                Fake.body(f.last()),
            )
        }

    @Test
    fun subscribePosts() =
        runTest {
            val sub =
                """{"id":2,"user_id":1,"email":"me@example.com","filters":$saleFilters,""" +
                    """"period":null,"check_at":null,""" +
                    """"satisfied_at":null,"created_at":"x","updated_at":"x"}"""
            val f = Fake().json(data(sub), 201)
            val result = f.client.sale.subscribe("me@example.com", ProxyFilter(geoCountry = listOf("DE")))
            assertEquals(Fake.parse(sub), json.encodeToJsonElement(Subscription.serializer(), result))
            assertEquals("v1/sale/order/subscriptions", Fake.path(f.last()))
            assertEquals(
                Fake.parse("""{"filters":{"geo_country":["DE"]},"email":"me@example.com"}"""),
                Fake.body(f.last()),
            )
        }

    @Test
    fun deferredOrdersGetWithStatusAndRecent() =
        runTest {
            val f = Fake().fixture("get_api_v1_deferred-orders_200").json("""{"data":[]}""")
            assertEquals(emptyList(), f.client.sale.deferredOrders())
            f.client.sale.deferredOrders(status = "pending", recent = true)
            assertEquals("v1/deferred-orders", Fake.path(f.calls[0]))
            assertEquals(listOf(emptyList(), listOf("status" to "pending", "recent" to "1")), f.calls.map(Fake::query))
        }

    @Test
    fun createDeferredOrderPosts() =
        runTest {
            val deferred =
                """{"id":3,"user_id":1,"payment_order_id":null,"shop_user_id":null,"proxy_id":null,""" +
                    """"filters":$saleFilters,"period":1,"price":"2.50","test_allow_real":false,"status":"new",""" +
                    """"order_id":null,"created_at":"x","updated_at":"x"}"""
            val f = Fake().json(data(deferred), 201)
            val result = f.client.sale.createDeferredOrder(1, "2.50")
            assertEquals(Fake.parse(deferred), json.encodeToJsonElement(DeferredOrder.serializer(), result))
            assertEquals("POST", f.last().method)
            assertEquals("v1/deferred-orders", Fake.path(f.last()))
            assertEquals(Fake.parse("""{"period":1,"price":"2.50"}"""), Fake.body(f.last()))
        }
}
