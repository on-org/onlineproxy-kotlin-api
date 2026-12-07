---
title: Testing
description: Test your integration offline with MockOnlineProxy — no network, token or money.
navigation:
  order: 5
---

`MockOnlineProxy` (`ru.onlineproxy.kotlin.mock`) is an in-process fake of the OnlineProxy API that ships with the library. It is a `Transport` that answers like the real backend — same shapes, same statuses and messages, `Retry-After` on cooldowns — and keeps a balance, offers, orders and their rotation times. Your code talks to a normal `OnlineProxy` client, so nothing in it changes for tests. It is deterministic: ids, logins, ports and rotation tokens come from a counter, and time stands still until you call `advanceClock`. It is thread-safe: requests and helpers run under one lock.

## Setup

```kotlin
import ru.onlineproxy.kotlin.mock.MockOnlineProxy

val mock = MockOnlineProxy(balance = "10.00")
val client = mock.client() // an OnlineProxy wired to the mock
```

```kotlin
MockOnlineProxy(
    apiKey: String = "mock-key",
    balance: String = "100.00",           // USD, a decimal string
    offers: List<MockOffer> = DEFAULT_OFFERS, // replaces the defaults
    clock: Instant = DEFAULT_CLOCK,       // 2026-01-01T00:00:00Z
)
```

| Parameter | Default | Description |
|---|---|---|
| `apiKey` | `"mock-key"` | Token the mock accepts. `mock.client()` uses it; `mock.client(apiKey = "x")` tests a wrong one (401). |
| `balance` | `"100.00"` | Starting balance, USD, a decimal string. |
| `offers` | DE private and US shared, see below | What is on sale. |
| `clock` | `2026-01-01T00:00:00Z` | Start of the mock clock; it moves only with `advanceClock`. |

`MockOffer(country, type, operator, city, prices: Map<Int, String>, stock, protocol = [HTTP, SOCKS5], region = null, cityRotation = null)`; `cityRotation` defaults to `true` for private offers. Defaults:

| country | type | operator / city | prices (1 / 7 / 30 days) | stock | city rotation |
|---|---|---|---|---|---|
| `DE` | `PRIVATE` | Vodafone / Berlin | `2.50` / `12.00` / `40.00` | 5 | yes |
| `US` | `SHARED` | Verizon / New York | `0.90` / `5.00` / `18.00` | 5 | no |

