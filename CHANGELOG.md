# Changelog

## 1.0.0

First release, a port of `onlinesim-kotlin-api` to the OnlineProxy API.

- `io.github.s00d:onlineproxy-kotlin:1.0.0`, package `ru.onlineproxy.kotlin`. Kotlin/JVM, Java 11+.
- `OnlineProxy(apiKey, baseUrl, lang, timeout, transport, dispatcher)` with four sections of `suspend` functions:
  `client.client` (Client API: `balance`, `filters`, `tariffs`, `order`, `proxies`, `proxy`, `updateProxy`, `rotateCity`,
  `fingerprintProfiles`, `setFingerprint`, `rotate`), `client.sale` (`catalog`, `countries`, `pools`, `offer`,
  `orderMany`, `batchOrder`, `subscribe`, `deferredOrders`, `createDeferredOrder`), `client.orders` (`list`, `update`,
  `rotate`, `credentials`, `externalIp`, `vpnConfig`, `changeProtocol`, `recover`, `recovery`, `feedback`) and
  `client.account` (`payment`, `checkBalance`, `periods`, `fee`).
- Standalone: `java.net.http` behind an injectable `Transport`, kotlinx-serialization for JSON; blocking calls run on an
  injectable dispatcher (`Dispatchers.IO` by default).
- Typed models with camelCase properties; money stays a decimal string, except `account.payment()` amounts and
  `account.fee().percent` (`BigDecimal`, the server sends numbers). Lists the server may send as objects with numeric
  keys are always lists.
- Exceptions by HTTP status: `ApiException` (`status`, `message`, `errors`, `body`) with `AuthException` (401/403),
  `BannedException` (456), `NotFoundException` (404), `ValidationException` (422), `RateLimitException` (429,
  `retryAfter`); `TransportException` for network errors, timeouts, non-JSON bodies and unexpected shapes; all extend
  `OnlineProxyException`.
- `MockOnlineProxy` (`ru.onlineproxy.kotlin.mock`): an in-process fake of the API for offline tests — balance, offers,
  orders, cooldowns on an injected clock, `failNext`, request log. See the
  [testing guide](https://on-org.github.io/onlineproxy-kotlin-api/testing).
- Docs site, CI (JDK 17/21/25, ktlint, tests, docs examples compiled against the SDK, smoke test of the published
  artifact on Java 11), release workflow publishing to Maven Central.
