// Request encoding shared by the sections (`CONVENTIONS.md` "Request encoding").
package ru.onlineproxy.kotlin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

internal typealias Query = MutableList<Pair<String, String>>

/** Query pairs in order: lists use `key[]`, booleans `1`/`0`; `null` and empty values are omitted. */
internal fun query(build: Query.() -> Unit): List<Pair<String, String>> =
    mutableListOf<Pair<String, String>>().apply(build)

internal fun Query.param(
    key: String,
    value: Any?,
) {
    when (value) {
        null -> Unit
        is Boolean -> add(key to if (value) "1" else "0")
        else -> value.toString().takeIf { it.isNotEmpty() }?.let { add(key to it) }
    }
}

/** The filter lists as `geo_country[]=…`, each key passed through [key] (`filters[geo_country]` for `sale.offer`). */
internal fun Query.lists(
    filter: ProxyFilter,
    key: (String) -> String = { it },
) {
    for ((name, values) in filter.wireLists()) values.forEach { add("${key(name)}[]" to it) }
}

/** Non-empty filter lists by wire key, in the canonical order. */
internal fun ProxyFilter.wireLists(): List<Pair<String, List<String>>> =
    listOf(
        "geo_country" to geoCountry,
        "geo_region" to geoRegion,
        "geo_city" to geoCity,
        "geo_operator" to geoOperator,
        "type" to type.map { it.value },
        "protocol" to protocol.map { it.value },
    ).filter { it.second.isNotEmpty() }

/** `filters` of a JSON body: the lists plus `city_rotation`; `null` (omitted) when empty. */
internal fun ProxyFilter.toBody(): JsonObject? {
    val obj =
        buildJsonObject {
            for ((name, values) in wireLists()) put(name, JsonArray(values.map(::JsonPrimitive)))
            cityRotation?.let { put("city_rotation", JsonPrimitive(it)) }
        }
    return obj.takeIf { it.isNotEmpty() }
}

/** Puts [value] unless it is `null`. */
internal fun JsonObjectBuilder.opt(
    key: String,
    value: Any?,
) {
    when (value) {
        null -> Unit
        is JsonObject -> put(key, value)
        is String -> put(key, JsonPrimitive(value))
        is Number -> put(key, JsonPrimitive(value))
        is Boolean -> put(key, JsonPrimitive(value))
        else -> error("unsupported body value $value")
    }
}

/** A path id: a positive integer, else [IllegalArgumentException] (never sent to the server). */
internal fun pathId(id: Long): Long {
    require(id >= 1) { "Expected a positive id, got $id" }
    return id
}
