// Response types. They mirror the schemas of the OnlineProxy OpenAPI specs (`client-v1.yml`, `public-v1.yml`):
// camelCase properties for the server's snake_case fields, nullability as specified. Money stays a decimal string
// (`"2.50"`), dates stay ISO-8601 strings. Status-like fields are strings (their values are listed in the KDoc), so a
// value the server adds later does not break decoding. The `{ data: … }` wrappers of `api/v1` are removed, except for
// the paginated `orders.list()`.
package ru.onlineproxy.kotlin

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.math.BigDecimal

// ----- shared -----

/** Proxy type. */
@Serializable
public enum class ProxyType(
    public val value: String,
) {
    @SerialName("private")
    PRIVATE("private"),

    @SerialName("shared")
    SHARED("shared"),
}

/** Proxy protocol. */
@Serializable
public enum class Protocol(
    public val value: String,
) {
    @SerialName("http")
    HTTP("http"),

    @SerialName("socks5")
    SOCKS5("socks5"),
}

/**
 * Proxy filters. Every list: empty = any value.
 *
 * @property geoCountry countries, uppercase ISO 3166-1 alpha-2 (`geo_country`)
 * @property geoRegion region names (`geo_region`)
 * @property geoCity city names (`geo_city`)
 * @property geoOperator mobile operator names (`geo_operator`)
 * @property cityRotation purchases and `sale.pools` only: `true` — only proxies with city rotation; not sent by
 *   `client.filters` / `client.tariffs`
 */
public data class ProxyFilter(
    val geoCountry: List<String> = emptyList(),
    val geoRegion: List<String> = emptyList(),
    val geoCity: List<String> = emptyList(),
    val geoOperator: List<String> = emptyList(),
    val type: List<ProxyType> = emptyList(),
    val protocol: List<Protocol> = emptyList(),
    val cityRotation: Boolean? = null,
)

/** A city of [AvailableFilters.geoCity]. */
@Serializable
public data class FilterCity(
    @SerialName("geo_city") val geoCity: String,
    @SerialName("geo_country") val geoCountry: String,
)

/** An operator of [AvailableFilters.geoOperator]. */
@Serializable
public data class FilterOperator(
    @SerialName("geo_operator") val geoOperator: String,
    @SerialName("geo_country") val geoCountry: String,
)

/** A change of one attribute: apply [to]. */
@Serializable
public data class Change<T>(
    val from: T,
    val to: T,
)

// ----- client (Client API) -----

/** Account balance: USD, a decimal string, negative when below zero. */
@Serializable
public data class Balance(
    val balance: String,
)

/**
 * `client.filters()`: lists normalized (the server may send any of them as an object with numeric keys).
 *
 * @property geoCountry may contain `null` (a device without a country)
 * @property geoRegion may contain `null` (a device without a region)
 */
@Serializable
public data class AvailableFilters(
    @SerialName("geo_country") @Serializable(with = NullableStringList::class) val geoCountry: List<String?>,
    @SerialName("geo_region") @Serializable(with = NullableStringList::class) val geoRegion: List<String?>,
    @SerialName("geo_city") @Serializable(with = FilterCityList::class) val geoCity: List<FilterCity>,
    @SerialName("geo_operator") @Serializable(with = FilterOperatorList::class) val geoOperator: List<FilterOperator>,
    @Serializable(with = ProxyTypeList::class) val type: List<ProxyType>,
    @Serializable(with = ProtocolList::class) val protocol: List<Protocol>,
)

/**
 * A purchase period with its current minimum price.
 *
 * @property period days
 * @property price pass it unchanged to `client.order`
 */
@Serializable
public data class Tariff(
    val period: Int,
    val price: String,
)

/**
 * A purchased proxy (Client API `ProxyResource`); its [id] is the order id of `client.orders`.
 *
 * @property rotateIpUrl `/rotate` URL with the proxy token; `null` when IP rotation on demand is not supported. Keep
 *   it secret.
 * @property rotateIpFreq automatic IP rotation, minutes (0–60); `0` — off
 * @property rotateIpFreqOptions fixed intervals enforced by the provider; `null` when configurable or unsupported
 * @property rotateCityFreq city rotation, hours: 0, 2, 8, 12 or 24; `0` — off
 */
@Serializable
public data class Proxy(
    val id: Long,
    val login: String? = null,
    val password: String? = null,
    val protocol: Protocol,
    val host: String,
    val port: Int,
    @SerialName("geo_country") val geoCountry: String,
    @SerialName("geo_city") val geoCity: String? = null,
    @SerialName("geo_operator") val geoOperator: String? = null,
    val private: Boolean,
    @SerialName("rotate_ip_url") val rotateIpUrl: String? = null,
    @SerialName("rotate_ip_freq") val rotateIpFreq: Int,
    @SerialName("rotate_ip_freq_options") val rotateIpFreqOptions: List<Int>? = null,
    @SerialName("city_rotation") val cityRotation: Boolean,
    @SerialName("rotate_city_freq") val rotateCityFreq: Int,
    @SerialName("start_at") val startAt: String,
    @SerialName("stop_at") val stopAt: String,
)

