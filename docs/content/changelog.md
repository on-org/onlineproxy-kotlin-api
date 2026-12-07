---
title: Changelog
description: Release notes of onlineproxy-kotlin-api.
navigation:
  order: 6
---

The full history is in [CHANGELOG.md](https://github.com/on-org/onlineproxy-kotlin-api/blob/main/CHANGELOG.md).

## 1.0.0

First release.

- `io.github.s00d:onlineproxy-kotlin:1.0.0`, package `ru.onlineproxy.kotlin`. Kotlin/JVM, Java 11+.
- One client, `OnlineProxy(apiKey)`, with four sections of `suspend` functions: `client.client` (Client API), `client.sale`, `client.orders`, `client.account` — the whole buyer API.
- Standalone: `java.net.http` behind an injectable `Transport`, kotlinx-serialization; blocking calls run on an injectable dispatcher.
- Typed models; money stays a decimal string. Exceptions by HTTP status: `ApiException`, `AuthException`, `BannedException`, `NotFoundException`, `ValidationException`, `RateLimitException` (`retryAfter`), `TransportException`.
- `MockOnlineProxy` (`ru.onlineproxy.kotlin.mock`), an offline fake of the API for your tests — see [Testing](/testing).
