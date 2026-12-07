// JSON format of the SDK and the serializers for the server's quirks: lists sent as objects with numeric keys,
// `[]` for an empty object, JSON-number amounts kept exact, and the flat `BuyerOrder` object.
package ru.onlineproxy.kotlin

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal

/** The one JSON format: unknown fields are ignored (the server may add some), nulls are written (the mock). */
internal val json: Json =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

/** A list that may arrive as an object with numeric keys (`{"0":"RU","2":"BG"}`): its values, in order. */
internal open class ListOrObject<T>(
    element: KSerializer<T>,
) : JsonTransformingSerializer<List<T>>(ListSerializer(element)) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonObject) JsonArray(element.values.toList()) else element
}

internal object NullableStringList : ListOrObject<String?>(String.serializer().nullable)

internal object FilterCityList : ListOrObject<FilterCity>(FilterCity.serializer())

internal object FilterOperatorList : ListOrObject<FilterOperator>(FilterOperator.serializer())

internal object ProxyTypeList : ListOrObject<ProxyType>(ProxyType.serializer())

internal object ProtocolList : ListOrObject<Protocol>(Protocol.serializer())

/** `replace_changes`: the server sends `[]` (an empty PHP array) when nothing changed. */
internal object ReplaceChangesSerializer :
    JsonTransformingSerializer<ReplaceChanges>(ReplaceChanges.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonArray) JsonObject(emptyMap()) else element
}

/** A JSON number kept exact (`97.5` → `BigDecimal("97.5")`), never through a `Double`. */
internal object DecimalSerializer : KSerializer<BigDecimal> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("ru.onlineproxy.Decimal", PrimitiveKind.DOUBLE)

    override fun deserialize(decoder: Decoder): BigDecimal =
        (decoder as JsonDecoder)
            .decodeJsonElement()
            .jsonPrimitive.content
            .toBigDecimal()

    override fun serialize(
        encoder: Encoder,
        value: BigDecimal,
    ): Unit =
        (encoder as JsonEncoder).encodeJsonElement(
            JsonPrimitive(BigDecimal(value.stripTrailingZeros().toPlainString())),
        )
}

/** The relations of a [BuyerOrder]; the order fields are decoded from the same object. */
@Serializable
private class BuyerOrderRelations(
    val proxy: OrderProxy,
    val cashback: Cashback? = null,
    @SerialName("debit_bonus_transaction") val debitBonusTransaction: BonusTransaction? = null,
    @SerialName("credit_bonus_transaction") val creditBonusTransaction: BonusTransaction? = null,
)

/** [BuyerOrder] is one flat JSON object: the order fields plus `proxy`, `cashback` and the bonus transactions. */
internal object BuyerOrderSerializer : KSerializer<BuyerOrder> {
    override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor

    override fun deserialize(decoder: Decoder): BuyerOrder {
        val input = decoder as JsonDecoder
        val obj = input.decodeJsonElement().jsonObject
        val order = input.json.decodeFromJsonElement(Order.serializer(), obj)
        val rel = input.json.decodeFromJsonElement(BuyerOrderRelations.serializer(), obj)
        return BuyerOrder(order, rel.proxy, rel.cashback, rel.debitBonusTransaction, rel.creditBonusTransaction)
    }

    override fun serialize(
        encoder: Encoder,
        value: BuyerOrder,
    ) {
        val output = encoder as JsonEncoder
        val rel =
            BuyerOrderRelations(
                value.proxy,
                value.cashback,
                value.debitBonusTransaction,
                value.creditBonusTransaction,
            )
        val order = output.json.encodeToJsonElement(Order.serializer(), value.order).jsonObject
        val relations = output.json.encodeToJsonElement(BuyerOrderRelations.serializer(), rel).jsonObject
        output.encodeJsonElement(JsonObject(order + relations))
    }
}
