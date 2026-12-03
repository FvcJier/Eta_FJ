package io.github.mangi.eta.data.repository

import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal enum class BalanceScope {
    ACCOUNT, API_KEY, SUBSCRIPTION,
}

internal data class ProviderBalance(
    val scope: BalanceScope,
    val amount: BigDecimal? = null,
    val unit: String? = null,
    val unlimited: Boolean = false,
)

internal enum class BalanceError {
    AUTH, NETWORK, RESPONSE, HTTP,
}

internal class BalanceException(val error: BalanceError, val httpCode: Int? = null) : IOException()

internal enum class BalanceGateway {
    USA_ZERO, META,
}

@ConsistentCopyVisibility
internal data class BalanceEndpoint private constructor(val gateway: BalanceGateway, val origin: HttpUrl) {
    fun path(value: String): HttpUrl = origin.newBuilder().encodedPath(value).build()

    companion object {
        fun from(baseUrl: String): BalanceEndpoint? {
            val url = baseUrl.trim().toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            val gateway = when (url.host) {
                "usa0.top", "zeroteamo.com" -> BalanceGateway.USA_ZERO
                "meta-api.com", "meta-api.vip", "cn.meta-api.vip" -> BalanceGateway.META
                else -> return null
            }
            return BalanceEndpoint(gateway, url.newBuilder().encodedPath("/").query(null).fragment(null).build())
        }
    }
}

