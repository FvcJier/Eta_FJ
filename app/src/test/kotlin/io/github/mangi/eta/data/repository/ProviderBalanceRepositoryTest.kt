package io.github.mangi.eta.data.repository

import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderBalanceRepositoryTest {
    @Test
    fun usaZeroUsesExistingKeyAndDisplaysOnlyExplicitWalletAsAccountBalance() = runBlocking {
        val endpoint = endpoint("https://usa0.top/v1/responses?unused=value")
        val seen = mutableListOf<Request>()
        val wallet = ProviderBalanceRepository.query(endpoint, "fixture-key", client(seen) {
            200 to """{"mode":"unrestricted","balance":2.45,"remaining":2.45,"unit":"USD"}"""
        })
        assertEquals(ProviderBalance(BalanceScope.ACCOUNT, BigDecimal("2.45"), "USD"), wallet)
        assertEquals("https://usa0.top/v1/usage", seen.single().url.toString())
        assertEquals("Bearer fixture-key", seen.single().header("Authorization"))
        assertEquals("GET", seen.single().method)

        val limited = ProviderBalanceRepository.query(endpoint, "fixture-key", client {
            200 to """{"mode":"quota_limited","quota":{"remaining":0,"unit":"USD"},"balance":99}"""
        })
        assertEquals(ProviderBalance(BalanceScope.API_KEY, BigDecimal.ZERO, "USD"), limited)
        val subscription = ProviderBalanceRepository.query(endpoint, "fixture-key", client {
            200 to """{"mode":"unrestricted","planName":"Plan","subscription":{},"remaining":5,"unit":"USD"}"""
        })
        assertEquals(ProviderBalance(BalanceScope.SUBSCRIPTION, BigDecimal("5"), "USD"), subscription)
    }

    @Test
    fun metaUsesWalletOnlyWhenExposedAndFormatsWithProviderUnits() = runBlocking {
        val seen = mutableListOf<Request>()
        val endpoint = endpoint("https://meta-api.com/v1")
        val result = ProviderBalanceRepository.query(endpoint, "fixture-key", client(seen) { request ->
            when (request.url.encodedPath) {
                "/api/usage/token/" -> 200 to """
                    {"code":true,"data":{"unlimited_quota":true,"total_available":0,
                        "user_quota":{"total_available":1250000}}}
                """.trimIndent()
                "/api/status" -> 200 to """
                    {"success":true,"data":{"quota_per_unit":500000,"quota_display_type":"CUSTOM",
                        "custom_currency_symbol":"⚡️","custom_currency_exchange_rate":1}}
                """.trimIndent()
                else -> error("Unexpected endpoint")
            }
        })
        assertEquals(ProviderBalance(BalanceScope.ACCOUNT, BigDecimal("2.5"), "⚡️"), result)
        assertEquals("Bearer fixture-key", seen[0].header("Authorization"))
        assertNull(seen[1].header("Authorization"))
        assertTrue(seen.all { it.url.host == "meta-api.com" })
    }

    @Test
    fun metaUnlimitedKeyIsNotAnUnlimitedWalletAndMissingDisplaySettingsKeepRawQuota() = runBlocking {
        val endpoint = endpoint("https://meta-api.vip")
        val seen = mutableListOf<Request>()
        val unlimited = ProviderBalanceRepository.query(endpoint, "fixture-key", client(seen) {
            200 to """{"success":true,"data":{"total_available":0,"unlimited_quota":true}}"""
        })
        assertEquals(ProviderBalance(BalanceScope.API_KEY, unlimited = true), unlimited)
        assertEquals(1, seen.size)

        val raw = ProviderBalanceRepository.query(endpoint, "fixture-key", client { request ->
            if (request.url.encodedPath == "/api/status") 503 to ""
            else 200 to """{"success":true,"data":{"total_available":300,"unlimited_quota":false}}"""
        })
        assertEquals(ProviderBalance(BalanceScope.API_KEY, BigDecimal("300")), raw)
    }

    @Test
    fun metaAccountQueryUsesSeparateAccessTokenAndRejectsAnUnexpectedUser() = runBlocking {
        val seen = mutableListOf<Request>()
        val endpoint = endpoint("https://cn.meta-api.vip/api")
        val http = client(seen) { request ->
            if (request.url.encodedPath == "/api/status") 200 to
                """{"success":true,"data":{"quota_per_unit":500000,"quota_display_type":"USD"}}"""
            else 200 to """{"success":true,"data":{"id":17,"quota":250000}}"""
        }
        val amount = ProviderBalanceRepository.queryMetaAccount(endpoint, 17, "access-fixture", http)
        assertEquals(ProviderBalance(BalanceScope.ACCOUNT, BigDecimal("0.5"), "USD"), amount)
        assertEquals("/api/user/self", seen.first().url.encodedPath)
        assertEquals("Bearer access-fixture", seen.first().header("Authorization"))
        assertEquals("17", seen.first().header("New-Api-User"))
        assertNull(seen.last().header("Authorization"))
        assertFalse(seen.last().headers.names().contains("New-Api-User"))

        val error = runCatching { ProviderBalanceRepository.queryMetaAccount(endpoint, 18, "access-fixture", http) }
            .exceptionOrNull() as BalanceException
        assertEquals(BalanceError.RESPONSE, error.error)
    }

    @Test
    fun onlyRecognizedHttpsOriginsAreAcceptedAndErrorPayloadsAreNotDisplayed() = runBlocking {
        assertNull(BalanceEndpoint.from("http://usa0.top/v1"))
        assertNull(BalanceEndpoint.from("https://usa0.top.other.test/v1"))
        assertNull(BalanceEndpoint.from("https://usa0.top@other.test/v1"))
        assertNull(BalanceEndpoint.from("https://usa0.top:8443/v1"))
        assertEquals("zeroteamo.com", endpoint("https://zeroteamo.com/v1").origin.host)
        val failure = runCatching {
            ProviderBalanceRepository.query(endpoint("https://usa0.top"), "fixture-key", client {
                401 to """{"error":"hidden credential detail"}"""
            })
        }.exceptionOrNull() as BalanceException
        assertEquals(BalanceError.AUTH, failure.error)
        assertNull(failure.message)
    }

    private fun endpoint(url: String): BalanceEndpoint = requireNotNull(BalanceEndpoint.from(url))

    private fun client(
        seen: MutableList<Request> = mutableListOf(),
        respond: (Request) -> Pair<Int, String>,
    ): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        seen += request
        val (status, body) = respond(request)
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("Fixture response")
            .body(body.toResponseBody())
            .build()
    }.build()
}
