package ru.onlineproxy.kotlin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** `client.orders` through a fake transport with the captures as answers. */
class OrdersTest {
    private val recoveryJson =
        """{"id":7,"order_id":3122,"replace_allowed":false,"state":"new",""" +
            """"precheck":null,"reboot":null,"postcheck":null,""" +
            """"replace":null,"replace_changes":null,"status":null,"ticket_id":null,"available_in":0,""" +
            """"created_at":"2026-12-07T11:59:44.000000Z","updated_at":"2026-12-07T11:59:44.000000Z"}"""
    private val recovery = assertRoundTrip(ProxyRecovery.serializer(), Fake.parse(recoveryJson))

    @Test
    fun listGetsTheWholePaginator() =
        runTest {
            val f = Fake().fixture("get_api_v1_orders_buyer_200").fixture("get_api_v1_orders_buyer_200")
            val page = f.client.orders.list()
            assertEquals(
                assertRoundTrip(
                    Page.serializer(BuyerOrder.serializer()),
                    Fake.fixtureJson("get_api_v1_orders_buyer_200"),
                ),
                page,
            )
            assertEquals(3122L, page.data[0].order.id)
            assertEquals(OrderProxy(17836, null), page.data[0].proxy)
            assertNull(page.data[0].cashback)
            assertNull(page.links.next)
            assertEquals("v1/orders/buyer", Fake.path(f.calls[0]))
            f.client.orders.list(from = "2026-12-01T00:00:00Z", to = "2026-12-31T00:00:00Z", page = 2)
            assertEquals(
                listOf(
                    emptyList(),
                    listOf("from" to "2026-12-01T00:00:00Z", "to" to "2026-12-31T00:00:00Z", "page" to "2"),
                ),
                f.calls.map(Fake::query),
            )
        }

    @Test
    fun aBuyerOrderWithCashbackAndBonusTransactionsDecodes() =
        runTest {
            val order = Fake.fixtureData("put_api_v1_orders_order_flow_200")
            val tx =
                """{"id":1,"bonus_id":2,"type":"debit","kind":"order",""" +
                    """"amount":"0.50","before":"1.00","after":"0.50",""" +
                    """"order_id":3122,"created_at":"2026-12-07 14:59:44"}"""
            val extra =
                """"proxy":{"id":17836,"hostname":"h1"},""" +
                    """"cashback":{"id":1,"order_id":3122,"percent":5,"refund":"0.10",""" +
                    """"write_off":"0.00","user_id":288,"created_at":null,"updated_at":null},""" +
                    """"debit_bonus_transaction":$tx,""" +
                    """"credit_bonus_transaction":null"""
            val text = order.toString().dropLast(1) + ",$extra}"
            val buyer = assertRoundTrip(BuyerOrder.serializer(), Fake.parse(text))
            assertEquals(5, buyer.cashback!!.percent!!.toInt())
            assertEquals("debit", buyer.debitBonusTransaction!!.type)
            assertEquals("0.50", buyer.order.bonus)
        }

    @Test
    fun updatePutsAndProlongPeriod0IsSentAsNull() =
        runTest {
            val body = Fake.fixtureText("put_api_v1_orders_order_flow_200")
            val f = Fake().json(body).json(body)
            val order = f.client.orders.update(3122, rotateIpFreq = 5, rotateCityFreq = 0, prolongPeriod = 7)
            val expected = assertRoundTrip(Order.serializer(), Fake.fixtureData("put_api_v1_orders_order_flow_200"))
            assertEquals(expected, order)
            assertEquals("PUT", f.calls[0].method)
            assertEquals("v1/orders/3122", Fake.path(f.calls[0]))
            assertEquals(
                Fake.parse("""{"rotate_ip_freq":5,"rotate_city_freq":0,"prolong_period":7}"""),
                Fake.body(f.calls[0]),
            )
            f.client.orders.update(3122, prolongPeriod = 0)
            assertEquals(Fake.parse("""{"prolong_period":null}"""), Fake.body(f.calls[1]))
        }

    @Test
    fun rotatePostsAndReturnsRotateIpAvailableIn() =
        runTest {
            val f = Fake().fixture("post_api_v1_orders_order_rotate_flow_202", 202)
            assertEquals(OrderRotation(60), f.client.orders.rotate(3122))
            assertEquals("POST", f.last().method)
            assertEquals("v1/orders/3122/rotate", Fake.path(f.last()))
        }

    @Test
    fun credentialsGetUnwrapped404IsNotFound() =
        runTest {
            val f =
                Fake()
                    .fixture("get_api_v1_orders_order_credentials_flow_200")
                    .fixture("get_api_v1_orders_order_credentials_404", 404)
            assertEquals(
                Credentials(Protocol.SOCKS5, "192.0.2.10", 28630, "user123", "pass123"),
                f.client.orders.credentials(3122),
            )
            assertEquals("v1/orders/3122/credentials", Fake.path(f.calls[0]))
            assertFailsWith<NotFoundException> { f.client.orders.credentials(1) }
        }

    @Test
    fun externalIpGets() =
        runTest {
            val f = Fake().json("""{"ip":"203.0.113.10"}""")
            assertEquals(ExternalIp("203.0.113.10"), f.client.orders.externalIp(3122))
            assertEquals("v1/orders/3122/external-ip", Fake.path(f.last()))
        }

