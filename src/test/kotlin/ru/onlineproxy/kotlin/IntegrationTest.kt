package ru.onlineproxy.kotlin

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.net.URI
import java.net.http.HttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Opt-in integration test against a LOCAL backend, read-only calls only. Skipped unless both are set:
 * `ONLINEPROXY_IT_BASE=https://proxy.test/api/ ONLINEPROXY_IT_KEY=<token>`. A non-local host
 * is refused. Real time here (a real backend), unlike the unit tests.
 */
@EnabledIfEnvironmentVariable(named = "ONLINEPROXY_IT_BASE", matches = ".+")
@EnabledIfEnvironmentVariable(named = "ONLINEPROXY_IT_KEY", matches = ".+")
class IntegrationTest {
    private companion object {
        val BASE: String = System.getenv("ONLINEPROXY_IT_BASE") ?: ""
        val KEY: String = System.getenv("ONLINEPROXY_IT_KEY") ?: ""

        /** Test-only: local backends use a self-signed certificate. Never part of the SDK API. */
        val transport: Transport by lazy {
            val host = URI.create(BASE).host
            check(host == "localhost" || host == "127.0.0.1" || host.endsWith(".test") || host.endsWith(".localhost")) {
                "refusing non-local integration host $host"
            }
            val trustAll =
                object : X509TrustManager {
                    override fun checkClientTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                    ) = Unit

                    override fun checkServerTrusted(
                        chain: Array<X509Certificate>,
                        authType: String,
                    ) = Unit

                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
            val ssl =
                SSLContext
                    .getInstance(
                        "TLS",
                    ).apply { init(null, arrayOf<TrustManager>(trustAll), SecureRandom()) }
            HttpTransport(HttpClient.newBuilder().sslContext(ssl).build())
        }
        val client: OnlineProxy by lazy { OnlineProxy(KEY, BASE, transport = transport) }
    }

    @Test
    fun clientBalanceFiltersTariffsProxies() =
        runBlocking {
            assertTrue(Regex("^-?\\d+\\.\\d{2}$").matches(client.client.balance().balance))
            client.client.filters()
            client.client.tariffs().forEach { assertTrue(Regex("^\\d+\\.\\d{2}$").matches(it.price)) }
            client.client.proxies()
            Unit
        }

    @Test
    fun ordersListAndAccount() =
        runBlocking {
            assertEquals(
                15,
                client.orders
                    .list()
                    .meta.perPage,
            )
            client.account.payment()
            client.account.periods()
            client.account.fee()
            Unit
        }

    @Test
    fun saleCatalogAndCountriesWithoutAToken() =
        runBlocking {
            val anon = OnlineProxy(baseUrl = BASE, transport = transport)
            anon.sale.catalog()
            anon.sale.countries()
            Unit
        }

    @Test
    fun aWrongTokenIsAuthException() =
        runBlocking {
            val bad = OnlineProxy("0|wrong", BASE, transport = transport)
            assertFailsWith<AuthException> { bad.client.balance() }
            Unit
        }
}
