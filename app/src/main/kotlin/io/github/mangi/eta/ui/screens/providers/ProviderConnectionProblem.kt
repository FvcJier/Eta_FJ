package io.github.mangi.eta.ui.screens.providers

import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import java.io.InterruptedIOException
import java.net.UnknownHostException

internal enum class ProviderConnectionProblem {
    Authentication,
    Dns,
    Timeout,
}

internal fun Throwable.providerConnectionProblem(): ProviderConnectionProblem? {
    val causes = generateSequence(this) { failure -> failure.cause?.takeUnless { it === failure } }.take(12)
    for (failure in causes) {
        when (failure) {
            is AgentModelFailure -> when (failure.code) {
                "HTTP_401", "PROVIDER_AUTH_FAILED", "OAUTH_UNAUTHORIZED" -> return ProviderConnectionProblem.Authentication
                "MODEL_TIMEOUT" -> return ProviderConnectionProblem.Timeout
            }
            is UnknownHostException -> return ProviderConnectionProblem.Dns
            is InterruptedIOException -> return ProviderConnectionProblem.Timeout
        }
    }
    return null
}