    @Test
    fun vpnConfigReturnsContentTypeFileNameAndBytes() =
        runTest {
            val f =
                Fake().reply(
                    200,
                    "client\ndev tun\n",
                    mapOf(
                        "Content-Type" to "text/plain; charset=UTF-8",
                        "Content-Disposition" to "attachment; filename=\"config.ovpn\"",
                    ),
                )
            val file = f.client.orders.vpnConfig(3122)
            assertEquals("v1/orders/3122/vpn-config", Fake.path(f.last()))
            assertEquals("application/json", f.last().headers["Accept"])
            assertEquals("text/plain", file.contentType)
            assertEquals("config.ovpn", file.filename)
            assertEquals("client\ndev tun\n", file.bytes.toString(Charsets.UTF_8))
        }

    @Test
    fun vpnConfigAZipIsReturnedByteForByteAJsonErrorMapsAsUsual() =
        runTest {
            val zip = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0xff.toByte(), 0x00)
            val transport =
                Transport { request ->
                    if (request.uri.path.endsWith("/1/vpn-config")) {
                        TransportResponse(
                            200,
                            zip,
                            mapOf(
                                "Content-Type" to "application/zip",
                                "Content-Disposition" to "attachment; filename=\"ovpn-config.zip\"",
                            ),
                        )
                    } else {
                        TransportResponse(404, Fake.fixtureText("get_api_v1_orders_order_vpn-config_404"))
                    }
                }
            val client = OnlineProxy("k", transport = transport, dispatcher = Dispatchers.Unconfined)
            val file = client.orders.vpnConfig(1)
            assertEquals("application/zip", file.contentType)
            assertEquals("ovpn-config.zip", file.filename)
            assertContentEquals(zip, file.bytes)
            assertEquals("Order not found.", assertFailsWith<NotFoundException> { client.orders.vpnConfig(2) }.message)
        }

    @Test
    fun changeProtocolPostsAbsentChangesAreNull() =
        runTest {
            val change =
                """{"id":1,"order_id":3122,"changes":{"protocol":{"from":"socks5","to":"http"}},""" +
                    """"created_at":"x","updated_at":"x"}"""
            val f = Fake().json("""{"data":$change}""", 201)
            val result = f.client.orders.changeProtocol(3122, Protocol.HTTP)
            assertEquals(Change(Protocol.SOCKS5, Protocol.HTTP), result.changes.protocol)
            assertNull(result.changes.port)
            assertEquals("v1/orders/3122/protocol-change", Fake.path(f.last()))
            assertEquals(Fake.parse("""{"protocol":"http"}"""), Fake.body(f.last()))
        }

    @Test
    fun recoverPosts() =
        runTest {
            val f = Fake().json("""{"data":$recoveryJson}""", 201)
            assertEquals(recovery, f.client.orders.recover(3122, replaceAllowed = false))
            assertEquals("v1/orders/3122/recover", Fake.path(f.last()))
            assertEquals(Fake.parse("""{"replace_allowed":false}"""), Fake.body(f.last()))
        }

    @Test
    fun recoveryGetsReplaceChangesEmptyArrayAndObjectDecode() =
        runTest {
            val replaced =
                recoveryJson.replace(
                    "\"replace_changes\":null",
                    "\"replace_changes\":{\"port\":{\"from\":1,\"to\":2},\"host\":{\"from\":\"a\",\"to\":\"b\"}}",
                )
            val f =
                Fake()
                    .json("""{"data":$recoveryJson}""")
                    .json("""{"data":${recoveryJson.replace("\"replace_changes\":null", "\"replace_changes\":[]")}}""")
                    .json("""{"data":$replaced}""")
            assertEquals(recovery, f.client.orders.recovery(7))
            assertEquals("GET", f.calls[0].method)
            assertEquals("v1/proxy-recoveries/7", Fake.path(f.calls[0]))
            assertEquals(
                ReplaceChanges(),
                f.client.orders
                    .recovery(7)
                    .replaceChanges,
            )
            assertEquals(
                ReplaceChanges(host = Change("a", "b"), port = Change(1, 2)),
                f.client.orders
                    .recovery(7)
                    .replaceChanges,
            )
        }

    @Test
    fun feedbackPosts422FromTheCapture() =
        runTest {
            val fb =
                """{"id":1,"order_id":3122,"rating":true,"review":"Works fine",""" +
                    """"created_at":"x","updated_at":"x"}"""
            val f = Fake().json("""{"data":$fb}""", 201).fixture("post_api_v1_orders_order_feedback_flow_422", 422)
            assertEquals(
                Feedback(1, 3122, true, "Works fine", "x", "x"),
                f.client.orders.feedback(3122, rating = true, review = "Works fine"),
            )
            assertEquals("v1/orders/3122/feedback", Fake.path(f.calls[0]))
            assertEquals(Fake.parse("""{"rating":true,"review":"Works fine"}"""), Fake.body(f.calls[0]))
            val e = assertFailsWith<ValidationException> { f.client.orders.feedback(3122) }
            assertEquals(mapOf("rating" to listOf("The rating field must be true or false.")), e.errors)
            assertEquals(Fake.parse("{}"), Fake.body(f.calls[1]))
        }
}
