package ru.onlineproxy.kotlin

import kotlinx.serialization.json.JsonElement

/** Base of every exception thrown by the SDK. */
public open class OnlineProxyException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * The API answered with an error: a non-2xx status with a JSON body, or a 2xx body that is only `{"error": "…"}`
 * (billing errors of `sale.orderMany`, `sale.batchOrder`, `account.checkBalance`). Branch on the class or [status],
 * never on [message]: it is localized.
 *
 * @property status HTTP status (`200` for the billing quirk)
 * @property errors field path (dot notation, e.g. `filters.type`) → messages; empty unless the server sent `errors`
 * @property body the parsed response body
 */
public open class ApiException(
    public val status: Int,
    message: String,
    public val errors: Map<String, List<String>> = emptyMap(),
    public val body: JsonElement? = null,
) : OnlineProxyException(message)

/** 401 or 403: missing or wrong token, API access disabled, IP not allowed, or another account's resource. */
public class AuthException(
    status: Int,
    message: String,
    errors: Map<String, List<String>> = emptyMap(),
    body: JsonElement? = null,
) : ApiException(status, message, errors, body)

/** 456: the account is banned. */
public class BannedException(
    status: Int,
    message: String,
    errors: Map<String, List<String>> = emptyMap(),
    body: JsonElement? = null,
) : ApiException(status, message, errors, body)

/** 404: the id in the path does not exist. */
public class NotFoundException(
    status: Int,
    message: String,
    errors: Map<String, List<String>> = emptyMap(),
    body: JsonElement? = null,
) : ApiException(status, message, errors, body)

/** 422: validation failed; see [errors]. */
public class ValidationException(
    status: Int,
    message: String,
    errors: Map<String, List<String>> = emptyMap(),
    body: JsonElement? = null,
) : ApiException(status, message, errors, body)

/**
 * 429: rate limit or a per-proxy cooldown.
 *
 * @property retryAfter seconds from the `Retry-After` header; `null` when the server sent none (e.g. the
 *   subscription limit)
 */
public class RateLimitException(
    status: Int,
    message: String,
    errors: Map<String, List<String>> = emptyMap(),
    body: JsonElement? = null,
    public val retryAfter: Long? = null,
) : ApiException(status, message, errors, body)

/**
 * Network failure, request timeout, or a response that is not JSON (or not the expected shape) where JSON was
 * expected.
 *
 * @property status HTTP status, or `null` when no response arrived (network error, timeout)
 * @property body start of the response body (up to 500 chars), empty when none
 */
public class TransportException(
    message: String,
    public val status: Int? = null,
    public val body: String = "",
    cause: Throwable? = null,
) : OnlineProxyException(message, cause)