/**
 * TCP-fingerprint profiles of a private proxy.
 *
 * @property profiles values accepted by `client.setFingerprint`
 * @property current `null` — the provider default
 */
@Serializable
public data class FingerprintProfiles(
    val profiles: List<String>,
    val current: String? = null,
)

// ----- sale -----

/** Price of one type in [CatalogItem]; [price] is `null` when not in stock. */
@Serializable
public data class CatalogTypePrice(
    val type: ProxyType,
    val price: String? = null,
)

/** Prices of one period (1, 7 or 30 days) in [CatalogItem]. */
@Serializable
public data class CatalogPeriod(
    val period: Int,
    val types: List<CatalogTypePrice>,
)

/**
 * Public price overview of one country.
 *
 * @property types `shared`, then `private`
 * @property periods periods 1, 7, 30 in this order
 */
@Serializable
public data class CatalogItem(
    val country: String,
    val types: List<CatalogTypePrice>,
    val periods: List<CatalogPeriod>,
)

/** Country and type of a [Pool]. */
@Serializable
public data class PoolFilters(
    @SerialName("geo_country") val geoCountry: String,
    val type: ProxyType,
)

/**
 * A sale pool.
 *
 * @property count proxies available at this price
 * @property price pass it unchanged to `sale.orderMany` / `sale.batchOrder`
 * @property period days: 1, 7, 14 or 30
 */
@Serializable
public data class Pool(
    val filters: PoolFilters,
    val count: Int,
    val price: String,
    val period: Int,
)

/** IP rotation of an [Offer]. */
@Serializable
public data class OfferRotate(
    val configurable: Boolean,
    val freq: List<Int>? = null,
)

/**
 * What purchases of a pool would get.
 *
 * @property rotate `null` when unknown
 * @property network `3g`, `4g`, `5g`
 */
@Serializable
public data class Offer(
    @SerialName("geo_city") val geoCity: List<String>,
    @SerialName("geo_operator") val geoOperator: List<String>,
    val rotate: OfferRotate? = null,
    val network: List<String>,
    val vpn: Boolean,
    @SerialName("fingerprint_supported") val fingerprintSupported: Boolean,
)

/** Filters as the server stores them: every key present, an empty list = any. */
@Serializable
public data class SaleFilters(
    @SerialName("geo_country") val geoCountry: List<String> = emptyList(),
    @SerialName("geo_region") val geoRegion: List<String> = emptyList(),
    @SerialName("geo_city") val geoCity: List<String> = emptyList(),
    @SerialName("geo_operator") val geoOperator: List<String> = emptyList(),
    val type: List<ProxyType> = emptyList(),
    val protocol: List<Protocol> = emptyList(),
    @SerialName("city_rotation") val cityRotation: Boolean = false,
)

/**
 * A queued batch purchase.
 *
 * @property status `new` in the create answer; later `in_progress`, `success`, `low_balance`, `out_of_stock`,
 *   `failed`, `expired`, `timeout`
 */
