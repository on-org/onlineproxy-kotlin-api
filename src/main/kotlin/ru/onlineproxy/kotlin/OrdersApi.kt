package ru.onlineproxy.kotlin

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Bought orders (`v1/orders`, `v1/proxy-recoveries`): `client.orders`. An order id is the proxy id of
 * `client.client`.
 */
public class OrdersApi internal constructor(
    private val req: Requester,
) {
    /**
     * Your orders, newest first, 15 per page. The paginator is returned whole.
     *
     * @param from created at or after; prefer ISO-8601 with an offset (a value without one is read as UTC+3)
     * @param to created at or before
     * @param page from 1
     */
    public suspend fun list(
        from: String? = null,
        to: String? = null,
        page: Int? = null,
    ): Page<BuyerOrder> {
        val query =
            query {
                param("from", from)
                param("to", to)
                param("page", page)
            }
        return req.call("GET", "v1/orders/buyer", Page.serializer(BuyerOrder.serializer()), query)
    }

    /**
     * Changes rotation intervals and auto-renewal; `null` keeps a value.
     *
     * @param rotateIpFreq minutes, 0–60; `0` — off
     * @param rotateCityFreq hours: 0, 2, 8, 12 or 24; `0` — off
     * @param prolongPeriod auto-renewal period, days; `0` turns auto-renewal off (sent as `null`)
     * @throws ValidationException `The selected renewal period is not available.`, `Renewal is not available.`
     * @throws ApiException 400 `Proxy expired.`
     */
    public suspend fun update(
        id: Long,
        rotateIpFreq: Int? = null,
        rotateCityFreq: Int? = null,
        prolongPeriod: Int? = null,
    ): Order {
        val body =
            buildJsonObject {
                opt("rotate_ip_freq", rotateIpFreq)
                opt("rotate_city_freq", rotateCityFreq)
                prolongPeriod?.let { put("prolong_period", if (it == 0) JsonNull else JsonPrimitive(it)) }
            }
        return req.call("PUT", "v1/orders/${pathId(id)}", Order.serializer(), body = body, data = true)
    }

    /**
     * Queues an IP rotation, once per 60 s per order.
     *
     * @throws RateLimitException the cooldown
     * @throws ApiException 400 no IP rotation, or not active
     */
    public suspend fun rotate(id: Long): OrderRotation =
        req.call("POST", "v1/orders/${pathId(id)}/rotate", OrderRotation.serializer())

    /**
     * Current connection settings of an active order (10 requests per minute per user).
     *
     * @throws ApiException 400 `Order is not on sale`
     */
    public suspend fun credentials(id: Long): Credentials =
        req.call("GET", "v1/orders/${pathId(id)}/credentials", Credentials.serializer(), data = true)

    /**
     * The IP address seen through the proxy (can take about 10 s).
     *
     * @throws ApiException 400 not active, IP not determined
     */
    public suspend fun externalIp(id: Long): ExternalIp =
        req.call("GET", "v1/orders/${pathId(id)}/external-ip", ExternalIp.serializer())

    /**
     * Downloads the OpenVPN configuration: `.ovpn` (`text/plain`) or a zip, depending on the provider.
     *
     * @throws ApiException 400 not active or no VPN, 500 an invalid provider answer
     */
    public suspend fun vpnConfig(id: Long): VpnConfig = req.download("v1/orders/${pathId(id)}/vpn-config")

    /**
     * Switches the proxy to another protocol (at most twice per order). Credentials or even the proxy may change:
     * apply the `to` values of `changes`.
     *
     * @throws ApiException 400 `Protocol change is not available.`
     * @throws RateLimitException a change in progress (`retryAfter` `null`)
     */
    public suspend fun changeProtocol(
        id: Long,
        protocol: Protocol,
    ): ProtocolChange =
        req.call(
            "POST",
            "v1/orders/${pathId(id)}/protocol-change",
            ProtocolChange.serializer(),
            body = buildJsonObject { put("protocol", JsonPrimitive(protocol.value)) },
            data = true,
        )

    /**
     * Queues a recovery of a non-working private proxy; poll it with [recovery].
     *
     * @param replaceAllowed allow replacing the equipment or the proxy (changes the credentials) when a reboot does
     *   not help
     * @throws ApiException 400 `Recovery is not supported.` / `Order is not on sale`
     * @throws RateLimitException the previous recovery is not finished, or the reboot interval
     */
    public suspend fun recover(
        id: Long,
        replaceAllowed: Boolean,
    ): ProxyRecovery =
        req.call(
            "POST",
            "v1/orders/${pathId(id)}/recover",
            ProxyRecovery.serializer(),
            body = buildJsonObject { put("replace_allowed", JsonPrimitive(replaceAllowed)) },
            data = true,
        )

    /**
     * A recovery; poll until `status` is not `null`.
     *
     * @throws NotFoundException `ProxyRecovery not found.`
     */
    public suspend fun recovery(recoveryId: Long): ProxyRecovery =
        req.call("GET", "v1/proxy-recoveries/${pathId(recoveryId)}", ProxyRecovery.serializer(), data = true)

    /**
     * Creates the order feedback, or updates it (`null` keeps a value).
     *
     * @param rating `true` — good, `false` — bad
     * @param review 4–255 characters
     * @throws ValidationException
     */
    public suspend fun feedback(
        id: Long,
        rating: Boolean? = null,
        review: String? = null,
    ): Feedback {
        val body =
            buildJsonObject {
                opt("rating", rating)
                opt("review", review)
            }
        return req.call("POST", "v1/orders/${pathId(id)}/feedback", Feedback.serializer(), body = body, data = true)
    }
}