`mock.client(apiKey, lang, timeout, dispatcher)` takes the usual [client options](/#client-options) except `baseUrl` and `transport`. To build the client yourself, pass `mock.transport`; any `baseUrl` works:

```kotlin
import ru.onlineproxy.kotlin.mock.MockOnlineProxy

val mock = MockOnlineProxy()
val client = OnlineProxy("mock-key", transport = mock.transport)
```

Under `runTest`, pass the test dispatcher: `mock.client(dispatcher = StandardTestDispatcher(testScheduler))`.

## A full example

Buy a proxy, rotate its IP, hit the 120-second cooldown, move the clock, rotate again. No sleeping: the cooldown follows the mock clock.

```kotlin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import ru.onlineproxy.kotlin.ProxyFilter
import ru.onlineproxy.kotlin.RateLimitException
import ru.onlineproxy.kotlin.mock.MockOnlineProxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RotateTest {
    @Test
    fun rotatesWaitsOutTheCooldownRotatesAgain() = runTest {
        val mock = MockOnlineProxy(balance = "10.00")
        val client = mock.client(dispatcher = StandardTestDispatcher(testScheduler))
        val filter = ProxyFilter(geoCountry = listOf("DE"))

        val tariff = client.client.tariffs(filter).first()
        val proxy = client.client.order(tariff.period, tariff.price, filter)
        assertEquals("7.50", mock.balance())

        val url = checkNotNull(proxy.rotateIpUrl)
        client.client.rotate(url)
        val e = assertFailsWith<RateLimitException> { client.client.rotate(url) }
        assertEquals(120L, e.retryAfter)

        mock.advanceClock(120)
        client.client.rotate(url)
    }
}
```

## Errors

`failNext(status, body, path)` makes the next request (or the next one to `path`, relative to `/api/`) answer that status. `body` is JSON text; without it the mock sends the server's default: `{"message": "Unauthenticated."}` for 401, `Too Many Attempts.` plus `Retry-After: 60` for 429, `Banned` for 456, `{message, errors: {}}` for 422. `failNext(200, """{"error":"WARNING_LOW_BALANCE"}""")` reproduces the billing answer the server sends with HTTP 200. `failNextTransport(status, path)` makes the next request fail with a non-JSON body (`TransportException`, default HTTP 502).

```kotlin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import ru.onlineproxy.kotlin.ApiException
import ru.onlineproxy.kotlin.BannedException
import ru.onlineproxy.kotlin.TransportException
import ru.onlineproxy.kotlin.mock.MockOnlineProxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FailuresTest {
    @Test
    fun mapsServerFailuresToTypedExceptions() = runTest {
        val mock = MockOnlineProxy()
        val client = mock.client(dispatcher = StandardTestDispatcher(testScheduler))

        mock.failNext(456)
        assertFailsWith<BannedException> { client.client.balance() }

        mock.failNext(200, """{"error":"WARNING_LOW_BALANCE"}""", path = "v1/sale/order")
        val e = assertFailsWith<ApiException> { client.sale.orderMany(1, "2.50") }
        assertEquals(200 to "WARNING_LOW_BALANCE", e.status to e.message)

        mock.failNextTransport(status = 503)
        assertFailsWith<TransportException> { client.client.balance() }

        assertEquals("100.00", client.client.balance().balance) // one-shot
    }
}
```

The state produces the real errors too: 401 `Unauthenticated.` without a valid token, 404 `Order not found.` for an unknown id, 422 with `errors` for invalid parameters, 400 `No proxies available to order` for a wrong price or no stock, `Low Balance` / `Insufficient funds.` when the balance is short, `Order is not on sale` / `Proxy expired.` for an expired order, 429 with `Retry-After` on the rotation cooldowns (token 120 s, order 60 s, city 180 s).

## Inspecting requests

`mock.requests()` lists every request received as `MockRequest(method, path, query, body, headers)`: `path` relative to `/api/`, `query` decoded with repeated keys (`geo_country[]`) as lists, `body` the JSON sent (`null` for a GET), header names lowercase.

```kotlin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import ru.onlineproxy.kotlin.ProxyFilter
import ru.onlineproxy.kotlin.mock.MockOnlineProxy
import kotlin.test.Test
import kotlin.test.assertEquals

class FiltersTest {
    @Test
    fun sendsFiltersWithBrackets() = runTest {
        val mock = MockOnlineProxy()
        val client = mock.client(dispatcher = StandardTestDispatcher(testScheduler))
        client.client.tariffs(ProxyFilter(geoCountry = listOf("DE", "US")))

        val request = mock.requests()[0]
        assertEquals("client/v1/tariffs", request.path)
        assertEquals(listOf("DE", "US"), request.query["geo_country[]"])
        assertEquals("Bearer mock-key", request.headers["authorization"])
    }
}
```

## Control API

| Member | Description |
|---|---|
| `client(apiKey, lang, timeout, dispatcher)` | A normal `OnlineProxy` wired to the mock. |
| `transport` | The fake `Transport`. |
| `setBalance(amount)` / `balance()` | Set / read the balance, a decimal string. |
| `addOffer(offer)` | Put an offer on sale. |
| `setStock(country, type, n)` | Set the stock of an offer; throws for an unknown one. |
| `advanceClock(seconds)` | Move time forward: cooldowns run down, orders expire. |
| `expire(orderId)` | The order ends now. |
| `failNext(status, body, path)` | The next request answers that status and body. |
| `failNextTransport(status, path)` | The next request fails with a non-JSON body. |
| `orders()` | Immutable snapshots of the bought orders (`MockOrder`), for assertions. |
| `requests()` | Log of the requests received. |
| `reset()` | Back to the constructor's state (balance, offers, clock). |

## What the mock does

- **Client API**: `filters` lists the values of offers in stock (`geo_country` arrives as an object with numeric keys when there are more than two countries, as on the server — the client normalizes it); `tariffs` gives the minimum price per period; `order` takes the exact minimum price, charges the balance and lowers the stock; `proxies` splits active and expired by the clock; `updateProxy` validates the frequencies; fingerprints work on private proxies only.
- **Sale**: `catalog`, `countries`, `pools` and `offer` are derived from the offers; `orderMany` buys at an exact pool price; `batchOrder` buys all `count` at once or answers 400; showcase purchases (`proxyId`) are not modelled (422 `The proxy_id is invalid.`); subscriptions and deferred orders are stored (deferred ones stay `new`: nothing links them to a top-up).
- **Orders**: paginated 15 per page with `links`/`meta`; `externalIp` is `192.0.2.<id mod 256>`; `vpnConfig` is a `text/plain` `config.ovpn`; `changeProtocol` switches protocol and port (at most twice); `recover` succeeds at once; `feedback` answers 201, then 200.
- **Account**: `payment` amounts are numbers, bonus `null`; `checkBalance` uses the money balance only; `periods` `[1, 7, 14, 30]`; `fee` 30 % / `0.30`.
- Not imitated: the global rate limits (60/120 per minute), bonuses, reboot intervals of recoveries, another account's resources (403).
