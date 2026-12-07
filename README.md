# onlineproxy-kotlin-api

[![Maven Central](https://img.shields.io/maven-central/v/io.github.s00d/onlineproxy-kotlin.svg)](https://central.sonatype.com/artifact/io.github.s00d/onlineproxy-kotlin)
[![CI](https://github.com/on-org/onlineproxy-kotlin-api/actions/workflows/ci.yml/badge.svg)](https://github.com/on-org/onlineproxy-kotlin-api/actions/workflows/ci.yml)

Kotlin coroutines client for the [OnlineProxy](https://onlineproxy.io) API: buy mobile proxies, manage and rotate them.
`suspend` functions over `java.net.http` and kotlinx-serialization; Java 11+.

```kotlin
implementation("io.github.s00d:onlineproxy-kotlin:1.0.0")
```

```kotlin
import kotlinx.coroutines.runBlocking
import ru.onlineproxy.kotlin.OnlineProxy
import ru.onlineproxy.kotlin.ProxyFilter

fun main() = runBlocking {
    val client = OnlineProxy(System.getenv("ONLINEPROXY_KEY"))

    val balance = client.client.balance().balance
    val filter = ProxyFilter(geoCountry = listOf("DE"))
    val tariff = client.client.tariffs(filter).firstOrNull() ?: error("nothing on sale")
    val proxy = client.client.order(tariff.period, tariff.price, filter)
    println("balance $balance USD, proxy ${proxy.host}:${proxy.port}")
    proxy.rotateIpUrl?.let { client.client.rotate(it) }
}
```

## Testing

`MockOnlineProxy` is a built-in offline fake of the API: test your integration without network, token or money.
More in the [testing guide](https://on-org.github.io/onlineproxy-kotlin-api/testing).

```kotlin
import kotlinx.coroutines.runBlocking
import ru.onlineproxy.kotlin.ProxyFilter
import ru.onlineproxy.kotlin.RateLimitException
import ru.onlineproxy.kotlin.mock.MockOnlineProxy

fun main() = runBlocking {
    val mock = MockOnlineProxy(balance = "10.00")
    val client = mock.client()

    val proxy = client.client.order(1, "2.50", ProxyFilter(geoCountry = listOf("DE")))
    check(mock.balance() == "7.50") { mock.balance() }
    val url = checkNotNull(proxy.rotateIpUrl)
    client.client.rotate(url)
    val cooldown = runCatching { client.client.rotate(url) }.exceptionOrNull()
    check(cooldown is RateLimitException && cooldown.retryAfter == 120L) { "$cooldown" } // 120 s cooldown
    mock.advanceClock(120)
    client.client.rotate(url)
    println("ok")
}
```

Documentation: **https://on-org.github.io/onlineproxy-kotlin-api/** · Changes: [CHANGELOG.md](CHANGELOG.md) · License: Apache-2.0
