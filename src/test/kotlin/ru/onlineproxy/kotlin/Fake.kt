package ru.onlineproxy.kotlin

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.net.URLDecoder
import kotlin.test.assertEquals

/** Fake transport: answers canned replies in order and records every request (and the thread it ran on). */
internal class Fake(
    dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    options: (Transport) -> OnlineProxy = {
        OnlineProxy("test-key", "https://api.test/api/", transport = it, dispatcher = dispatcher)
    },
) : Transport {
    val calls = mutableListOf<TransportRequest>()
    val threads = mutableListOf<String>()
    private val replies = ArrayDeque<Any>()
    val client: OnlineProxy = options(this)

    fun json(
        body: String,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
    ) = reply(status, body, headers)

    fun fixture(
        name: String,
        status: Int = 200,
    ) = reply(status, fixtureText(name))

    fun reply(
        status: Int,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ) = apply { replies.add(TransportResponse(status, body, headers)) }

    fun bytes(
        status: Int,
        body: ByteArray,
        headers: Map<String, String> = emptyMap(),
    ) = apply { replies.add(TransportResponse(status, body, headers)) }

    fun fail(error: IOException) = apply { replies.add(error) }

    override fun send(request: TransportRequest): TransportResponse {
        calls.add(request)
        threads.add(Thread.currentThread().name)
        return when (
            val reply = replies.removeFirstOrNull() ?: throw AssertionError("unexpected request ${request.uri}")
        ) {
            is IOException -> throw reply
            else -> reply as TransportResponse
        }
    }

    /** The only request made. */
    fun last(): TransportRequest {
        assertEquals(1, calls.size, "number of requests")
        return calls[0]
    }

    companion object {
        /** Query of a request as `key to value` pairs in order (repeated keys stay). */
        fun query(request: TransportRequest): List<Pair<String, String>> =
            request.uri.rawQuery?.split("&")?.map {
                val (k, v) = it.split("=", limit = 2)
                URLDecoder.decode(k, Charsets.UTF_8) to URLDecoder.decode(v, Charsets.UTF_8)
            } ?: emptyList()

        /** Path of a request relative to the fake base `https://api.test/api/`. */
        fun path(request: TransportRequest): String = request.uri.path.removePrefix("/api/")

        /** The JSON body of a request, `null` without one. */
        fun body(request: TransportRequest): JsonElement? = request.body?.let(json::parseToJsonElement)

        /** A capture from `spec/captures/` (sanitized real answers), copied to `src/test/resources/fixtures/`. */
        fun fixtureText(name: String): String = Fake::class.java.getResource("/fixtures/$name.json")!!.readText()

        fun fixtureJson(name: String): JsonElement = json.parseToJsonElement(fixtureText(name))

        /** `data` of an `api/v1` fixture. */
        fun fixtureData(name: String): JsonObject = fixtureJson(name).jsonObject["data"]!!.jsonObject

        /** Parses JSON text for comparisons. */
        fun parse(text: String): JsonElement = json.parseToJsonElement(text)
    }
}
