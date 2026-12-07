package ru.onlineproxy.kotlin

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/** Balances and configuration (`v1/user`, `v1/config`): `client.account`. */
public class AccountApi internal constructor(
    private val req: Requester,
) {
    /** Money and bonus balances. The money amounts are JSON numbers here, kept exact as `BigDecimal`. */
    public suspend fun payment(): Balances = req.call("GET", "v1/user/payment", Balances.serializer(), data = true)

    /**
     * Whether the balances cover [count] proxies at [price] each, and how the payment would be split.
     *
     * @param price price of one proxy, USD
     * @param count 1–10
     * @throws ValidationException
     * @throws ApiException status 200 for a billing error (`Payment not found!`)
     */
    public suspend fun checkBalance(
        price: String,
        count: Int,
    ): BalanceCheck {
        val query =
            query {
                param("price", price)
                param("count", count)
            }
        return req.call("GET", "v1/user/payment/check-balance", BalanceCheck.serializer(), query, data = true)
    }

    /** Rental periods, days (deprecated by the server; prefer `sale.pools`). */
    public suspend fun periods(): List<Int> =
        req.call("GET", "v1/config/periods", ListSerializer(Int.serializer()), data = true)

    /** Service fee included in catalog prices: `percent` of the price, at least `min`. */
    public suspend fun fee(): Fee = req.call("GET", "v1/config/fee", Fee.serializer(), data = true)
}