@Serializable
public data class BatchOrder(
    val id: Long,
    @SerialName("user_id") val userId: Long,
    val filters: SaleFilters,
    val period: Int,
    val price: String,
    val count: Int,
    val status: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

/** A stock subscription; [period] `null` = any period. */
@Serializable
public data class Subscription(
    val id: Long,
    @SerialName("user_id") val userId: Long,
    val email: String,
    val filters: SaleFilters,
    val period: Int? = null,
    @SerialName("check_at") val checkAt: String? = null,
    @SerialName("satisfied_at") val satisfiedAt: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

/**
 * A purchase saved to run after a top-up.
 *
 * @property status `new`, `pending`, `success`, `missing`, `low_balance`, `failed`, `expired`
 */
@Serializable
public data class DeferredOrder(
    val id: Long,
    @SerialName("user_id") val userId: Long,
    @SerialName("payment_order_id") val paymentOrderId: Long? = null,
    @SerialName("shop_user_id") val shopUserId: Long? = null,
    @SerialName("proxy_id") val proxyId: Long? = null,
    val filters: SaleFilters,
    val period: Int,
    val price: String,
    @SerialName("test_allow_real") val testAllowReal: Boolean,
    val status: String,
    @SerialName("order_id") val orderId: Long? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

// ----- orders -----

/**
 * An order (`OrderResource`): a bought proxy.
 *
 * @property ipVersion `IPv4` or `IPv6`
 * @property rotateIpToken `null` unless the order supports configurable IP rotation
 * @property rotateCityFreq hours: 0, 2, 8, 12 or 24
 * @property price money fields ([price], [fee], [income], [bonus]) are decimal strings
 * @property prolongPeriod auto-renewal period, days; `null` — off
 * @property prolongStatus `success`, `low_balance`, `missing`, `out_of_stock`, `failed`
 */
@Serializable
public data class Order(
    val id: Long,
    @SerialName("proxy_id") val proxyId: Long,
    @SerialName("user_id") val userId: Long,
    val login: String,
    val password: String,
    val protocol: Protocol,
    val host: String,
    val port: Int,
    @SerialName("ip_version") val ipVersion: String,
    val private: Boolean,
    @SerialName("geo_country") val geoCountry: String,
    @SerialName("geo_region") val geoRegion: String? = null,
    @SerialName("geo_city") val geoCity: String? = null,
    @SerialName("geo_operator") val geoOperator: String? = null,
    @SerialName("rotate_ip_token") val rotateIpToken: String? = null,
    @SerialName("rotate_ip_freq") val rotateIpFreq: Int,
    @SerialName("ip_rotated_at") val ipRotatedAt: String? = null,
    @SerialName("city_rotation") val cityRotation: Boolean,
    @SerialName("rotate_city_freq") val rotateCityFreq: Int,
    @SerialName("city_rotated_at") val cityRotatedAt: String? = null,
    @SerialName("credentials_changed_at") val credentialsChangedAt: String? = null,
    @SerialName("credentials_change_seen_at") val credentialsChangeSeenAt: String? = null,
    val fingerprint: String? = null,
    val price: String,
    val fee: String,
    val income: String,
    val bonus: String? = null,
    @SerialName("prolong_period") val prolongPeriod: Int? = null,
    @SerialName("prolong_status") val prolongStatus: String? = null,
    @SerialName("prolong_order_id") val prolongOrderId: Long? = null,
    val period: Int,
    @SerialName("batch_order_id") val batchOrderId: Long? = null,
    @SerialName("stop_at") val stopAt: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** The proxy of a [BuyerOrder]. */
@Serializable
public data class OrderProxy(
    val id: Long,
    val hostname: String? = null,
)

/**
 * A bonus balance movement.
 *
 * @property type `credit` or `debit`
 * @property createdAt `Y-m-d H:i:s` in UTC+3, not ISO-8601
 */
@Serializable
public data class BonusTransaction(
    val id: Long,
    @SerialName("bonus_id") val bonusId: Long,
    val type: String,
    val kind: String,
    val amount: String,
    val before: String,
    val after: String,
    @SerialName("order_id") val orderId: Long,
    @SerialName("created_at") val createdAt: String,
)

/** Cashback of a [BuyerOrder]. */
@Serializable
public data class Cashback(
    val id: Long,
    @SerialName("order_id") val orderId: Long,
    @Serializable(with = DecimalSerializer::class) val percent: BigDecimal? = null,
    val refund: String,
    @SerialName("write_off") val writeOff: String,
    @SerialName("user_id") val userId: Long? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** An order of `orders.list()`: the [order] plus its loaded relations (one flat JSON object on the wire). */
@Serializable(with = BuyerOrderSerializer::class)
public data class BuyerOrder(
    val order: Order,
    val proxy: OrderProxy,
    val cashback: Cashback? = null,
    val debitBonusTransaction: BonusTransaction? = null,
    val creditBonusTransaction: BonusTransaction? = null,
)

/** Links of a [Page]. */
@Serializable
public data class PageLinks(
    val first: String,
    val last: String,
    val prev: String? = null,
    val next: String? = null,
)

/** One link of [PageMeta.links]. */
@Serializable
public data class PageMetaLink(
    val url: String? = null,
    val label: String,
    val page: Int? = null,
    val active: Boolean,
)

/** Paginator metadata; [from] and [to] are `null` on an empty page. */
@Serializable
public data class PageMeta(
    @SerialName("current_page") val currentPage: Int,
    val from: Int? = null,
    @SerialName("last_page") val lastPage: Int,
    val links: List<PageMetaLink>,
    val path: String,
    @SerialName("per_page") val perPage: Int,
    val to: Int? = null,
    val total: Int,
)

/** A Laravel paginator page. */
@Serializable
public data class Page<T>(
    val data: List<T>,
    val links: PageLinks,
    val meta: PageMeta,
)

/** Answer of `orders.rotate`: seconds until the next rotation is allowed. */
@Serializable
public data class OrderRotation(
    @SerialName("rotate_ip_available_in") val rotateIpAvailableIn: Int,
)

/** Current connection settings of an order. */
@Serializable
public data class Credentials(
    val protocol: Protocol,
    val host: String,
    val port: Int,
    val login: String,
    val password: String,
)

/** The IP (v4 or v6) seen through the proxy. */
@Serializable
public data class ExternalIp(
    val ip: String,
)

/**
 * A downloaded VPN configuration.
 *
 * @property contentType `text/plain` (`.ovpn`) or `application/zip`
 * @property filename from `Content-Disposition`, e.g. `config.ovpn`; `null` when absent
 */
public class VpnConfig(
    public val contentType: String,
    public val filename: String?,
    public val bytes: ByteArray,
) {
    override fun toString(): String = "VpnConfig(contentType=$contentType, filename=$filename, ${bytes.size} bytes)"
}

/** Changed attributes of a [ProtocolChange]; unchanged ones are `null`. */
@Serializable
public data class ProtocolChanges(
    val protocol: Change<Protocol>? = null,
    val login: Change<String>? = null,
    val password: Change<String>? = null,
    val host: Change<String>? = null,
    val port: Change<Int>? = null,
    @SerialName("proxy_id") val proxyId: Change<Long>? = null,
)

/** A protocol change; apply the `to` values of [changes]. */
@Serializable
public data class ProtocolChange(
    val id: Long,
    @SerialName("order_id") val orderId: Long,
    val changes: ProtocolChanges,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

/** Changes of a replaced proxy; unchanged ones are `null`. The server's `[]` (nothing changed) is all `null`. */
@Serializable
public data class ReplaceChanges(
    val login: Change<String>? = null,
    val password: Change<String>? = null,
    val host: Change<String>? = null,
    val port: Change<Int>? = null,
)

/**
 * A proxy recovery.
 *
 * @property state `new`, `precheck`, `reboot`, `postcheck`, `replace`
 * @property reboot `success`, `throttle`, `fail` or `null`
 * @property replace `equipment`, `proxy`, `out_of_stock` or `null`
 * @property replaceChanges `null` unless replaced
 * @property status `success`, `fail`, `expired`; `null` while in progress
 * @property availableIn seconds until the next recovery is allowed
 */
@Serializable
public data class ProxyRecovery(
    val id: Long,
    @SerialName("order_id") val orderId: Long,
    @SerialName("replace_allowed") val replaceAllowed: Boolean,
    val state: String,
    val precheck: Boolean? = null,
    val reboot: String? = null,
    val postcheck: Boolean? = null,
    val replace: String? = null,
    @SerialName("replace_changes") @Serializable(with = ReplaceChangesSerializer::class)
    val replaceChanges: ReplaceChanges? = null,
    val status: String? = null,
    @SerialName("ticket_id") val ticketId: Long? = null,
    @SerialName("available_in") val availableIn: Int,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** Order feedback; [rating] `true` — good, `false` — bad. */
@Serializable
public data class Feedback(
    val id: Long,
    @SerialName("order_id") val orderId: Long,
    val rating: Boolean? = null,
    val review: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

// ----- account -----

/** Money balance record. The amounts are JSON numbers here (the API's exception), kept exact as [BigDecimal]. */
@Serializable
public data class Payment(
    val id: Long,
    @SerialName("id_user") val idUser: Long,
    @Serializable(with = DecimalSerializer::class) val spent: BigDecimal,
    @SerialName("income_usd") @Serializable(with = DecimalSerializer::class) val incomeUsd: BigDecimal,
    @SerialName("income_now") @Serializable(with = DecimalSerializer::class) val incomeNow: BigDecimal,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @Serializable(with = DecimalSerializer::class) val balance: BigDecimal,
)

/** Bonus balance record; [balance] is a decimal string. */
@Serializable
public data class Bonus(
    val id: Long,
    @SerialName("user_id") val userId: Long,
    val balance: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/**
 * Money and bonus balances.
 *
 * @property payment `null` if the user has no balance record
 * @property bonus `null` until the first bonus
 */
@Serializable
public data class Balances(
    val payment: Payment? = null,
    val bonus: Bonus? = null,
)

/** Whether the balances cover a purchase and how it would be paid; amounts are decimal strings. */
@Serializable
public data class BalanceCheck(
    val enough: Boolean,
    val lack: String,
    @SerialName("bonus_usage") val bonusUsage: String,
    @SerialName("bonus_left") val bonusLeft: String,
    @SerialName("bonus_credit") val bonusCredit: String,
    @SerialName("balance_usage") val balanceUsage: String,
    @SerialName("balance_left") val balanceLeft: String,
)

/**
 * Service fee included in catalog prices.
 *
 * @property percent percent of the buyer price (a JSON number)
 * @property min minimum fee and minimum price of one proxy
 */
@Serializable
public data class Fee(
    @Serializable(with = DecimalSerializer::class) val percent: BigDecimal,
    val min: String,
)
