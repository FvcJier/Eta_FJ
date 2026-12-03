package io.github.mangi.eta.ui.screens.providers

import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.auth.ProviderCredentialBinding
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.repository.catalog.RemoteModelFetcher
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderConnectionProblemTest {
    @Test
    fun diagnosesHttpAuthenticationButKeepsForbiddenSeparate() = runBlocking {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            val status = if (exchange.requestURI.path.startsWith("/auth/")) 401 else 403
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            assertEquals(ProviderConnectionProblem.Authentication, failure("$url/auth/v1").providerConnectionProblem())
            assertNull(failure("$url/forbidden/v1").providerConnectionProblem())
            assertEquals(2, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun diagnosesDnsWithoutSendingAnHttpRequest() = runBlocking {
        val client = OkHttpClient.Builder().dns { throw UnknownHostException() }.build()
        assertEquals(ProviderConnectionProblem.Dns, failure("http://missing.invalid/v1", client).providerConnectionProblem())
    }

    @Test
    fun diagnosesDelayedResponseAsTimeoutAfterOneRequest() = runBlocking {
        val requests = AtomicInteger()
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { exchange ->
            requests.incrementAndGet()
            release.await(5, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        try {
            val client = OkHttpClient.Builder().readTimeout(400, TimeUnit.MILLISECONDS).build()
            val failure = failure("http://127.0.0.1:${server.address.port}/v1", client)
            assertEquals(ProviderConnectionProblem.Timeout, failure.providerConnectionProblem())
            assertEquals(1, requests.get())
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    private suspend fun failure(baseUrl: String, client: OkHttpClient = OkHttpClient()): Throwable {
        val provider = CustomProviderSetting(id = "fixture", name = "Fixture", baseUrl = baseUrl)
        return requireNotNull(RemoteModelFetcher.fetchCatalog(provider, client, noOAuth).exceptionOrNull())
    }

    private val noOAuth = object : RemoteModelFetcher.Credentials {
        override fun binding(providerId: String, authMode: String): ProviderCredentialBinding = error("Unexpected OAuth")
        override fun isCurrent(binding: ProviderCredentialBinding): Boolean = error("Unexpected OAuth")
        override fun accessToken(providerId: String, authMode: String, controller: AgentRunController, rejected: String?): String =
            error("Unexpected OAuth")
    }
}
