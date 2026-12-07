package ru.onlineproxy.kotlin.mock

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import ru.onlineproxy.kotlin.Protocol
import ru.onlineproxy.kotlin.ProxyType
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * What the mock sells: one offer per country and type.
 *
 * @param country ISO 3166-1 alpha-2
 * @param region default: the city
 * @param prices period (days) → price of one proxy, `"2.50"`
 * @param cityRotation server rotation within the city; default `true` for private, `false` for shared
 */
public data class MockOffer(
    val country: String,
    val type: ProxyType,
    val operator: String,
    val city: String,
    val prices: Map<Int, String>,
    val stock: Int,
    val protocol: List<Protocol> = listOf(Protocol.HTTP, Protocol.SOCKS5),
    val region: String? = null,
    val cityRotation: Boolean? = null,
)

/**
 * A bought proxy (order) as the mock holds it. Times are seconds since the Unix epoch, money is in cents.
 *
 * @property periods periods of the offer, for `prolong_period` validation
 * @property rotatedByTokenAt last `rotate?token=` (120 s window); [rotatedByOrderAt] `orders/{id}/rotate` (60 s),
 *   [rotatedCityAt] `rotate-city` (180 s)
 */
public data class MockOrder(
    val id: Long,
    val proxyId: Long,
    val country: String,
    val region: String,
    val city: String,
    val operator: String,
    val type: ProxyType,
    val protocol: Protocol,
    val protocols: List<Protocol>,
    val login: String,
    val password: String,
    val host: String,
    val port: Int,
    val token: String,
    val cityRotation: Boolean,
    val rotateIpFreq: Int,
    val rotateCityFreq: Int,
    val fingerprint: String?,
    val price: Long,
    val period: Int,
    val periods: List<Int>,
    val prolongPeriod: Int?,
    val batchOrderId: Long?,
    val startAt: Long,
    val stopAt: Long,
    val updatedAt: Long,
    val rotatedByTokenAt: Long?,
    val rotatedByOrderAt: Long?,
    val rotatedCityAt: Long?,
    val protocolChanges: Int,
)

/**
 * One request the mock received.
 *
 * @property path relative to `/api/`, e.g. `client/v1/balance`, `v1/sale/pools`
 * @property query as sent: repeated keys (`geo_country[]`) keep every value
 * @property body the parsed JSON body, `null` without one
 * @property headers request headers, lowercase names
 */
public data class MockRequest(
    val method: String,
    val path: String,
    val query: Map<String, List<String>>,
    val body: JsonElement?,
    val headers: Map<String, String>,
)

/** A queued failure: the next matching request answers [status] with [body], or a non-JSON body when [transport]. */
internal class MockFailure(
    val path: String?,
    val status: Int,
    val body: String?,
    val transport: Boolean,
)

internal class MockRecovery(
    val id: Long,
    val orderId: Long,
    val replaceAllowed: Boolean,
    val at: Long,
)

