# Orders

> Bought orders — list, settings, rotation, credentials, VPN config, protocol change, recovery, feedback — client.orders.

An order is a bought proxy; its `id` is the proxy `id` of the [Client API](/client).

`Order`: `id, proxyId, userId, login, password, protocol, host, port, ipVersion, private, geoCountry, geoRegion, geoCity, geoOperator, rotateIpToken, rotateIpFreq, ipRotatedAt, cityRotation, rotateCityFreq, cityRotatedAt, credentialsChangedAt, credentialsChangeSeenAt, fingerprint, price, fee, income, bonus, prolongPeriod, prolongStatus, prolongOrderId, period, batchOrderId, stopAt, createdAt, updatedAt`. Money properties are decimal strings.

All methods can throw `AuthException` (401, or 403 for another account's order), `NotFoundException`, `BannedException`, `RateLimitException` and `TransportException`.

## list

Your orders, newest first, 15 per page.

```kotlin
suspend fun list(from: String? = null, to: String? = null, page: Int? = null): Page<BuyerOrder>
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
        from
      </code>
      
      , <code>
        to
      </code>
    </td>
    
    <td>
      <code>
        String?
      </code>
    </td>
    
    <td>
      Creation time bounds, inclusive. Prefer ISO-8601 with an offset: a value without one is read as UTC+3.
    </td>
  </tr>
  
  <tr>
    <td>
      <code>
        page
      </code>
    </td>
    
    <td>
      <code>
        Int?
      </code>
    </td>
    
    <td>
      From 1.
    </td>
  </tr>
</tbody>
</table>

`Page<T>`: `data: List<T>`, `links` (`first, last, prev, next`), `meta` (`currentPage, from, lastPage, links, path, perPage, to, total`). `BuyerOrder` is `order: Order` plus `proxy`, `cashback`, `debitBonusTransaction`, `creditBonusTransaction`.

```kotlin
val page = client.orders.list(page = 1)
println("${page.meta.total} orders")
```

## update

Changes rotation intervals and auto-renewal; `null` keeps a value.

```kotlin
suspend fun update(id: Long, rotateIpFreq: Int? = null, rotateCityFreq: Int? = null, prolongPeriod: Int? = null): Order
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
      Minutes, 0–60; <code>
        0
      </code>
      
       — off.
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
      Hours: 0, 2, 8, 12 or 24; <code>
        0
      </code>
      
       — off.
    </td>
  </tr>
  
  <tr>
    <td>
      <code>
        prolongPeriod
      </code>
    </td>
    
    <td>
      <code>
        Int?
      </code>
    </td>
    
    <td>
      Auto-renewal period, days; <code>
        0
      </code>
      
       turns it off (sent as <code>
        null
      </code>
      
      ).
    </td>
  </tr>
</tbody>
</table>

```kotlin
val order = client.orders.update(id, prolongPeriod = 30)
```

Errors: `ValidationException` (`The selected renewal period is not available.`, `Renewal is not available.`), `ApiException` 400 `Proxy expired.`.

## rotate

Queues an IP rotation. Once per 60 s per order.

```kotlin
suspend fun rotate(id: Long): OrderRotation // (rotateIpAvailableIn: Int)
```

```kotlin
val next = client.orders.rotate(id).rotateIpAvailableIn
```

Errors: `RateLimitException` (cooldown), `ApiException` 400 (no IP rotation, or not active).

## credentials

Current connection settings of an active order. 10 requests per minute per user.

```kotlin
suspend fun credentials(id: Long): Credentials // (protocol, host, port, login, password)
```

```kotlin
val (protocol, host, port, login, password) = client.orders.credentials(id)
```

Errors: `ApiException` 400 `Order is not on sale`.

## externalIp

The IP address seen through the proxy. Can take about 10 s.

```kotlin
suspend fun externalIp(id: Long): ExternalIp // (ip: String)
```

```kotlin
val ip = client.orders.externalIp(id).ip
```

Errors: `ApiException` 400 (not active, IP not determined).

## vpnConfig

Downloads the OpenVPN configuration of an active order whose provider supports it.

```kotlin
suspend fun vpnConfig(id: Long): VpnConfig // (contentType: String, filename: String?, bytes: ByteArray)
```

`contentType` is `text/plain` (a `config.ovpn`) or `application/zip`, depending on the provider.

```kotlin
import java.io.File

val file = client.orders.vpnConfig(id)
File(file.filename ?: "config.ovpn").writeBytes(file.bytes)
```

Errors: `ApiException` 400 (not active, no VPN), `ApiException` 500 (invalid provider answer).

## changeProtocol

Switches the proxy to another protocol, at most twice per order. Credentials or even the proxy may change: apply the `to` values.

```kotlin
suspend fun changeProtocol(id: Long, protocol: Protocol): ProtocolChange
```

`ProtocolChange`: `id, orderId, changes, createdAt, updatedAt`; `changes` holds `protocol, login, password, host, port, proxyId`, each a `Change(from, to)` or `null` when unchanged.

```kotlin
val changes = client.orders.changeProtocol(id, Protocol.SOCKS5).changes
```

Errors: `ApiException` 400 `Protocol change is not available.`, `RateLimitException` (a change in progress, `retryAfter` `null`), `ValidationException`.

## recover

Queues a recovery of a non-working private proxy: health check, reboot, check again and, with `replaceAllowed`, a replacement.

```kotlin
suspend fun recover(id: Long, replaceAllowed: Boolean): ProxyRecovery
```

`ProxyRecovery`: `id, orderId, replaceAllowed, state, precheck, reboot, postcheck, replace, replaceChanges, status, ticketId, availableIn, createdAt, updatedAt`. `status` is `null` while in progress.

```kotlin
val recovery = client.orders.recover(id, replaceAllowed = false)
```

Errors: `ApiException` 400 `Recovery is not supported.` / `Order is not on sale`, `RateLimitException` (the previous recovery is not finished, or the reboot interval).

## recovery

A recovery; poll it until `status` is not `null`.

```kotlin
suspend fun recovery(recoveryId: Long): ProxyRecovery
```

```kotlin
val status = client.orders.recovery(7).status
```

Errors: `NotFoundException` `ProxyRecovery not found.`.

## feedback

Creates the order feedback, or updates it; `null` keeps a value.

```kotlin
suspend fun feedback(id: Long, rating: Boolean? = null, review: String? = null): Feedback
```

`Feedback`: `id, orderId, rating, review, createdAt, updatedAt`. `review` is 4–255 characters.

```kotlin
client.orders.feedback(id, rating = true, review = "Stable and fast")
```

Errors: `ValidationException`.
