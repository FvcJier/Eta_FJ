package io.github.mangi.eta.ui.screens.providers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.repository.BalanceEndpoint
import io.github.mangi.eta.data.repository.BalanceError
import io.github.mangi.eta.data.repository.BalanceException
import io.github.mangi.eta.data.repository.BalanceGateway
import io.github.mangi.eta.data.repository.BalanceScope
import io.github.mangi.eta.data.repository.ProviderBalance
import io.github.mangi.eta.data.repository.ProviderBalanceRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.glassOverlayTextFieldColors
import java.text.NumberFormat
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog

@Composable
internal fun ProviderBalanceControls(draft: ProviderConfigDraft, enabled: Boolean) {
    if (draft.authMode != ProviderAuthModes.API_KEY) return
    val endpoint = remember(draft.baseUrl) { BalanceEndpoint.from(draft.baseUrl) } ?: return
    // A different key or origin must not receive the previous request's result.
    key(endpoint, draft.apiKey) {
        ProviderBalanceRows(endpoint, draft.apiKey, enabled)
    }
}

@Composable
private fun ProviderBalanceRows(endpoint: BalanceEndpoint, apiKey: String, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var balance by remember { mutableStateOf<ProviderBalance?>(null) }
    var error by remember { mutableStateOf<BalanceException?>(null) }
    var loading by remember { mutableStateOf(false) }
    var showAccountDialog by remember { mutableStateOf(false) }

    fun query(load: suspend () -> ProviderBalance) {
        if (loading) return
        loading = true
        error = null
        balance = null
        scope.launch {
            try {
                balance = load()
            } catch (failure: BalanceException) {
                error = failure
            } finally {
                loading = false
            }
        }
    }

    val summary = when {
        loading -> stringResource(R.string.provider_balance_loading)
        balance != null -> requireNotNull(balance).summary()
        error != null -> requireNotNull(error).summary()
        else -> null
    }
    val checkBalance = { query { ProviderBalanceRepository.query(endpoint, apiKey) } }
    val title = stringResource(R.string.provider_balance_action)
    val canQuery = enabled && !loading && apiKey.isNotBlank()
    BasicComponent(title = title, summary = summary, enabled = canQuery, onClick = checkBalance)
    val canQueryMetaAccount = endpoint.gateway == BalanceGateway.META && !loading &&
        (apiKey.isBlank() || balance != null || error != null)
    if (canQueryMetaAccount) {
        val accountTitle = stringResource(R.string.provider_balance_account)
        BasicComponent(title = accountTitle, enabled = enabled, onClick = { showAccountDialog = true })
    }
    if (showAccountDialog) {
        MetaAccountBalanceDialog(
            onDismiss = { showAccountDialog = false },
            onConfirm = { userId, token ->
                showAccountDialog = false
                query { ProviderBalanceRepository.queryMetaAccount(endpoint, userId, token) }
            },
        )
    }
}

@Composable
private fun ProviderBalance.summary(): String {
    val label = stringResource(
        when (scope) {
            BalanceScope.ACCOUNT -> R.string.provider_balance_account
            BalanceScope.API_KEY -> R.string.provider_balance_api_key
            BalanceScope.SUBSCRIPTION -> R.string.provider_balance_subscription
        },
    )
    if (unlimited) return stringResource(R.string.provider_balance_unlimited, label)
    val value = amount ?: return stringResource(R.string.provider_balance_missing, label)
    val locale = LocalConfiguration.current.locales[0]
    val formatted = NumberFormat.getNumberInstance(locale).apply {
        maximumFractionDigits = 8
    }.format(value)
    val display = unit?.let { "$formatted $it" }
        ?: stringResource(R.string.provider_balance_raw_unit, formatted)
    return stringResource(R.string.provider_balance_value, label, display)
}

@Composable
private fun BalanceException.summary(): String = when (error) {
    BalanceError.AUTH -> stringResource(R.string.provider_balance_auth_error)
    BalanceError.NETWORK -> stringResource(R.string.provider_balance_network_error)
    BalanceError.RESPONSE -> stringResource(R.string.provider_balance_response_error)
    BalanceError.HTTP -> stringResource(R.string.provider_balance_http_error, httpCode ?: 0)
}

@Composable
private fun MetaAccountBalanceDialog(
    onDismiss: () -> Unit,
    onConfirm: (Long, String) -> Unit,
) {
    var userId by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    val parsedId = userId.toLongOrNull()?.takeIf { it > 0 }
    val canConfirm = parsedId != null && token.isNotBlank()
    val title = stringResource(R.string.provider_balance_account)
    val hint = stringResource(R.string.provider_balance_account_hint)
    val confirmText = stringResource(R.string.provider_balance_action)
    val submit = { if (parsedId != null && token.isNotBlank()) onConfirm(parsedId, token) }
    val fields: @Composable ColumnScope.() -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val changeId: (String) -> Unit = { userId = it.filter { c -> c in '0'..'9' }.take(19) }
            val idLabel = stringResource(R.string.provider_balance_user_id)
            val tokenLabel = stringResource(R.string.provider_balance_access_token)
            val idKeyboard = KeyboardOptions(keyboardType = KeyboardType.Number)
            val tokenKeyboard = KeyboardOptions(keyboardType = KeyboardType.Password)
            TextField(
                userId, changeId, label = idLabel, singleLine = true, keyboardOptions = idKeyboard,
                modifier = Modifier.fillMaxWidth(), colors = glassOverlayTextFieldColors(),
            )
            TextField(
                token, { token = it.take(512) },
                label = tokenLabel,
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = tokenKeyboard,
                modifier = Modifier.fillMaxWidth(),
                colors = glassOverlayTextFieldColors(),
            )
        }
    }
    GlassDialog(
        show = true, title = title, summary = hint, backdrop = currentGlassOverlayBackdrop(),
        onDismissRequest = onDismiss,
    ) {
        Column {
            fields()
            DialogActions(
                confirmText = confirmText, confirmEnabled = canConfirm, onConfirm = submit,
                onCancel = onDismiss, modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}
