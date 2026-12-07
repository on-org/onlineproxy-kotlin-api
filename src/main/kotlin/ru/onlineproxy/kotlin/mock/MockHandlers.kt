// The mock's routes: method + path (relative to `/api/`) → handler. A handler gets the state, the request and the
// path ids and returns the HTTP answer the real backend would send. Shapes follow `openapi/*.yml` and the live
// captures; behaviour follows `CONVENTIONS.md` "Backend facts". Auth, queued failures and unknown routes are the
// transport's job (`MockOnlineProxy`), not the handlers'.
package ru.onlineproxy.kotlin.mock

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import ru.onlineproxy.kotlin.BalanceCheck
import ru.onlineproxy.kotlin.Balances
import ru.onlineproxy.kotlin.BatchOrder
import ru.onlineproxy.kotlin.BuyerOrder
import ru.onlineproxy.kotlin.CatalogItem
import ru.onlineproxy.kotlin.CatalogPeriod
import ru.onlineproxy.kotlin.CatalogTypePrice
import ru.onlineproxy.kotlin.Change
import ru.onlineproxy.kotlin.Credentials
import ru.onlineproxy.kotlin.DeferredOrder
import ru.onlineproxy.kotlin.Fee
import ru.onlineproxy.kotlin.Feedback
import ru.onlineproxy.kotlin.FilterCity
import ru.onlineproxy.kotlin.FilterOperator
import ru.onlineproxy.kotlin.FingerprintProfiles
import ru.onlineproxy.kotlin.Offer
import ru.onlineproxy.kotlin.OfferRotate
import ru.onlineproxy.kotlin.Order
import ru.onlineproxy.kotlin.OrderProxy
import ru.onlineproxy.kotlin.OrderRotation
import ru.onlineproxy.kotlin.Page
import ru.onlineproxy.kotlin.PageLinks
import ru.onlineproxy.kotlin.PageMeta
import ru.onlineproxy.kotlin.PageMetaLink
import ru.onlineproxy.kotlin.Payment
import ru.onlineproxy.kotlin.Pool
import ru.onlineproxy.kotlin.PoolFilters
import ru.onlineproxy.kotlin.Protocol
import ru.onlineproxy.kotlin.ProtocolChange
import ru.onlineproxy.kotlin.ProtocolChanges
import ru.onlineproxy.kotlin.Proxy
import ru.onlineproxy.kotlin.ProxyRecovery
import ru.onlineproxy.kotlin.ProxyType
import ru.onlineproxy.kotlin.SaleFilters
import ru.onlineproxy.kotlin.Subscription
import ru.onlineproxy.kotlin.Tariff
import ru.onlineproxy.kotlin.json
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/** An answer: a JSON body, a non-JSON [text] (vpn-config), or neither (204). */
internal class Reply(
    val status: Int,
    val json: JsonElement? = null,
    val text: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

internal class Route(
    val methods: Set<String>,
    val pattern: Regex,
    /** Answers without a bearer token. */
    val public: Boolean = false,
    val handler: (MockState, MockRequest, List<Long>) -> Reply,
)

/** Wire filters, as in request bodies and queries: lists by key (`geo_country`, …) and `city_rotation`. */
private data class WireFilter(
    val lists: Map<String, List<String>> = emptyMap(),
    val cityRotation: Boolean? = null,
) {
    operator fun get(key: String): List<String> = lists[key].orEmpty()
}

private typealias Errors = LinkedHashMap<String, List<String>>

private val LIST_KEYS = listOf("geo_country", "geo_region", "geo_city", "geo_operator", "type", "protocol")
private val CITY_FREQS = listOf(0L, 2L, 8L, 12L, 24L)
private const val MIN_PRICE = 30L
private const val FEE_PERCENT = 30L
private const val PER_PAGE = 15
private const val SITE = "https://onlineproxy.io/api/"
private const val MAX_SUBSCRIPTIONS = 25
private val BOOL_TRUE = listOf("1", "true", "on", "yes")
private val BOOL_ANY = BOOL_TRUE + listOf("0", "false", "off", "no")
private val COUNT_1_10 = (1L..10L).toList()
private val DEFERRED_STATUSES = listOf("new", "pending", "success", "missing", "low_balance", "failed", "expired")
private val PERIODS_LONG = PERIODS.map { it.toLong() }

// ----- replies -----

private fun <T> ok(
    serializer: KSerializer<T>,
    value: T,
    status: Int = 200,
) = Reply(status, json.encodeToJsonElement(serializer, value))

/** `{"data": value}`, the `api/v1` wrapper. */
private fun <T> data(
    serializer: KSerializer<T>,
    value: T,
    status: Int = 200,
) = Reply(status, JsonObject(mapOf("data" to json.encodeToJsonElement(serializer, value))))

private fun message(
    status: Int,
    text: String,
    headers: Map<String, String> = emptyMap(),
) = Reply(status, buildJsonObject { put("message", text) }, headers = headers)

private fun notFound(model: String = "Order") = message(404, "$model not found.")

/** 422 in Laravel's shape: `message` is the first error plus "(and N more errors)". */
private fun invalid(errors: Map<String, List<String>>): Reply {
    val all = errors.values.flatten()
    val more = all.size - 1
    val text =
        if (more >
            0
        ) {
            "${all[0]} (and $more more error${if (more > 1) "s" else ""})"
        } else {
            all.firstOrNull()
                ?: "The given data was invalid."
        }
    val body =
        buildJsonObject {
            put("message", text)
            put("errors", JsonObject(errors.mapValues { (_, v) -> JsonArray(v.map(::JsonPrimitive)) }))
        }
    return Reply(422, body)
}

private fun invalid(
    field: String,
    text: String,
) = invalid(mapOf(field to listOf(text)))

/** 429 for a per-proxy cooldown: remaining seconds in the message and `Retry-After`; `null` when allowed. */
private fun cooldown(
    state: MockState,
    last: Long?,
    window: Long,
): Reply? {
    if (last == null || state.now - last >= window) return null
    val left = window - (state.now - last)
    return message(429, "Too many attempts. Try again in $left seconds.", mapOf("Retry-After" to left.toString()))
}

// ----- request reading -----

private fun bodyOf(req: MockRequest): JsonObject = req.body as? JsonObject ?: JsonObject(emptyMap())

private fun JsonElement?.isAbsent() = this == null || this is JsonNull

private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement?.boolean(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun JsonElement?.integer(): Long? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

/** Values of `key[]` in the query. */
private fun MockRequest.list(key: String): List<String> = query["$key[]"].orEmpty()

private fun MockRequest.one(key: String): String? = query[key]?.firstOrNull()

private fun queryFilter(
    req: MockRequest,
    prefix: String? = null,
): WireFilter {
    val key = { k: String -> if (prefix == null) k else "$prefix[$k]" }
    return WireFilter(LIST_KEYS.associateWith { req.list(key(it)) }.filterValues { it.isNotEmpty() })
}

/** `filters` of a JSON body: 422 errors when a list is not an array of strings. */
private fun bodyFilter(
    body: JsonObject,
    errors: Errors,
): WireFilter {
    val raw = body["filters"]
    if (raw.isAbsent()) return WireFilter()
    if (raw !is JsonObject) {
        errors["filters"] = listOf("The filters field must be an array.")
        return WireFilter()
    }
    val lists = linkedMapOf<String, List<String>>()
    for (k in LIST_KEYS) {
        val v = raw[k]
        if (v.isAbsent()) continue
        val values = (v as? JsonArray)?.map { it.string() }
        if (values == null || values.any { it == null }) {
            errors["filters.$k"] = listOf("The filters.$k field must be an array.")
        } else if (values.isNotEmpty()) {
            lists[k] = values.filterNotNull()
        }
    }
    var cityRotation: Boolean? = null
    val v = raw["city_rotation"]
    if (v != null) {
        val text = (v as? JsonPrimitive)?.content
        when {
            v.boolean() != null -> cityRotation = v.boolean()
            v !is JsonNull && text in BOOL_ANY -> cityRotation = text in BOOL_TRUE
            else -> errors["filters.city_rotation"] = listOf("The filters.city_rotation field must be true or false.")
        }
    }
    return WireFilter(lists, cityRotation)
}

/** Laravel's `integer` + `in` rule on a body or query value. */
private fun intIn(
    value: JsonElement?,
    allowed: List<Long>,
): Long? {
    val n = value.integer() ?: value.string()?.takeIf { Regex("^-?\\d+$").matches(it) }?.toLongOrNull()
    return n?.takeIf { it in allowed }
}

private fun intIn(
    value: String?,
    allowed: List<Long>,
) = intIn(value?.let(::JsonPrimitive), allowed)

/** A money string from the body (a JSON number is rejected) or the query: positive, ≤ 999999.99, cents. */
private fun price(
    value: JsonElement?,
    errors: Errors,
): Long {
    if (value.isAbsent() || value.string() == "") {
        errors["price"] = listOf("The price field is required.")
        return 0
    }
    val cents = value.string()?.takeIf { Regex("^\\d+(\\.\\d{1,2})?$").matches(it) }?.let(::toCents)
    if (cents == null || cents <= 0 || cents > 99_999_999) {
        errors["price"] = listOf("The price field format is invalid.")
        return 0
    }
    return cents
}

private fun price(
    value: String?,
    errors: Errors,
) = price(value?.let(::JsonPrimitive), errors)

private fun period(
    value: JsonElement?,
    errors: Errors,
    required: Boolean = true,
): Int? {
    if (value.isAbsent() || value.string() == "") {
        if (required) errors["period"] = listOf("The period field is required.")
        return null
    }
    val p = intIn(value, PERIODS_LONG)
    if (p == null) errors["period"] = listOf("The selected period is invalid.")
    return p?.toInt()
}

private fun period(
    value: String?,
    errors: Errors,
    required: Boolean = true,
) = period(value?.let(::JsonPrimitive), errors, required)

// ----- catalog -----

private fun MockOffer.region() = region ?: city

private fun MockOffer.hasCityRotation() = cityRotation ?: (type == ProxyType.PRIVATE)

private fun matches(
    offer: MockOffer,
    f: WireFilter,
): Boolean {
    fun has(
        key: String,
        value: String,
    ) = f[key].isEmpty() || value in f[key]
    return has("geo_country", offer.country) &&
        has("geo_region", offer.region()) &&
        has("geo_city", offer.city) &&
        has("geo_operator", offer.operator) &&
        has("type", offer.type.value) &&
        (f["protocol"].isEmpty() || offer.protocol.any { it.value in f["protocol"] }) &&
        (f.cityRotation != true || offer.hasCityRotation())
}

private fun inStock(
    state: MockState,
    f: WireFilter,
) = state.offers.filter { it.stock > 0 && matches(it, f) }

private fun offerPrice(
    offer: MockOffer,
    p: Int,
): Long? = toCents(offer.prices[p])

/** Minimum price of [p] among [offers], cents; `null` when none sells it. */
private fun minPrice(
    offers: List<MockOffer>,
    p: Int,
): Long? = offers.mapNotNull { offerPrice(it, p) }.minOrNull()

/** The protocol a purchase gets: the first one of the offer the filter allows. */
private fun pickProtocol(
    offer: MockOffer,
    f: WireFilter,
): Protocol =
    offer.protocol.firstOrNull { f["protocol"].isEmpty() || it.value in f["protocol"] } ?: offer.protocol.firstOrNull()
        ?: Protocol.HTTP

private fun saleFilters(f: WireFilter) =
    SaleFilters(
        geoCountry = f["geo_country"],
        geoRegion = f["geo_region"],
        geoCity = f["geo_city"],
        geoOperator = f["geo_operator"],
        type = f["type"].mapNotNull { t -> ProxyType.entries.firstOrNull { it.value == t } },
        protocol = f["protocol"].mapNotNull { p -> Protocol.entries.firstOrNull { it.value == p } },
        cityRotation = f.cityRotation ?: false,
    )

// ----- views -----

private fun proxyView(o: MockOrder) =
    Proxy(
        id = o.id,
        login = o.login,
        password = o.password,
        protocol = o.protocol,
        host = o.host,
        port = o.port,
        geoCountry = o.country,
        geoCity = o.city,
        geoOperator = o.operator,
        private = o.type == ProxyType.PRIVATE,
        rotateIpUrl = "${SITE}client/v1/rotate?token=${o.token}",
        rotateIpFreq = o.rotateIpFreq,
        rotateIpFreqOptions = null,
        cityRotation = o.cityRotation,
        rotateCityFreq = o.rotateCityFreq,
        startAt = iso(o.startAt),
        stopAt = iso(o.stopAt),
    )

private fun orderView(o: MockOrder): Order {
    val fee = maxOf(MIN_PRICE, Math.round(o.price * FEE_PERCENT / 100.0))
    val rotatedAt = listOfNotNull(o.rotatedByTokenAt, o.rotatedByOrderAt).maxOrNull()
    return Order(
        id = o.id,
        proxyId = o.proxyId,
        userId = MOCK_USER_ID,
        login = o.login,
        password = o.password,
        protocol = o.protocol,
        host = o.host,
        port = o.port,
        ipVersion = "IPv4",
        private = o.type == ProxyType.PRIVATE,
        geoCountry = o.country,
        geoRegion = o.region,
        geoCity = o.city,
        geoOperator = o.operator,
        rotateIpToken = o.token,
        rotateIpFreq = o.rotateIpFreq,
        ipRotatedAt = rotatedAt?.let(::iso),
        cityRotation = o.cityRotation,
        rotateCityFreq = o.rotateCityFreq,
        cityRotatedAt = o.rotatedCityAt?.let(::iso),
        credentialsChangedAt = null,
        credentialsChangeSeenAt = null,
        fingerprint = o.fingerprint,
        price = fromCents(o.price),
        fee = fromCents(fee),
        income = fromCents(o.price - fee),
        bonus = null,
        prolongPeriod = o.prolongPeriod,
        prolongStatus = null,
        prolongOrderId = null,
        period = o.period,
        batchOrderId = o.batchOrderId,
        stopAt = iso(o.stopAt),
        createdAt = iso(o.startAt),
        updatedAt = iso(o.updatedAt),
    )
}

private fun buyerOrderView(o: MockOrder) = BuyerOrder(orderView(o), OrderProxy(o.proxyId, null))

// ----- client API -----

private fun filters(
    state: MockState,
    req: MockRequest,
): Reply {
    val offers = inStock(state, queryFilter(req))
    val countries = offers.map { it.country }.distinct()
    // The backend de-duplicates with array_unique and keeps the keys: reproduce the object form for > 2 countries.
    val geoCountry =
        if (countries.size > 2) {
            JsonObject(countries.withIndex().associate { (i, c) -> (i * 2).toString() to JsonPrimitive(c) })
        } else {
            JsonArray(countries.map(::JsonPrimitive))
        }

    fun <T> list(
        serializer: KSerializer<T>,
        values: List<T>,
    ) = json.encodeToJsonElement(ListSerializer(serializer), values.distinct())
    return Reply(
        200,
        buildJsonObject {
            put("geo_country", geoCountry)
            put("geo_region", list(String.serializer(), offers.map { it.region() }))
            put("geo_city", list(FilterCity.serializer(), offers.map { FilterCity(it.city, it.country) }))
            put(
                "geo_operator",
                list(FilterOperator.serializer(), offers.map { FilterOperator(it.operator, it.country) }),
            )
            put("type", list(ProxyType.serializer(), offers.map { it.type }))
            put("protocol", list(Protocol.serializer(), offers.flatMap { it.protocol }))
        },
    )
}

private fun tariffs(
    state: MockState,
    req: MockRequest,
): Reply {
    val offers = inStock(state, queryFilter(req))
    val items = PERIODS.mapNotNull { p -> minPrice(offers, p)?.let { Tariff(p, fromCents(it)) } }
    return ok(ListSerializer(Tariff.serializer()), items)
}

private fun order(
    state: MockState,
    req: MockRequest,
): Reply {
    val body = bodyOf(req)
    val errors = Errors()
    val f = bodyFilter(body, errors)
    val p = period(body["period"], errors)
    val cents = price(body["price"], errors)
    if (errors.isNotEmpty()) return invalid(errors)

    val offers = inStock(state, f)
    val min = minPrice(offers, p!!)
    val offer = offers.firstOrNull { offerPrice(it, p) == min }
    if (offer == null || min != cents) return message(400, "No proxies available to order")
    if (state.balance < cents) return message(400, "Low Balance")
    return ok(Proxy.serializer(), proxyView(state.buy(offer, p, cents, pickProtocol(offer, f))), 201)
}

private fun proxies(
    state: MockState,
    req: MockRequest,
): Reply {
    val expired = req.one("expired")
    if (expired != null && expired != "0" &&
        expired != "1"
    ) {
        return invalid("expired", "The selected expired is invalid.")
    }
    val list = state.orders.values.filter { if (expired == "1") !state.active(it) else state.active(it) }
    return ok(ListSerializer(Proxy.serializer()), list.map(::proxyView))
}

private fun validateFreqs(
    o: MockOrder,
    body: JsonObject,
    errors: Errors,
) {
    val ipFreq = body["rotate_ip_freq"]
    if (ipFreq != null) {
        val n = ipFreq.integer()
        when {
            n == null -> errors["rotate_ip_freq"] = listOf("The rotate ip freq field must be an integer.")
            n > 60 -> errors["rotate_ip_freq"] = listOf("The rotate ip freq must not be greater than 60.")
            n < 0 -> errors["rotate_ip_freq"] = listOf("The rotate ip freq must be at least 0.")
        }
    }
    val cityFreq = body["rotate_city_freq"]
    if (cityFreq != null) {
        val n = intIn(cityFreq, CITY_FREQS)
        when {
            n == null -> {
                errors["rotate_city_freq"] = listOf("The selected rotate city freq is invalid.")
            }

            n != 0L && !o.cityRotation -> {
                errors["rotate_city_freq"] = listOf("Proxy does not support server rotation within the city.")
            }
        }
    }
}

private fun applyFreqs(
    state: MockState,
    o: MockOrder,
    body: JsonObject,
): MockOrder =
    o.copy(
        rotateIpFreq = body["rotate_ip_freq"]?.integer()?.toInt() ?: o.rotateIpFreq,
        rotateCityFreq = body["rotate_city_freq"]?.let { intIn(it, CITY_FREQS) }?.toInt() ?: o.rotateCityFreq,
        updatedAt = state.now,
    )

private fun updateProxy(
    state: MockState,
    req: MockRequest,
    o: MockOrder,
): Reply {
    val body = bodyOf(req)
    val errors = Errors()
    validateFreqs(o, body, errors)
    if (errors.isNotEmpty()) return invalid(errors)
    if (!state.active(o)) return message(400, "Proxy expired.")
    return ok(Proxy.serializer(), proxyView(state.save(applyFreqs(state, o, body))))
}

private fun rotateCity(
    state: MockState,
    o: MockOrder,
): Reply {
    if (!o.cityRotation) return message(400, "Proxy does not support server rotation within the city.")
    if (!state.active(o)) return message(400, "Order is not on sale")
    cooldown(state, o.rotatedCityAt, 180)?.let { return it }
    state.save(o.copy(rotatedCityAt = state.now))
    return message(202, "Proxy server within the city will be changed soon.")
}

private fun fingerprintProfiles(o: MockOrder): Reply {
    if (o.type != ProxyType.PRIVATE) return message(400, "Provider doesn't support fingerprint.")
    return ok(FingerprintProfiles.serializer(), FingerprintProfiles(FINGERPRINTS, o.fingerprint))
}

private fun setFingerprint(
    state: MockState,
    req: MockRequest,
    o: MockOrder,
): Reply {
    val body = bodyOf(req)
    if ("fingerprint" !in body) return invalid("fingerprint", "The fingerprint field must be present.")
    val value = body["fingerprint"]
    if (o.type != ProxyType.PRIVATE) {
        return if (value is JsonNull) {
            message(400, "Provider doesn't support fingerprint.")
        } else {
            invalid("fingerprint", "Provider doesn't support fingerprint.")
        }
    }
    val profile = value.string()
    if (value !is JsonNull && (profile == null || profile !in FINGERPRINTS)) {
        return invalid("fingerprint", "Invalid fingerprint value.")
    }
    if (!state.active(o)) return message(400, "Order is not on sale")
    state.save(o.copy(fingerprint = profile, updatedAt = state.now))
    return Reply(204)
}

private fun rotateByToken(
    state: MockState,
    req: MockRequest,
): Reply {
    val fromBody = bodyOf(req)["token"]
    val token: JsonElement? = if (fromBody.isAbsent()) req.one("token")?.let(::JsonPrimitive) else fromBody
    if (token.isAbsent() || token.string() == "") return invalid("token", "The token field is required.")
    val text = token.string() ?: return invalid("token", "The token field must be a string.")
    if (text.length != 64) return invalid("token", "The token field must be 64 characters.")
    val o = state.orders.values.firstOrNull { it.token == text }
    if (o == null || !state.active(o)) return message(400, "Proxy expired or doesn't exist.")
    cooldown(state, o.rotatedByTokenAt, 120)?.let { return it }
    state.save(o.copy(rotatedByTokenAt = state.now))
    return message(202, "Proxy IP-address will be rotated soon.")
}

// ----- sale -----

private fun catalog(state: MockState): Reply {
    val types = listOf(ProxyType.SHARED, ProxyType.PRIVATE)

    fun priceOf(
        country: String,
        type: ProxyType,
        periods: List<Int>,
    ): String? {
        val offers = state.offers.filter { it.country == country && it.type == type && it.stock > 0 }
        return periods.mapNotNull { minPrice(offers, it) }.minOrNull()?.let(::fromCents)
    }
    val items =
        state.offers.map { it.country }.distinct().map { country ->
            CatalogItem(
                country = country,
                types = types.map { CatalogTypePrice(it, priceOf(country, it, listOf(1, 7, 30))) },
                periods =
                    listOf(1, 7, 30).map { p ->
                        CatalogPeriod(p, types.map { CatalogTypePrice(it, priceOf(country, it, listOf(p))) })
                    },
            )
        }
    return ok(ListSerializer(CatalogItem.serializer()), items)
}

private fun pools(
    state: MockState,
    req: MockRequest,
): Reply {
    val errors = Errors()
    val p = period(req.one("period"), errors, required = false)
    val rotation = req.one("city_rotation")
    if (rotation != null && rotation !in BOOL_ANY) {
        errors["city_rotation"] = listOf("The city rotation field must be true or false.")
    }
    if (errors.isNotEmpty()) return invalid(errors)
    val f = queryFilter(req).copy(cityRotation = rotation != null && rotation in BOOL_TRUE)
    val items = mutableListOf<Pool>()
    for (per in if (p == null) PERIODS else listOf(p)) {
        for (o in inStock(state, f)) {
            val cents = offerPrice(o, per) ?: continue
            val i =
                items.indexOfFirst {
                    it.period == per &&
                        it.filters.geoCountry == o.country &&
                        it.filters.type == o.type &&
                        it.price == fromCents(cents)
                }
            if (i >= 0) {
                items[i] = items[i].copy(count = items[i].count + o.stock)
            } else {
                items += Pool(PoolFilters(o.country, o.type), o.stock, fromCents(cents), per)
            }
        }
    }
    return data(ListSerializer(Pool.serializer()), items)
}

/** In-stock offers of the pool with exactly [cents] for [p]. */
private fun pool(
    state: MockState,
    f: WireFilter,
    p: Int,
    cents: Long,
): List<MockOffer> = inStock(state, f).filter { offerPrice(it, p) == cents }

private fun offer(
    state: MockState,
    req: MockRequest,
): Reply {
    val errors = Errors()
    val type = req.one("filters[type]")
    if (type.isNullOrEmpty()) {
        errors["filters.type"] = listOf("The filters.type field is required.")
    } else if (type != "private" && type != "shared") {
        errors["filters.type"] = listOf("The selected filters.type is invalid.")
    }
    val p = period(req.one("period"), errors)
    val cents = price(req.one("price"), errors)
    val countRaw = req.one("count")
    val count = intIn(countRaw, COUNT_1_10)
    if (countRaw == null) {
        errors["count"] = listOf("The count field is required.")
    } else if (count == null) {
        errors["count"] = listOf("The count field must be between 1 and 10.")
    }
    if (errors.isNotEmpty()) return invalid(errors)

    val rotation = req.one("filters[city_rotation]")
    val base = queryFilter(req, "filters")
    val f = WireFilter(base.lists + ("type" to listOf(type!!)), rotation != null && rotation in BOOL_TRUE)
    val offers = pool(state, f, p!!, cents)
    if (offers.sumOf { it.stock } < count!!) return message(400, "No proxies available to order")
    val isPrivate = type == "private"
    return ok(
        Offer.serializer(),
        Offer(
            geoCity = offers.map { it.city }.distinct(),
            geoOperator = offers.map { it.operator }.distinct(),
            rotate = if (isPrivate) OfferRotate(true, null) else OfferRotate(false, listOf(5, 10, 15)),
            network = listOf("4g"),
            vpn = false,
            fingerprintSupported = isPrivate,
        ),
    )
}

/** Body of `sale/order` and `deferred-orders`: filters, period, price, showcase ids. */
private class SaleBody(
    val f: WireFilter,
    val p: Int?,
    val cents: Long,
    val errors: Errors,
)

private fun saleBody(req: MockRequest): SaleBody {
    val body = bodyOf(req)
    val errors = Errors()
    val f = bodyFilter(body, errors)
    val p = period(body["period"], errors)
    val cents = price(body["price"], errors)
    val hasProxy = !body["proxy_id"].isAbsent()
    val hasShop = !body["referrer_shop_id"].isAbsent()
    if (hasProxy && !hasShop) {
        errors["referrer_shop_id"] = listOf("The referrer shop id field is required when proxy id is present.")
    }
    if (hasShop && !hasProxy) {
        errors["proxy_id"] = listOf("The proxy id field is required when referrer shop id is present.")
    }
    // Showcases are not modelled: no proxy belongs to a seller.
    if (hasProxy && hasShop) errors["proxy_id"] = listOf("The proxy_id is invalid.")
    return SaleBody(f, p, cents, errors)
}

private fun saleOrder(
    state: MockState,
    req: MockRequest,
): Reply {
    val b = saleBody(req)
    if (b.errors.isNotEmpty()) return invalid(b.errors)
    val offer = pool(state, b.f, b.p!!, b.cents).firstOrNull()
    if (offer == null || b.cents < MIN_PRICE) return message(400, "No proxies available to order")
    if (state.balance < b.cents) return message(400, "Insufficient funds.")
    return data(Order.serializer(), orderView(state.buy(offer, b.p, b.cents, pickProtocol(offer, b.f))), 201)
}

private fun batchOrder(
    state: MockState,
    req: MockRequest,
): Reply {
    val body = bodyOf(req)
    val errors = Errors()
    val f = bodyFilter(body, errors)
    val p = period(body["period"], errors)
    val cents = price(body["price"], errors)
    val count = intIn(body["count"], (2L..10L).toList())
    if (body["count"] == null) {
        errors["count"] = listOf("The count field is required.")
    } else if (count == null) {
        errors["count"] = listOf("The count field must be between 2 and 10.")
    }
    if (errors.isNotEmpty()) return invalid(errors)

    if (pool(state, f, p!!, cents).sumOf { it.stock } < count!! || cents < MIN_PRICE) {
        return message(400, "No proxies available to order")
    }
    if (state.balance < cents * count) return message(400, "Insufficient funds.")
    // The real job runs in the background; the mock buys all `count` at once (all or nothing).
    val id = state.nextId()
    repeat(count.toInt()) {
        val o = pool(state, f, p, cents).first()
        state.buy(o, p, cents, pickProtocol(o, f), id)
    }
    val batch =
        BatchOrder(
            id = id,
            userId = MOCK_USER_ID,
            filters = saleFilters(f),
            period = p,
            price = fromCents(cents),
            count = count.toInt(),
            status = "new",
            createdAt = iso(state.now),
            updatedAt = iso(state.now),
        )
    return data(BatchOrder.serializer(), batch, 201)
}

private fun subscriptionView(s: MockSubscription) =
    Subscription(
        id = s.id,
        userId = MOCK_USER_ID,
        email = s.email,
        filters = json.decodeFromJsonElement(SaleFilters.serializer(), s.filters),
        period = s.period,
        checkAt = null,
        satisfiedAt = null,
        createdAt = iso(s.at),
        updatedAt = iso(s.at),
    )

private fun subscribe(
    state: MockState,
    req: MockRequest,
): Reply {
    val body = bodyOf(req)
    val errors = Errors()
    val f = bodyFilter(body, errors)
    val p = period(body["period"], errors, required = false)
    val email = body["email"]
    if (email.isAbsent() || email.string() == "") {
        errors["email"] = listOf("The email field is required.")
    } else if (email.string()?.let { Regex("^[^@\\s]+@[^@\\s]+$").matches(it) } != true) {
        errors["email"] = listOf("The email field must be a valid email address.")
    }
    if (errors.isNotEmpty()) return invalid(errors)

    val stocked = inStock(state, f).any { if (p == null) it.prices.isNotEmpty() else offerPrice(it, p) != null }
    if (stocked) return message(400, "Proxy in stock")
    val filters = json.encodeToJsonElement(SaleFilters.serializer(), saleFilters(f)) as JsonObject
    val address = email.string()!!
    val same = state.subscriptions.firstOrNull { it.email == address && it.period == p && it.filters == filters }
    if (same != null) return data(Subscription.serializer(), subscriptionView(same))
    if (state.subscriptions.size >= MAX_SUBSCRIPTIONS) {
        return message(429, "The limit of 25 active subscriptions has been reached")
    }
    val sub = MockSubscription(state.nextId(), address, filters, p, state.now)
    state.subscriptions += sub
    return data(Subscription.serializer(), subscriptionView(sub), 201)
}

private fun deferredView(d: MockDeferred) =
    DeferredOrder(
        id = d.id,
        userId = MOCK_USER_ID,
        paymentOrderId = null,
        shopUserId = null,
        proxyId = null,
        filters = json.decodeFromJsonElement(SaleFilters.serializer(), d.filters),
        period = d.period,
        price = fromCents(d.price),
        testAllowReal = false,
        // Nothing links it to a top-up in the mock, so it stays `new`.
        status = "new",
        orderId = null,
        createdAt = iso(d.at),
        updatedAt = iso(d.at),
    )

private fun deferredOrders(
    state: MockState,
    req: MockRequest,
): Reply {
    val status = req.one("status")
    val recent = req.one("recent")
    val errors = Errors()
    if (status != null && status !in DEFERRED_STATUSES) errors["status"] = listOf("The selected status is invalid.")
    if (recent != null && recent != "0" &&
        recent != "1"
    ) {
        errors["recent"] = listOf("The recent field must be true or false.")
    }
    if (errors.isNotEmpty()) return invalid(errors)
    val list =
        state.deferred
            .filter { status == null || status == "new" }
            .filter { recent != "1" || state.now - it.at <= 30 * 60 }
    return data(ListSerializer(DeferredOrder.serializer()), list.map(::deferredView))
}

private fun createDeferredOrder(
    state: MockState,
    req: MockRequest,
): Reply {
    val b = saleBody(req)
    if (b.errors.isNotEmpty()) return invalid(b.errors)
    if (pool(state, b.f, b.p!!, b.cents).isEmpty()) return message(400, "No proxies available to order")
    val filters = json.encodeToJsonElement(SaleFilters.serializer(), saleFilters(b.f)) as JsonObject
    val d = MockDeferred(state.nextId(), filters, b.p, b.cents, state.now)
    state.deferred += d
    return data(DeferredOrder.serializer(), deferredView(d), 201)
}

// ----- orders -----

private val MSK = ZoneOffset.ofHours(3)

/** `from`/`to` as seconds; a value without an offset is UTC+3, as on the backend. */
private fun parseTime(value: String): Long? {
    val text = value.trim().replace(' ', 'T')
    return try {
        when {
            Regex("([zZ]|[+-]\\d{2}:?\\d{2})$").containsMatchIn(text) -> OffsetDateTime.parse(text).toEpochSecond()
            'T' in text -> LocalDateTime.parse(text).toEpochSecond(MSK)
            else -> LocalDate.parse(text).atStartOfDay().toEpochSecond(MSK)
        }
    } catch (_: DateTimeParseException) {
        null
    }
}

private fun listOrders(
    state: MockState,
    req: MockRequest,
): Reply {
    val errors = Errors()
    val bounds = mutableMapOf<String, Long?>()
    for (key in listOf("from", "to")) {
        val v = req.one(key) ?: continue
        bounds[key] = parseTime(v)
        if (bounds[key] == null) errors[key] = listOf("The $key field must be a valid date.")
    }
    if (errors.isNotEmpty()) return invalid(errors)
    val from = bounds["from"]
    val to = bounds["to"]
    val page = maxOf(1, req.one("page")?.toIntOrNull() ?: 1)
    val all =
        state.orders.values
            .filter { (from == null || it.startAt >= from) && (to == null || it.startAt <= to) }
            .sortedByDescending { it.id }
    val total = all.size
    val lastPage = maxOf(1, (total + PER_PAGE - 1) / PER_PAGE)
    val rows = all.drop((page - 1) * PER_PAGE).take(PER_PAGE).map(::buyerOrderView)
    val path = "${SITE}v1/orders/buyer"
    val url = { n: Int -> "$path?page=$n" }
    val prev = if (page > 1) page - 1 else null
    val next = if (page < lastPage) page + 1 else null
    val links =
        listOf(PageMetaLink(prev?.let(url), "&laquo; Previous", prev, false)) +
            (1..lastPage).map { PageMetaLink(url(it), it.toString(), it, it == page) } +
            PageMetaLink(next?.let(url), "Next &raquo;", next, false)
    val result =
        Page(
            data = rows,
            links = PageLinks(url(1), url(lastPage), prev?.let(url), next?.let(url)),
            meta =
                PageMeta(
                    currentPage = page,
                    from = if (rows.isEmpty()) null else (page - 1) * PER_PAGE + 1,
                    lastPage = lastPage,
                    links = links,
                    path = path,
                    perPage = PER_PAGE,
                    to = if (rows.isEmpty()) null else (page - 1) * PER_PAGE + rows.size,
                    total = total,
                ),
        )
    return ok(Page.serializer(BuyerOrder.serializer()), result)
}

private fun updateOrder(
    state: MockState,
    req: MockRequest,
    o: MockOrder,
): Reply {
    val body = bodyOf(req)
    val errors = Errors()
    validateFreqs(o, body, errors)
    val prolong = body["prolong_period"]
    if (!prolong.isAbsent() && intIn(prolong, o.periods.map { it.toLong() }) == null) {
        errors["prolong_period"] = listOf("The selected renewal period is not available.")
    }
    if (errors.isNotEmpty()) return invalid(errors)
    if (!state.active(o)) return message(400, "Proxy expired.")
    var changed = applyFreqs(state, o, body)
    if (prolong != null) {
        changed = changed.copy(prolongPeriod = intIn(prolong, o.periods.map { it.toLong() })?.toInt())
    }
    return data(Order.serializer(), orderView(state.save(changed)))
}

private fun rotateOrder(
    state: MockState,
    o: MockOrder,
): Reply {
    if (!state.active(o)) return message(400, "Order is not on sale")
    cooldown(state, o.rotatedByOrderAt, 60)?.let { return it }
    state.save(o.copy(rotatedByOrderAt = state.now))
    return ok(OrderRotation.serializer(), OrderRotation(60), 202)
}

private fun changeProtocol(
    state: MockState,
    req: MockRequest,
    o: MockOrder,
): Reply {
    val raw = bodyOf(req)["protocol"]
    if (raw.isAbsent()) return invalid("protocol", "The protocol field is required.")
    val to = Protocol.entries.firstOrNull { it.value == raw.string() }
    if (to == null || to == o.protocol) return invalid("protocol", "The selected protocol is invalid.")
    if (!state.active(o) || to !in o.protocols || o.protocolChanges >= 2) {
        return message(400, "Protocol change is not available.")
    }
    val changes = ProtocolChanges(protocol = Change(o.protocol, to), port = Change(o.port, o.port + 10_000))
    state.save(
        o.copy(protocol = to, port = o.port + 10_000, protocolChanges = o.protocolChanges + 1, updatedAt = state.now),
    )
    val change = ProtocolChange(state.nextId(), o.id, changes, iso(state.now), iso(state.now))
    // Only the changed attributes are present on the wire.
    val element = json.encodeToJsonElement(ProtocolChange.serializer(), change) as JsonObject
    val wireChanges = JsonObject((element["changes"] as JsonObject).filterValues { it !is JsonNull })
    return Reply(201, JsonObject(mapOf("data" to JsonObject(element + ("changes" to wireChanges)))))
}

private fun recoveryView(r: MockRecovery) =
    ProxyRecovery(
        id = r.id,
        orderId = r.orderId,
        replaceAllowed = r.replaceAllowed,
        state = "postcheck",
        precheck = false,
        reboot = "success",
        postcheck = true,
        replace = null,
        replaceChanges = null,
        // The mock recovers at once: the reboot helps.
        status = "success",
        ticketId = null,
        availableIn = 0,
        createdAt = iso(r.at),
        updatedAt = iso(r.at),
    )

private fun recover(
    state: MockState,
    req: MockRequest,
    o: MockOrder,
): Reply {
    val allowed = bodyOf(req)["replace_allowed"]
    if (allowed.isAbsent()) return invalid("replace_allowed", "The replace allowed field is required.")
    val value =
        allowed.boolean() ?: return invalid("replace_allowed", "The replace allowed field must be true or false.")
    if (o.type != ProxyType.PRIVATE) return message(400, "Recovery is not supported.")
    if (!state.active(o)) return message(400, "Order is not on sale")
    val r = MockRecovery(state.nextId(), o.id, value, state.now)
    state.recoveries[r.id] = r
    return data(ProxyRecovery.serializer(), recoveryView(r), 201)
}

private fun feedback(
    state: MockState,
    req: MockRequest,
    o: MockOrder,
): Reply {
    val body = bodyOf(req)
    val errors = Errors()
    var rating: Boolean? = null
    val rawRating = body["rating"]
    if (rawRating != null) {
        // Laravel's `boolean` rule: true, false, 1, 0, "1", "0".
        val raw = rawRating as? JsonPrimitive
        rating =
            when {
                raw == null || raw is JsonNull -> null
                raw.isString -> mapOf("1" to true, "0" to false)[raw.content]
                else -> mapOf("true" to true, "1" to true, "false" to false, "0" to false)[raw.content]
            }
        if (rating == null) errors["rating"] = listOf("The rating field must be true or false.")
    }
    val rawReview = body["review"]
    val review = rawReview.string()
    if (rawReview != null && (review == null || review.length < 4 || review.length > 255)) {
        errors["review"] = listOf("The review field must be between 4 and 255 characters.")
    }
    if (errors.isNotEmpty()) return invalid(errors)
    val existing = state.feedback[o.id]
    val base = existing ?: MockFeedback(state.nextId(), o.id, null, null, state.now, state.now)
    val fb = base.copy(rating = rating ?: base.rating, review = review ?: base.review, updatedAt = state.now)
    state.feedback[o.id] = fb
    val view = Feedback(fb.id, o.id, fb.rating, fb.review, iso(fb.createdAt), iso(fb.updatedAt))
    return data(Feedback.serializer(), view, if (existing != null) 200 else 201)
}

// ----- account -----

private fun payment(state: MockState): Reply {
    val spent = state.orders.values.sumOf { it.price }
    val record =
        Payment(
            id = MOCK_USER_ID,
            idUser = MOCK_USER_ID,
            spent = BigDecimal.valueOf(spent, 2),
            incomeUsd = BigDecimal.ZERO,
            incomeNow = BigDecimal.ZERO,
            createdAt = iso(state.now),
            updatedAt = iso(state.now),
            balance = BigDecimal.valueOf(state.balance, 2),
        )
    return data(Balances.serializer(), Balances(record, null))
}

private fun checkBalance(
    state: MockState,
    req: MockRequest,
): Reply {
    val errors = Errors()
    val cents = price(req.one("price"), errors)
    val countRaw = req.one("count")
    val count = intIn(countRaw, COUNT_1_10)
    if (countRaw == null) {
        errors["count"] = listOf("The count field is required.")
    } else if (count == null) {
        errors["count"] = listOf("The count field must be between 1 and 10.")
    }
    if (errors.isNotEmpty()) return invalid(errors)
    val total = cents * count!!
    val enough = state.balance >= total
    val usage = if (enough) total else maxOf(state.balance, 0)
    val check =
        BalanceCheck(
            enough = enough,
            lack = fromCents(if (enough) 0 else total - maxOf(state.balance, 0)),
            bonusUsage = "0.00",
            bonusLeft = "0.00",
            bonusCredit = "0.00",
            balanceUsage = fromCents(usage),
            balanceLeft = fromCents(state.balance - usage),
        )
    return data(BalanceCheck.serializer(), check)
}

// ----- routing -----

/** Wraps a handler of one order: 404 for an unknown id. */
private fun withOrder(fn: (MockState, MockRequest, MockOrder) -> Reply): (MockState, MockRequest, List<Long>) -> Reply =
    { state, req, ids -> state.orders[ids[0]]?.let { fn(state, req, it) } ?: notFound() }

/** Answers of an active order, else 400 `Order is not on sale`. */
private fun ifActive(fn: (MockOrder) -> Reply): (MockState, MockRequest, List<Long>) -> Reply =
    withOrder { state, _, o -> if (state.active(o)) fn(o) else message(400, "Order is not on sale") }

private fun route(
    methods: String,
    pattern: String,
    public: Boolean = false,
    handler: (MockState, MockRequest, List<Long>) -> Reply,
) = Route(methods.split(',').toSet(), Regex(pattern), public, handler)

internal val ROUTES: List<Route> =
    listOf(
        // Client API
        route("GET", "^client/v1/balance$") { s, _, _ ->
            Reply(200, buildJsonObject { put("balance", fromCents(s.balance)) })
        },
        route("GET", "^client/v1/filters$") { s, req, _ -> filters(s, req) },
        route("GET", "^client/v1/tariffs$") { s, req, _ -> tariffs(s, req) },
        route("POST", "^client/v1/order$") { s, req, _ -> order(s, req) },
        route("GET", "^client/v1/proxies$") { s, req, _ -> proxies(s, req) },
        route(
            "GET",
            "^client/v1/proxies/(\\d+)$",
            handler =
                withOrder {
                    _,
                    _,
                    o,
                    ->
                    ok(Proxy.serializer(), proxyView(o))
                },
        ),
        route("PUT", "^client/v1/proxies/(\\d+)$", handler = withOrder(::updateProxy)),
        route("POST", "^client/v1/proxies/(\\d+)/rotate-city$", handler = withOrder { s, _, o -> rotateCity(s, o) }),
        route(
            "GET",
            "^client/v1/proxies/(\\d+)/fingerprint-profiles$",
            handler = withOrder { _, _, o -> fingerprintProfiles(o) },
        ),
        route("PUT", "^client/v1/proxies/(\\d+)/fingerprint$", handler = withOrder(::setFingerprint)),
        route("GET,POST,PUT", "^client/v1/rotate$", public = true) { s, req, _ -> rotateByToken(s, req) },
        // api/v1: sale
        route("GET", "^v1/sale/catalog$", public = true) { s, _, _ -> catalog(s) },
        route("GET", "^v1/sale/countries$", public = true) { s, _, _ ->
            data(
                ListSerializer(String.serializer()),
                s.offers
                    .map { it.country }
                    .distinct()
                    .sorted(),
            )
        },
        route("GET", "^v1/sale/pools$") { s, req, _ -> pools(s, req) },
        route("GET", "^v1/sale/offer$") { s, req, _ -> offer(s, req) },
        route("POST", "^v1/sale/order$") { s, req, _ -> saleOrder(s, req) },
        route("POST", "^v1/sale/batchOrder$") { s, req, _ -> batchOrder(s, req) },
        route("POST", "^v1/sale/order/subscriptions$") { s, req, _ -> subscribe(s, req) },
        route("GET", "^v1/deferred-orders$") { s, req, _ -> deferredOrders(s, req) },
        route("POST", "^v1/deferred-orders$") { s, req, _ -> createDeferredOrder(s, req) },
        // api/v1: orders
        route("GET", "^v1/orders/buyer$") { s, req, _ -> listOrders(s, req) },
        route("PUT", "^v1/orders/(\\d+)$", handler = withOrder(::updateOrder)),
        route("POST", "^v1/orders/(\\d+)/rotate$", handler = withOrder { s, _, o -> rotateOrder(s, o) }),
        route(
            "GET",
            "^v1/orders/(\\d+)/credentials$",
            handler =
                ifActive { o ->
                    data(Credentials.serializer(), Credentials(o.protocol, o.host, o.port, o.login, o.password))
                },
        ),
        route(
            "GET",
            "^v1/orders/(\\d+)/external-ip$",
            handler = ifActive { o -> Reply(200, buildJsonObject { put("ip", "192.0.2.${o.id % 256}") }) },
        ),
        route(
            "GET",
            "^v1/orders/(\\d+)/vpn-config$",
            handler =
                ifActive { o ->
                    Reply(
                        200,
                        text = "client\ndev tun\nproto udp\nremote ${o.host} 1194\nauth-user-pass\n",
                        headers =
                            mapOf(
                                "Content-Type" to "text/plain; charset=UTF-8",
                                "Content-Disposition" to "attachment; filename=\"config.ovpn\"",
                            ),
                    )
                },
        ),
        route("POST", "^v1/orders/(\\d+)/protocol-change$", handler = withOrder(::changeProtocol)),
        route("POST", "^v1/orders/(\\d+)/recover$", handler = withOrder(::recover)),
        route("GET", "^v1/proxy-recoveries/(\\d+)$") { s, _, ids ->
            s.recoveries[ids[0]]?.let { data(ProxyRecovery.serializer(), recoveryView(it)) }
                ?: notFound("ProxyRecovery")
        },
        route("POST", "^v1/orders/(\\d+)/feedback$", handler = withOrder(::feedback)),
        // api/v1: account
        route("GET", "^v1/user/payment$") { s, _, _ -> payment(s) },
        route("GET", "^v1/user/payment/check-balance$") { s, req, _ -> checkBalance(s, req) },
        route("GET", "^v1/config/periods$") { _, _, _ -> data(ListSerializer(Int.serializer()), PERIODS) },
        route("GET", "^v1/config/fee$") { _, _, _ ->
            data(Fee.serializer(), Fee(BigDecimal.valueOf(FEE_PERCENT), fromCents(MIN_PRICE)))
        },
    )

/** Default body of a status queued by `failNext` without a body. */
internal fun defaultBody(status: Int): JsonElement {
    if (status == 422) {
        return buildJsonObject {
            put("message", "The given data was invalid.")
            put("errors", JsonObject(emptyMap()))
        }
    }
    if (status in 200..299) return JsonObject(emptyMap())
    val text =
        when (status) {
            400 -> "Bad Request"
            401 -> "Unauthenticated."
            403 -> "This action is unauthorized."
            404 -> "Order not found."
            429 -> "Too Many Attempts."
            456 -> "Banned"
            500 -> "Server Error"
            else -> "Error"
        }
    return buildJsonObject { put("message", text) }
}
