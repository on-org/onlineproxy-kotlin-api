# Client API

> Balance, tariffs, buying one proxy, managing and rotating proxies — client.client.

The Client API (`https://onlineproxy.io/api/client/v1`) is the minimal integration: check prices, buy one proxy, manage it. A proxy here is the same object as an order in [`client.orders`](/orders): `proxy.id` works there too.

`ProxyFilter(geoCountry, geoRegion, geoCity, geoOperator, type: List<ProxyType>, protocol: List<Protocol>, cityRotation: Boolean?)` — lists, empty = any value.

`Proxy`: `id, login, password, protocol, host, port, geoCountry, geoCity, geoOperator, private, rotateIpUrl, rotateIpFreq, rotateIpFreqOptions, cityRotation, rotateCityFreq, startAt, stopAt`. `login`/`password`/`geoCity`/`geoOperator` may be `null`; `rotateIpUrl` is `null` when the IP cannot be rotated on demand.

All methods can throw `AuthException` (401), `BannedException` (456), `RateLimitException` (429, 60 requests per minute) and `TransportException`.

## balance

Account balance in USD.

```kotlin
suspend fun balance(): Balance
```

`balance` is a decimal string with 2 decimals, negative when below zero.

```kotlin
val balance = client.client.balance().balance // "97.50"
```

## filters

Filter values of the proxies available for purchase under the given filters.

```kotlin
suspend fun filters(filter: ProxyFilter = ProxyFilter()): AvailableFilters
```

`AvailableFilters`: `geoCountry: List<String?>`, `geoRegion: List<String?>`, `geoCity: List<FilterCity>`, `geoOperator: List<FilterOperator>`, `type`, `protocol`. The server may send any list as an object with numeric keys (`{"0": "RU", "2": "BG"}`); the client always returns lists, in order.

```kotlin
val cities = client.client.filters(ProxyFilter(geoCountry = listOf("DE"))).geoCity
```

Errors: `ValidationException` for malformed filters.

## tariffs

Purchase periods under the filters with their current minimum price.

```kotlin
suspend fun tariffs(filter: ProxyFilter = ProxyFilter()): List<Tariff> // Tariff(period: Int, price: String)
```

Empty when nothing is available. Pass `period` and `price` unchanged to `order`.

```kotlin
val tariffs = client.client.tariffs(ProxyFilter(geoCountry = listOf("DE"), type = listOf(ProxyType.PRIVATE)))
```

## order

Buys one proxy and charges the balance. Not idempotent: each call buys a new proxy.

```kotlin
suspend fun order(period: Int, price: String, filters: ProxyFilter = ProxyFilter()): Proxy
```

<table>
<thead>
  <tr>
    <th>
      Param
    </th>
    
    <th>
      Type
    </th>
    
    <th>
      Description
    </th>
  </tr>
</thead>

<tbody>
  <tr>
    <td>
      <code>
        period
      </code>
    </td>
    
    <td>
      <code>
        Int
      </code>
    </td>
    
    <td>
      Days, a <code>
        period
      </code>
      
       of <code>
        tariffs()
      </code>
      
      .
    </td>
  </tr>
  
  <tr>
    <td>
      <code>
        price
      </code>
    </td>
    
    <td>
      <code>
        String
      </code>
    </td>
    
    <td>
      Must equal the current <code>
        price
      </code>
      
       of that period for the same filters (higher too is refused).
    </td>
  </tr>
  
  <tr>
    <td>
      <code>
        filters
      </code>
    </td>
    
    <td>
      <code>
        ProxyFilter
      </code>
    </td>
    
    <td>
      Use the same filters as for <code>
        tariffs
      </code>
      
      ; <code>
        cityRotation = true
      </code>
      
       — only proxies with city rotation.
    </td>
  </tr>
</tbody>
</table>

```kotlin
val proxy = client.client.order(1, "2.50", ProxyFilter(geoCountry = listOf("DE")))
```