internal object ProviderBalanceRepository {
    private const val MAX_BODY_BYTES = 512L * 1024L
    private val client by lazy {
        AgentHttpClient.client.newBuilder()
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun query(
        endpoint: BalanceEndpoint,
        apiKey: String,
        http: OkHttpClient = client,
    ): ProviderBalance {
        val isolated = http.withoutRedirects()
        return when (endpoint.gateway) {
            BalanceGateway.USA_ZERO -> parseUsaZero(
                isolated.readJson(request(endpoint.path("/v1/usage"), apiKey)),
            )
            BalanceGateway.META -> {
                val root = isolated.readJson(request(endpoint.path("/api/usage/token/"), apiKey))
                val quota = parseMetaApiKey(root)
                if (quota.amount == null) quota else quota.withDisplayUnit(metaStatus(isolated, endpoint))
            }
        }
    }

    suspend fun queryMetaAccount(
        endpoint: BalanceEndpoint,
        userId: Long,
        accessToken: String,
        http: OkHttpClient = client,
    ): ProviderBalance {
        require(endpoint.gateway == BalanceGateway.META && userId > 0)
        val isolated = http.withoutRedirects()
        val accountRequest = request(endpoint.path("/api/user/self"), accessToken).newBuilder()
            .header("New-Api-User", userId.toString())
            .build()
        val account = parseMetaAccount(isolated.readJson(accountRequest), userId)
        return account.withDisplayUnit(metaStatus(isolated, endpoint))
    }

    private suspend fun metaStatus(http: OkHttpClient, endpoint: BalanceEndpoint): JsonObject? = try {
        http.readJson(request(endpoint.path("/api/status"))).objectAt("data")
    } catch (_: BalanceException) {
        // Raw quota is still useful when the server's display unit is unavailable.
        null
    }

    internal fun parseUsaZero(root: JsonObject): ProviderBalance {
        if (root["error"] is JsonObject) throw BalanceException(BalanceError.RESPONSE)
        val scope = when {
            root.text("mode") == "quota_limited" -> BalanceScope.API_KEY
            root.objectAt("subscription") != null -> BalanceScope.SUBSCRIPTION
            root.amount("balance") != null -> BalanceScope.ACCOUNT
            root.text("mode") == "unrestricted" && root.text("planName") != null -> BalanceScope.SUBSCRIPTION
            else -> throw BalanceException(BalanceError.RESPONSE)
        }
        val quota = root.objectAt("quota")
        val amount = when (scope) {
            BalanceScope.ACCOUNT -> root.amount("balance")
            BalanceScope.API_KEY -> quota?.amount("remaining") ?: root.amount("remaining")
            BalanceScope.SUBSCRIPTION -> root.amount("remaining")
        }
        val unit = (quota?.text("unit") ?: root.text("unit"))?.takeIf { it == "USD" || it == "CNY" }
        return ProviderBalance(scope, amount, unit)
    }

    internal fun parseMetaApiKey(root: JsonObject): ProviderBalance {
        val data = metaData(root)
        val wallet = data.objectAt("user_quota")?.amount("total_available")
        if (wallet != null) return ProviderBalance(BalanceScope.ACCOUNT, wallet)
        if ((data["unlimited_quota"] as? JsonPrimitive)?.booleanOrNull == true) {
            return ProviderBalance(BalanceScope.API_KEY, unlimited = true)
        }
        val remaining = data.amount("total_available") ?: throw BalanceException(BalanceError.RESPONSE)
        return ProviderBalance(BalanceScope.API_KEY, remaining)
    }

    internal fun parseMetaAccount(root: JsonObject, userId: Long): ProviderBalance {
        val data = metaData(root)
        if (data.text("id")?.toLongOrNull() != userId) throw BalanceException(BalanceError.RESPONSE)
        return ProviderBalance(
            BalanceScope.ACCOUNT,
            data.amount("quota") ?: throw BalanceException(BalanceError.RESPONSE),
        )
    }

    private fun metaData(root: JsonObject): JsonObject {
        if ((root["success"] as? JsonPrimitive)?.booleanOrNull == false ||
            (root["code"] as? JsonPrimitive)?.booleanOrNull == false
        ) throw BalanceException(BalanceError.AUTH)
        return root.objectAt("data") ?: throw BalanceException(BalanceError.RESPONSE)
    }

    private fun ProviderBalance.withDisplayUnit(status: JsonObject?): ProviderBalance {
        val raw = amount ?: return this
        val divisor = status?.amount("quota_per_unit")?.takeIf { it.signum() > 0 } ?: return this
        val (unit, multiplier) = when (status.text("quota_display_type")) {
            "USD" -> "USD" to BigDecimal.ONE
            "CNY" -> "CNY" to (status.amount("usd_exchange_rate") ?: return this)
            "CUSTOM" -> {
                val symbol = status.text("custom_currency_symbol")?.takeIf { it.isNotBlank() && it.length <= 8 }
                    ?: return this
                symbol to (status.amount("custom_currency_exchange_rate") ?: return this)
            }
            else -> return this
        }
        if (multiplier.signum() <= 0) return this
        return copy(amount = raw.divide(divisor, MathContext.DECIMAL128).multiply(multiplier), unit = unit)
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.amount(name: String): BigDecimal? = text(name)
        ?.takeIf { it.length <= 48 }
        ?.toBigDecimalOrNull()
        ?.takeIf { it.scale() in -12..18 }

    private fun JsonObject.objectAt(name: String): JsonObject? = this[name] as? JsonObject

    private fun OkHttpClient.withoutRedirects(): OkHttpClient =
        newBuilder().followRedirects(false).followSslRedirects(false).build()

    private fun request(url: HttpUrl, token: String? = null): Request {
        val builder = Request.Builder().url(url).get().header("Accept", "application/json")
        if (token != null) {
            val credential = token.trim()
            if (credential.isEmpty() || credential.any { it !in '!'..'~' }) {
                throw BalanceException(BalanceError.AUTH)
            }
            builder.header("Authorization", "Bearer $credential")
        }
        return builder.build()
    }

    private suspend fun OkHttpClient.readJson(request: Request): JsonObject =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(BalanceException(BalanceError.NETWORK))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) throw BalanceException(
                                if (it.code == 401 || it.code == 403) BalanceError.AUTH else BalanceError.HTTP,
                                it.code,
                            )
                            val body = try {
                                it.peekBody(MAX_BODY_BYTES + 1).bytes()
                            } catch (_: IOException) {
                                throw BalanceException(BalanceError.NETWORK)
                            }
                            if (body.size > MAX_BODY_BYTES) throw BalanceException(BalanceError.RESPONSE)
                            try {
                                Json.parseToJsonElement(body.decodeToString()) as? JsonObject
                                    ?: throw BalanceException(BalanceError.RESPONSE)
                            } catch (_: IllegalArgumentException) {
                                throw BalanceException(BalanceError.RESPONSE)
                            }
                        }
                    })
                }
            })
        }
}