internal data class MockFeedback(
    val id: Long,
    val orderId: Long,
    val rating: Boolean?,
    val review: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

internal class MockDeferred(
    val id: Long,
    val filters: JsonObject,
    val period: Int,
    val price: Long,
    val at: Long,
)

internal class MockSubscription(
    val id: Long,
    val email: String,
    val filters: JsonObject,
    val period: Int?,
    val at: Long,
)

internal const val MOCK_USER_ID = 1L
internal val PERIODS = listOf(1, 7, 14, 30)
internal val FINGERPRINTS = listOf("Windows 7", "Windows", "Linux", "MacOS X", "Android", "iOS (low speed!)")

/** `"2.50"` → 250. Only plain decimals with at most 2 fraction digits; anything else is `null`. */
internal fun toCents(money: String?): Long? {
    val m = Regex("^(-?)(\\d+)(?:\\.(\\d{1,2}))?$").find(money ?: return null) ?: return null
    val cents = m.groupValues[2].toLong() * 100 + m.groupValues[3].padEnd(2, '0').toLong()
    return if (m.groupValues[1].isEmpty()) cents else -cents
}

/** 250 → `"2.50"`. */
internal fun fromCents(cents: Long): String {
    val abs = Math.abs(cents)
    return "${if (cents < 0) "-" else ""}${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
}

private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'.000000Z'").withZone(ZoneOffset.UTC)

/** `YYYY-MM-DDTHH:MM:SS.000000Z`, the form the backend sends. */
internal fun iso(seconds: Long): String = ISO.format(Instant.ofEpochSecond(seconds))

/**
 * State of the mock backend: the single owner of everything the fake API remembers — balance, offers, orders (=
 * proxies) with their rotation times and fingerprints, recoveries, deferred orders, subscriptions, feedback, the
 * failure queue, the request log, the id counter and the clock. Handlers read and change it only through this object;
 * [MockOnlineProxy] serializes every access on it.
 *
 * Deterministic: ids, logins, ports and rotation tokens come from one counter; time is the start clock moved only by
 * `advanceClock`. Money is kept in integer cents.
 */
internal class MockState(
    val apiKey: String,
    private val startBalance: Long,
    private val startOffers: List<MockOffer>,
    private val startClock: Long,
) {
    var balance = 0L
    val offers = mutableListOf<MockOffer>()
    val orders = linkedMapOf<Long, MockOrder>()
    val recoveries = linkedMapOf<Long, MockRecovery>()
    val feedback = linkedMapOf<Long, MockFeedback>()
    val deferred = mutableListOf<MockDeferred>()
    val subscriptions = mutableListOf<MockSubscription>()
    val requests = mutableListOf<MockRequest>()
    val failures = mutableListOf<MockFailure>()

    /** Source of every id, login, port and token. */
    private var seq = 0L

    /** Seconds since the Unix epoch. */
    var now = 0L

    init {
        reset()
    }

    fun reset() {
        balance = startBalance
        offers.clear()
        offers.addAll(startOffers)
        orders.clear()
        recoveries.clear()
        feedback.clear()
        deferred.clear()
        subscriptions.clear()
        requests.clear()
        failures.clear()
        seq = 0
        now = startClock
    }

    fun nextId(): Long = ++seq

    /** Removes and returns the first queued failure that applies to [path]. */
    fun takeFailure(path: String): MockFailure? {
        val i = failures.indexOfFirst { it.path == null || it.path == path }
        return if (i < 0) null else failures.removeAt(i)
    }

    /** Whether the order is running now (started, not expired). */
    fun active(order: MockOrder): Boolean = order.stopAt > now

    /** Stores a changed order (orders are immutable snapshots). */
    fun save(order: MockOrder): MockOrder = order.also { orders[it.id] = it }

    /** Buys one proxy of [offer] for [period] at [price] cents: stock −1, balance −price. */
    fun buy(
        offer: MockOffer,
        period: Int,
        price: Long,
        protocol: Protocol,
        batchOrderId: Long? = null,
    ): MockOrder {
        val id = nextId()
        val index = offers.indexOfFirst { it === offer }
        check(index >= 0) { "offer is not on sale" }
        offers[index] = offer.copy(stock = offer.stock - 1)
        balance -= price
        return save(
            MockOrder(
                id = id,
                proxyId = 10_000 + id,
                country = offer.country,
                region = offer.region ?: offer.city,
                city = offer.city,
                operator = offer.operator,
                type = offer.type,
                protocol = protocol,
                protocols = offer.protocol,
                login = "user$id",
                password = "pass$id",
                host = "proxy$id.mock.invalid",
                port = (10_000 + id).toInt(),
                token = "t" + id.toString().padStart(63, '0'),
                cityRotation = offer.cityRotation ?: (offer.type == ProxyType.PRIVATE),
                rotateIpFreq = 0,
                rotateCityFreq = 0,
                fingerprint = null,
                price = price,
                period = period,
                periods = PERIODS.filter { it in offer.prices },
                prolongPeriod = null,
                batchOrderId = batchOrderId,
                startAt = now,
                stopAt = now + period * 86_400L,
                updatedAt = now,
                rotatedByTokenAt = null,
                rotatedByOrderAt = null,
                rotatedCityAt = null,
                protocolChanges = 0,
            ),
        )
    }
}