Errors: `ApiException` 400 `No proxies available to order` (nothing matches, or the price is not the current one) or `Low Balance`; `ValidationException` (a missing period).

## proxies

Your proxies, without pagination, in no guaranteed order.

```kotlin
suspend fun proxies(expired: Boolean? = null): List<Proxy>
```

Default: active proxies. `expired = true`: only finished ones (expired or refunded). Proxies of auto-renewal orders that have not started are in neither list.

```kotlin
val active = client.client.proxies()
val finished = client.client.proxies(expired = true)
```

## proxy

One proxy, in any state.

```kotlin
suspend fun proxy(id: Long): Proxy
```

```kotlin
val proxy = client.client.proxy(id)
```

Errors: `NotFoundException`, `AuthException` 403 (another account's proxy).

## updateProxy

Changes the automatic IP and city rotation frequency; `null` keeps a value, `0` disables it.

```kotlin
suspend fun updateProxy(id: Long, rotateIpFreq: Int? = null, rotateCityFreq: Int? = null): Proxy
```

<table>
<thead>
  <tr>
    <th>
      Param
    </th>
    
    <th>
      Type
    </th>
    
    <th>
      Description
    </th>
  </tr>
</thead>

<tbody>
  <tr>
    <td>
      <code>
        rotateIpFreq
      </code>
    </td>
    
    <td>
      <code>
        Int?
      </code>
    </td>
    
    <td>
      Minutes, 0–60. Non-zero needs <code>
        rotateIpUrl
      </code>
      
      .
    </td>
  </tr>
  
  <tr>
    <td>
      <code>
        rotateCityFreq
      </code>
    </td>
    
    <td>
      <code>
        Int?
      </code>
    </td>
    
    <td>
      Hours: 0, 2, 8, 12 or 24. Non-zero needs <code>
        cityRotation
      </code>
      
      .
    </td>
  </tr>
</tbody>
</table>

```kotlin
val proxy = client.client.updateProxy(id, rotateIpFreq = 5)
```

Errors: `ValidationException` (out of range, unsupported rotation), `ApiException` 400 `Proxy expired.`, `NotFoundException`.

## rotateCity

Queues a change of the proxy server within the same city. Once per 180 s per proxy.

```kotlin
suspend fun rotateCity(id: Long)
```

```kotlin
client.client.rotateCity(id)
```

Errors: `RateLimitException` (cooldown; `retryAfter` holds the seconds left), `ApiException` 400 (no city rotation, or not active).

## fingerprintProfiles

TCP-fingerprint profiles a private proxy supports, and the current one (`null` — the provider default).

```kotlin
suspend fun fingerprintProfiles(id: Long): FingerprintProfiles // (profiles: List<String>, current: String?)
```

```kotlin
val (profiles, current) = client.client.fingerprintProfiles(id)
```

Errors: `ApiException` 400 `Provider doesn't support fingerprint.` (shared proxy or provider without fingerprints).

## setFingerprint

Sets the TCP-fingerprint profile, or resets it to the provider default with `null`.

```kotlin
suspend fun setFingerprint(id: Long, value: String?)
```

```kotlin
client.client.setFingerprint(id, "Windows 7")
client.client.setFingerprint(id, null)
```

Errors: `ValidationException` (`Invalid fingerprint value.`), `ApiException` 400 (not active, provider error).

## rotate

Queues an IP rotation of the proxy. Once per 120 s per proxy. Authorized by the proxy's rotation token, not by the API token: no `Authorization` header is sent.

```kotlin
suspend fun rotate(tokenOrUrl: String)
```

Pass the whole `rotateIpUrl` or its `token` value. Anyone with that URL can rotate the IP: keep it secret.

```kotlin
val proxy = client.client.proxy(id)
proxy.rotateIpUrl?.let { client.client.rotate(it) }
```

Returning means the rotation is queued, not done. Errors: `RateLimitException` (cooldown), `ApiException` 400 `Proxy expired or doesn't exist.`, `ValidationException` (a missing or malformed token).
