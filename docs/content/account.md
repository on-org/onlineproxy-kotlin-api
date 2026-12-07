---
title: Account
description: Money and bonus balances, purchase check, rental periods and the service fee — client.account.
navigation:
  order: 4
---

All methods can throw `AuthException`, `BannedException`, `RateLimitException` and `TransportException`.

## payment

Money and bonus balances.

```kotlin
suspend fun payment(): Balances // (payment: Payment?, bonus: Bonus?)
```

`Payment`: `id, idUser, spent, incomeUsd, incomeNow, createdAt, updatedAt, balance` — the amounts are JSON **numbers** here, unlike everywhere else, so they are `BigDecimal`. `Bonus`: `id, userId, balance, createdAt, updatedAt` with `balance` a decimal string; `null` until the first bonus. For the money balance as a string use [`client.balance()`](/client#balance).

```kotlin
val (payment, bonus) = client.account.payment()
```

## checkBalance

Whether the balances cover `count` proxies at `price` each, and how the payment would be split (bonus balance first).

```kotlin
suspend fun checkBalance(price: String, count: Int): BalanceCheck
```

| Param | Type | Description |
|---|---|---|
| `price` | `String` | Price of one proxy, USD. |
| `count` | `Int` | 1–10. |

`BalanceCheck`: `enough, lack, bonusUsage, bonusLeft, bonusCredit, balanceUsage, balanceLeft`, amounts as decimal strings.

```kotlin
val check = client.account.checkBalance("2.50", 3)
if (!check.enough) println("top up ${check.lack} USD")
```

Errors: `ValidationException`, `ApiException` with `status` 200 for a billing error (`Payment not found!`).

## periods

Rental periods in days. Deprecated by the server: prefer [`sale.pools()`](/sale#pools).

```kotlin
suspend fun periods(): List<Int>
```

```kotlin
val periods = client.account.periods() // [1, 7, 14, 30]
```

## fee

The service fee included in catalog prices: `percent` of the price (`BigDecimal`), at least `min` (a decimal string). Purchases below `min` are refused.

```kotlin
suspend fun fee(): Fee
```

```kotlin
val (percent, min) = client.account.fee()
```
