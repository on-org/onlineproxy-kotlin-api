package ru.onlineproxy.kotlin

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.net.URI
import java.net.URLDecoder

/** Client API (`client/v1`): `client.client`. A proxy here is an order of `client.orders`: the ids are the same. */
public class ClientApi internal constructor(
    private val req: Requester,
) {
    /** Account balance, USD. */
    public suspend fun balance(): Balance = req.call("GET", "client/v1/balance", Balance.serializer())

    /**
     * Filter values of proxies available for purchase under [filter] (its `cityRotation` is not sent). Lists are
     * normalized: the server may send them as objects with numeric keys.
     *
     * @throws ValidationException for malformed filters
     */
    public suspend fun filters(filter: ProxyFilter = ProxyFilter()): AvailableFilters =
        req.call("GET", "client/v1/filters", AvailableFilters.serializer(), query { lists(filter) })

    /** Purchase periods under [filter] with their current minimum price; empty when nothing is available. */
    public suspend fun tariffs(filter: ProxyFilter = ProxyFilter()): List<Tariff> =
        req.call("GET", "client/v1/tariffs", ListSerializer(Tariff.serializer()), query { lists(filter) })

    /**
     * Buys one proxy and charges the balance. Not idempotent: each call buys a new proxy.
     *
     * @param period days, a `period` of [tariffs]
     * @param price must equal the current `price` of [tariffs] for the same filters
     * @param filters the same filters as for [tariffs], plus `cityRotation`
     * @throws ApiException 400 `No proxies available to order` (nothing matches, or not the current price) or
     *   `Low Balance`
     * @throws ValidationException a missing or invalid period or price
     */
    public suspend fun order(
        period: Int,
        price: String,
        filters: ProxyFilter = ProxyFilter(),
    ): Proxy {
        val body =
            buildJsonObject {
                opt("filters", filters.toBody())
                put("period", JsonPrimitive(period))
                put("price", JsonPrimitive(price))
            }
        return req.call("POST", "client/v1/order", Proxy.serializer(), body = body)
    }

    /** Your active proxies, or with `expired = true` the finished ones. No pagination, no guaranteed order. */
    public suspend fun proxies(expired: Boolean? = null): List<Proxy> =
        req.call("GET", "client/v1/proxies", ListSerializer(Proxy.serializer()), query { param("expired", expired) })

    /**
     * One proxy, in any state.
     *
     * @throws NotFoundException unknown id
     */
    public suspend fun proxy(id: Long): Proxy = req.call("GET", "client/v1/proxies/${pathId(id)}", Proxy.serializer())

    /**
     * Changes the automatic IP / city rotation frequency; `0` disables it. Omitted values keep theirs.
     *
     * @param rotateIpFreq minutes, 0–60; non-zero needs `rotateIpUrl`
     * @param rotateCityFreq hours: 0, 2, 8, 12 or 24; non-zero needs `cityRotation`
     * @throws ValidationException out of range or unsupported rotation
     * @throws ApiException 400 `Proxy expired.`
     */
    public suspend fun updateProxy(
        id: Long,
        rotateIpFreq: Int? = null,
        rotateCityFreq: Int? = null,
    ): Proxy {
        val body =
            buildJsonObject {
                opt("rotate_ip_freq", rotateIpFreq)
                opt("rotate_city_freq", rotateCityFreq)
            }
        return req.call("PUT", "client/v1/proxies/${pathId(id)}", Proxy.serializer(), body = body)
    }

    /**
     * Queues a change of the proxy server within the city, once per 180 s per proxy.
     *
     * @throws RateLimitException the cooldown; `retryAfter` holds the seconds left
     * @throws ApiException 400 no city rotation, or not active
     */
    public suspend fun rotateCity(id: Long): Unit = req.unit("POST", "client/v1/proxies/${pathId(id)}/rotate-city")

    /**
     * TCP-fingerprint profiles of a private proxy and the current one.
     *
     * @throws ApiException 400 `Provider doesn't support fingerprint.`
     */
    public suspend fun fingerprintProfiles(id: Long): FingerprintProfiles =
        req.call("GET", "client/v1/proxies/${pathId(id)}/fingerprint-profiles", FingerprintProfiles.serializer())

    /**
     * Sets the TCP-fingerprint profile (one of [fingerprintProfiles]), or resets it to the provider default with
     * `null`.
     *
     * @throws ValidationException `Invalid fingerprint value.`
     */
    public suspend fun setFingerprint(
        id: Long,
        value: String?,
    ): Unit =
        req.unit(
            "PUT",
            "client/v1/proxies/${pathId(id)}/fingerprint",
            body = buildJsonObject { put("fingerprint", value?.let(::JsonPrimitive) ?: JsonNull) },
        )

    /**
     * Queues an IP rotation by the proxy's rotation token, once per 120 s per proxy. Pass the whole `rotateIpUrl` or
     * its `token` value. Sends no `Authorization` header. Returning means queued, not done.
     *
     * @throws RateLimitException the cooldown
     * @throws ApiException 400 `Proxy expired or doesn't exist.`
     * @throws ValidationException a missing or malformed token
     */
    public suspend fun rotate(tokenOrUrl: String) {
        val token = if (URL.containsMatchIn(tokenOrUrl)) tokenOf(tokenOrUrl) else tokenOrUrl
        req.unit("GET", "client/v1/rotate", query { param("token", token) }, auth = false)
    }

    private companion object {
        val URL = Regex("^https?://", RegexOption.IGNORE_CASE)

        fun tokenOf(url: String): String =
            URI
                .create(url)
                .rawQuery
                ?.split('&')
                ?.map { it.split('=', limit = 2) }
                ?.firstOrNull { it[0] == "token" }
                ?.getOrNull(1)
                ?.let { URLDecoder.decode(it, Charsets.UTF_8) }
                .orEmpty()
    }
}
