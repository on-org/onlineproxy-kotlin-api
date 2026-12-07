# Sale

> Catalog, pools, purchases, batch orders, stock subscriptions and deferred orders — client.sale.

The sale part of the cabinet API (`https://onlineproxy.io/api/v1`). Prices are grouped into pools: one per period, country, type and price. Buy at a pool `price` exactly.

Filters are a `ProxyFilter` — lists (empty = any) plus `cityRotation`. The server echoes stored filters as `SaleFilters` (`geoCountry`, …, `cityRotation`, every property present).

All methods except `catalog` and `countries` need a token and can throw `AuthException`, `BannedException`, `RateLimitException` (120 requests per minute) and `TransportException`.

## catalog

Public price overview per country. No token needed.

```kotlin
suspend fun catalog(): List<CatalogItem>
```

`CatalogItem`: `country`, `types: List<CatalogTypePrice>` (`type`, `price`), `periods: List<CatalogPeriod>` (`period`, `types`). `price` is `null` when not in stock.

```kotlin
val catalog = client.sale.catalog()
```

## countries

Country codes enabled for the catalog, sorted. No token needed. Not the list of countries in stock.

```kotlin
suspend fun countries(): List<String>
```

```kotlin
val codes = client.sale.countries() // [AD, AE, …]
```

## pools

Sale pools with the stock at each price.

```kotlin
suspend fun pools(filter: ProxyFilter = ProxyFilter(), period: Int? = null): List<Pool>
```

`period`: 1, 7, 14 or 30. `Pool`: `filters` (`geoCountry`, `type`), `count`, `price`, `period`.

```kotlin
val pools = client.sale.pools(ProxyFilter(geoCountry = listOf("DE")), period = 7)
```

Errors: `ValidationException`.

## offer

What `count` purchases of a pool would get. The type is a single value here, so it is a parameter; `filters.type` must be empty.

```kotlin
suspend fun offer(type: ProxyType, period: Int, price: String, count: Int, filters: ProxyFilter = ProxyFilter()): Offer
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
        type
      </code>
    </td>
    
    <td>
      <code>
        ProxyType
      </code>
    </td>
    
    <td>
      <code>
        PRIVATE
      </code>
      
       or <code>
        SHARED
      </code>
      
      .
    </td>
  </tr>
  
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
      Days: 1, 7, 14 or 30.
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
      A pool price.
    </td>
  </tr>
  
  <tr>
    <td>
      <code>
        count
      </code>
    </td>
    
    <td>
      <code>
        Int
      </code>
    </td>
    
    <td>
      1–10.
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
      Pool filters without <code>
        type
      </code>
      
      .
    </td>
  </tr>
</tbody>
</table>

`Offer`: `geoCity: List<String>`, `geoOperator: List<String>`, `rotate: OfferRotate?` (`configurable`, `freq`), `network` (`3g`, `4g`, `5g`), `vpn`, `fingerprintSupported`.

```kotlin
val offer = client.sale.offer(ProxyType.SHARED, 7, "5.00", 2, ProxyFilter(geoCountry = listOf("US")))
```

Errors: `ApiException` 400 `No proxies available to order` (no pool at this price or not enough stock), `ValidationException`.

## orderMany

Buys one proxy from a pool and debits the balance (bonus balance first, up to 30 % of the price). Synchronous: returns the created order.

```kotlin
suspend fun orderMany(
    period: Int,
    price: String,
    filters: ProxyFilter = ProxyFilter(),
    proxyId: Long? = null,
    referrerShopId: String? = null,
): Order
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
      
      , <code>
        price
      </code>
    </td>
    
    <td>
      <code>
        Int
      </code>
      
      , <code>
        String
      </code>
    </td>
    
    <td>
      The pool's period and exact price.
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
      Pool filters.
    </td>
  </tr>
  
  <tr>
    <td>
      <code>
        proxyId
      </code>
      
      , <code>
        referrerShopId
      </code>
    </td>
    
    <td>
      <code>
        Long?
      </code>
      
      , <code>
        String?
      </code>
    </td>
    
    <td>
      Showcase purchase of a seller's proxy: both together.
    </td>
  </tr>
</tbody>
</table>

```kotlin
val order = client.sale.orderMany(1, "2.50", ProxyFilter(geoCountry = listOf("DE")))
```

Errors: `ApiException` 400 `Insufficient funds.` / `No proxies available to order`, `ApiException` with `status` 200 for a billing error (`Payment not found!`), `ValidationException`.

## batchOrder

Queues the purchase of 2–10 proxies from one pool. A background job buys them; the created orders carry `batchOrderId`.

```kotlin
suspend fun batchOrder(period: Int, price: String, count: Int, filters: ProxyFilter = ProxyFilter()): BatchOrder
```

`BatchOrder`: `id, userId, filters, period, price, count, status, createdAt, updatedAt`; `status` is `new` in this answer.

```kotlin
val batch = client.sale.batchOrder(7, "5.00", 3, ProxyFilter(geoCountry = listOf("US")))
```

Errors: `ApiException` 400 `Insufficient funds.` / `No proxies available to order`, `ApiException` status 200 (billing), `ValidationException`.

## subscribe

E-mail notification once matching proxies are in stock.

```kotlin
suspend fun subscribe(email: String, filters: ProxyFilter = ProxyFilter(), period: Int? = null): Subscription
```

An identical open subscription is returned unchanged. `Subscription`: `id, userId, email, filters, period, checkAt, satisfiedAt, createdAt, updatedAt`.

```kotlin
val sub = client.sale.subscribe("me@example.com", ProxyFilter(geoCountry = listOf("FR")))
```

Errors: `ApiException` 400 `Proxy in stock` (buy instead), `RateLimitException` with `retryAfter` `null` at 25 subscriptions, `ValidationException`.

## deferredOrders

Your deferred orders, not paginated.

```kotlin
suspend fun deferredOrders(status: String? = null, recent: Boolean? = null): List<DeferredOrder>
```

`recent = true` — only those updated within 30 minutes. `status`: `new`, `pending`, `success`, `missing`, `low_balance`, `failed`, `expired`.

```kotlin
val pending = client.sale.deferredOrders(status = "pending")
```

## createDeferredOrder

Saves a purchase to run after a balance top-up that references its id. No balance check, no debit now.

```kotlin
suspend fun createDeferredOrder(
    period: Int,
    price: String,
    filters: ProxyFilter = ProxyFilter(),
    proxyId: Long? = null,
    referrerShopId: String? = null,
): DeferredOrder
```

`DeferredOrder`: `id, userId, paymentOrderId, shopUserId, proxyId, filters, period, price, testAllowReal, status, orderId, createdAt, updatedAt`.

```kotlin
val deferred = client.sale.createDeferredOrder(30, "40.00", ProxyFilter(geoCountry = listOf("DE")))
```

Errors: `ApiException` 400 `No proxies available to order` (no pool at this price), `ValidationException`.
