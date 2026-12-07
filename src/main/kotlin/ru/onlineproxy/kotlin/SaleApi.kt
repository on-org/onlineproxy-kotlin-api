package ru.onlineproxy.kotlin

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/** Catalog and purchases (`v1/sale`, `v1/deferred-orders`): `client.sale`. */
public class SaleApi internal constructor(
    private val req: Requester,
) {
    /** Public price overview per country. No token needed. */
    public suspend fun catalog(): List<CatalogItem> =
        req.call("GET", "v1/sale/catalog", ListSerializer(CatalogItem.serializer()), auth = false)

    /** Country codes enabled for the catalog, sorted. No token needed. Not the list of countries in stock. */
    public suspend fun countries(): List<String> =
        req.call("GET", "v1/sale/countries", ListSerializer(String.serializer()), auth = false, data = true)

    /**
     * Sale pools: one item per period, country, type and price, with the stock at that price.
     *
     * @param filter its `cityRotation` (`true` — only offers with city rotation) is sent as `city_rotation`
     * @param period days: 1, 7, 14 or 30; `null` — all
     * @throws ValidationException
     */
    public suspend fun pools(
        filter: ProxyFilter = ProxyFilter(),
        period: Int? = null,
    ): List<Pool> {
        val query =
            query {
                lists(filter)
                param("period", period)
                param("city_rotation", filter.cityRotation)
            }
        return req.call("GET", "v1/sale/pools", ListSerializer(Pool.serializer()), query, data = true)
    }

    /**
     * What [count] purchases of the pool ([type], [period], [price]) would get.
     *
     * @param filters further filters; the type comes from [type], so `filters.type` must be empty
     * @param count 1–10
     * @throws ApiException 400 `No proxies available to order` (no pool at this price, or not enough stock)
     * @throws ValidationException
     */
    public suspend fun offer(
        type: ProxyType,
        period: Int,
        price: String,
        count: Int,
        filters: ProxyFilter = ProxyFilter(),
    ): Offer {
        require(filters.type.isEmpty()) { "offer takes a single type: pass it as `type`, not in filters" }
        val query =
            query {
                lists(filters) { "filters[$it]" }
                param("filters[city_rotation]", filters.cityRotation)
                param("filters[type]", type.value)
                param("period", period)
                param("price", price)
                param("count", count)
            }
        return req.call("GET", "v1/sale/offer", Offer.serializer(), query)
    }

    /**
     * Buys one proxy from the pool with this [period] and [price] (bonus balance first, then money). Synchronous:
     * returns the created order. The name is kept for parity with the other SDKs.
     *
     * @param proxyId showcase purchase of a seller's proxy, together with [referrerShopId]
     * @throws ApiException 400 `Insufficient funds.` / `No proxies available to order`; status 200 for a billing
     *   error (`Payment not found!`)
     * @throws ValidationException
     */
    public suspend fun orderMany(
        period: Int,
        price: String,
        filters: ProxyFilter = ProxyFilter(),
        proxyId: Long? = null,
        referrerShopId: String? = null,
    ): Order =
        req.call(
            "POST",
            "v1/sale/order",
            Order.serializer(),
            body = purchase(filters, period, price, proxyId, referrerShopId),
            data = true,
        )

    /**
     * Queues the purchase of [count] (2–10) proxies from one pool; a background job buys them and the created orders
     * carry `batchOrderId`.
     *
     * @throws ApiException 400 `Insufficient funds.` / `No proxies available to order`; status 200 for a billing error
     * @throws ValidationException
     */
    public suspend fun batchOrder(
        period: Int,
        price: String,
        count: Int,
        filters: ProxyFilter = ProxyFilter(),
    ): BatchOrder {
        val body =
            buildJsonObject {
                opt("filters", filters.toBody())
                opt("period", period)
                opt("price", price)
                opt("count", count)
            }
        return req.call("POST", "v1/sale/batchOrder", BatchOrder.serializer(), body = body, data = true)
    }

    /**
     * E-mail notification once matching proxies are in stock. An identical open subscription is returned as is.
     *
     * @param period days; `null` — any period
     * @throws ApiException 400 `Proxy in stock` (buy instead)
     * @throws RateLimitException at 25 subscriptions (`retryAfter` `null`)
     * @throws ValidationException
     */
    public suspend fun subscribe(
        email: String,
        filters: ProxyFilter = ProxyFilter(),
        period: Int? = null,
    ): Subscription {
        val body =
            buildJsonObject {
                opt("filters", filters.toBody())
                opt("period", period)
                opt("email", email)
            }
        return req.call("POST", "v1/sale/order/subscriptions", Subscription.serializer(), body = body, data = true)
    }

    /**
     * Your deferred orders (not paginated).
     *
     * @param status `new`, `pending`, `success`, `missing`, `low_balance`, `failed`, `expired`
     * @param recent `true` — only those updated within the last 30 minutes
     */
    public suspend fun deferredOrders(
        status: String? = null,
        recent: Boolean? = null,
    ): List<DeferredOrder> {
        val query =
            query {
                param("status", status)
                param("recent", recent)
            }
        return req.call("GET", "v1/deferred-orders", ListSerializer(DeferredOrder.serializer()), query, data = true)
    }

    /**
     * Saves a purchase to run after a balance top-up that references its id. No balance check, no debit now.
     *
     * @throws ApiException 400 `No proxies available to order` (no pool at this price)
     * @throws ValidationException
     */
    public suspend fun createDeferredOrder(
        period: Int,
        price: String,
        filters: ProxyFilter = ProxyFilter(),
        proxyId: Long? = null,
        referrerShopId: String? = null,
    ): DeferredOrder =
        req.call(
            "POST",
            "v1/deferred-orders",
            DeferredOrder.serializer(),
            body = purchase(filters, period, price, proxyId, referrerShopId),
            data = true,
        )

    private fun purchase(
        filters: ProxyFilter,
        period: Int,
        price: String,
        proxyId: Long?,
        referrerShopId: String?,
    ): JsonObject =
        buildJsonObject {
            opt("filters", filters.toBody())
            opt("period", period)
            opt("price", price)
            opt("proxy_id", proxyId)
            opt("referrer_shop_id", referrerShopId)
        }
}
