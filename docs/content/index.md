---
title: onlineproxy-kotlin-api
description: Kotlin coroutines client for the OnlineProxy API — buy mobile proxies, manage and rotate them.
---

## Install

Kotlin/JVM on Java 11 or newer. `suspend` functions over `java.net.http`; JSON with kotlinx-serialization (pulled in automatically, with `kotlinx-coroutines-core`).

::code-group
```kotlin [Gradle (Kotlin)]
implementation("io.github.s00d:onlineproxy-kotlin:1.0.0")
```

```groovy [Gradle]
implementation 'io.github.s00d:onlineproxy-kotlin:1.0.0'
```

```xml [Maven]
<dependency>
  <groupId>io.github.s00d</groupId>
  <artifactId>onlineproxy-kotlin</artifactId>
  <version>1.0.0</version>
</dependency>
```
::

## Quick start

Check the balance, pick a tariff, buy a proxy, rotate its IP.

```kotlin
import kotlinx.coroutines.runBlocking
import ru.onlineproxy.kotlin.OnlineProxy
import ru.onlineproxy.kotlin.ProxyFilter
import ru.onlineproxy.kotlin.ProxyType

fun main() = runBlocking {
    val client = OnlineProxy(System.getenv("ONLINEPROXY_KEY"))

    println("balance: ${client.client.balance().balance} USD")

    val filter = ProxyFilter(geoCountry = listOf("DE"), type = listOf(ProxyType.PRIVATE))
    val tariff = client.client.tariffs(filter).firstOrNull() ?: error("nothing on sale")

    // The price must be the current tariff price; the balance is charged.
    val proxy = client.client.order(tariff.period, tariff.price, filter)
    println("${proxy.protocol.value}://${proxy.login}:${proxy.password}@${proxy.host}:${proxy.port}")

    proxy.rotateIpUrl?.let { client.client.rotate(it) }
}
```

## Client options

```kotlin
import kotlin.time.Duration.Companion.seconds

val client = OnlineProxy(apiKey = "your-token", lang = "en", timeout = 15.seconds)
```

| Option | Type | Default | Description |
|---|---|---|---|
| `apiKey` | `String?` | `null` | API token (`<id>\|<secret>`), sent as `Authorization: Bearer <apiKey>`, never in the URL. Not needed for `client.rotate`, `sale.catalog`, `sale.countries`. |
| `baseUrl` | `String` | `https://onlineproxy.io/api/` | API root; the client appends `client/v1/…` or `v1/…`. Trailing slash optional. |
| `lang` | `String?` | `null` | Language of server messages (`lang` query parameter), e.g. `en`, `ru`. Unset: the account language. |
| `timeout` | `kotlin.time.Duration` | 30 s | Per-request timeout. |
| `transport` | `Transport?` | `HttpTransport` | HTTP transport: your own `HttpClient` (proxy, TLS), or a fake in tests. |
| `dispatcher` | `CoroutineDispatcher` | `Dispatchers.IO` | Where the blocking HTTP calls run. Under `runTest` pass the test dispatcher. |

Every request sends `Accept: application/json` and `User-Agent: onlineproxy-kotlin-api/<version>`. The client is immutable and thread-safe; share one instance.

Sections: [`client.client`](/client) (Client API: buy one proxy, manage, rotate), [`client.sale`](/sale) (catalog, pools, batch and deferred purchases), [`client.orders`](/orders) (bought orders), [`client.account`](/account) (balances, config). Offline testing: [MockOnlineProxy](/testing).

Responses are immutable data classes with camelCase properties (`rotate_ip_url` → `rotateIpUrl`). Money is a decimal string (`"2.50"`) — never a float — except `account.payment()` amounts and `account.fee().percent`, which the server sends as numbers and arrive as `BigDecimal`; dates are ISO-8601 strings; statuses are strings, so a new server value does not break decoding. The `{ "data": … }` wrapper of the `v1` API is removed, except for the paginated `orders.list()`. The lists of `client.filters()` are always lists (the server may send objects with numeric keys).

Filters are a `ProxyFilter(geoCountry, geoRegion, geoCity, geoOperator, type, protocol, cityRotation)`: lists (empty = any) plus `cityRotation: Boolean?` for purchases and pools.

A proxy or a custom TLS setup goes through your own `HttpClient`:

```kotlin
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.http.HttpClient

val http = HttpClient.newBuilder().proxy(ProxySelector.of(InetSocketAddress("proxy.local", 3128))).build()
val client = OnlineProxy("your-token", transport = HttpTransport(http))
```

## Error handling

Every exception is unchecked and extends `OnlineProxyException`. Branch on the class or `status`, never on `message`: it is localized.

| Class | When | Properties |
|---|---|---|
| `ApiException` | Any error answer: 400 business refusals, 500, and HTTP 200 `{"error": "…"}` (billing errors of `sale.orderMany`, `sale.batchOrder`, `account.checkBalance`). | `status`, `message`, `errors`, `body` |
| `AuthException` | 401 (missing or wrong token, API access disabled, IP not allowed) or 403 (another account's resource). Subclass of `ApiException`. | as `ApiException` |
| `BannedException` | 456: the account is banned. Subclass of `ApiException`. | as `ApiException` |
| `NotFoundException` | 404: unknown id. Subclass of `ApiException`. | as `ApiException` |
| `ValidationException` | 422; `errors` maps a field path (`filters.type`) to messages. Subclass of `ApiException`. | as `ApiException` |
| `RateLimitException` | 429: rate limit (60/min Client API, 120/min `v1`) or a per-proxy cooldown. Subclass of `ApiException`. | `retryAfter` (seconds, `null` without `Retry-After`) |
| `TransportException` | Network error, request timeout, a body that is not JSON, or JSON of an unexpected shape. | `status` (`null` without a response), `body` (first 500 chars) |

```kotlin
try {
    client.orders.rotate(3122)
} catch (e: RateLimitException) {
    println("retry in ${e.retryAfter ?: 60} s")
} catch (e: ValidationException) {
    println(e.errors)
}
```
