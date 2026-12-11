package io.github.mangi.eta.security

import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.ImageGenSettings
import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.WebToolsSettings
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import io.github.mangi.eta.data.repository.McpServerRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import io.github.mangi.eta.data.repository.WebToolsSettingsRepository
import java.util.concurrent.CopyOnWriteArraySet
import org.json.JSONArray

/**
 * 外发域名确认闸门。
 *
 * 判定逻辑全部委托给 [EgressPolicy]（纯函数），确认排队委托给 [EgressConfirmationQueue]；
 * 本对象只负责：
 * 1) 把 Prefs 的用户白名单、内置服务商与用户已配置 baseUrl 拼成预置域名集合；
 * 2) 命中非白名单时发出确认事件并等待用户裁决；
 * 3) 维护「本次会话已确认域名」与「记住该域名」的持久化。
 *
 * 白名单条目与确认记录只保存在内存与 App 私有偏好中；日志只记录用途与裁决结果，不记录域名本身。
 */
internal object EgressGuard {

    /** 等待用户确认的最长时间；超时按拒绝处理，避免请求线程无限挂起。 */
    const val CONFIRM_TIMEOUT_MS = 60_000L

    private val sessionGranted = CopyOnWriteArraySet<String>()

    /** 全局确认队列；Activity、磁贴与设置页共用。 */
    val queue = EgressConfirmationQueue()

    fun pendingRequests(): List<EgressTicket> = queue.pending()

    /**
     * 拦截一次外发。
     *
     * 返回 true 表示允许继续发出请求；返回 false 表示用户拒绝（或确认超时），调用方必须放弃本次请求。
     * 开关关闭、命中白名单或预置域名时立即返回 true，不产生确认事件。
     */
    suspend fun ensureAllowed(
        url: String,
        purpose: EgressPurpose = EgressPurpose.MODEL,
        timeoutMs: Long = CONFIRM_TIMEOUT_MS,
    ): Boolean {
        val decision = EgressPolicy.evaluate(
            url = url,
            allowlist = Prefs.egressAllowlist(),
            presetHosts = presetHosts(),
            sessionGranted = sessionGranted,
            enabled = Prefs.isEnabled(Prefs.Keys.EGRESS_CONFIRM_ENABLED),
            purpose = purpose,
        )
        return when (decision) {
            is EgressDecision.Allow -> true
            is EgressDecision.NeedsConfirmation -> requestConfirmation(decision, timeoutMs)
        }
    }

    /** 判定当前地址是否可直接放行（不弹确认）；用于不方便挂起等待的调用点。 */
    fun check(url: String, purpose: EgressPurpose = EgressPurpose.MODEL): Boolean {
        val decision = EgressPolicy.evaluate(
            url = url,
            allowlist = Prefs.egressAllowlist(),
            presetHosts = cachedPresetHosts(),
            sessionGranted = sessionGranted,
            enabled = Prefs.isEnabled(Prefs.Keys.EGRESS_CONFIRM_ENABLED),
            purpose = purpose,
        )
        return decision is EgressDecision.Allow
    }

    private suspend fun requestConfirmation(
        decision: EgressDecision.NeedsConfirmation,
        timeoutMs: Long,
    ): Boolean {
        AndroidAgentLogger.info(
            "Egress confirmation requested: purpose=${decision.purpose} reason=${decision.reason}",
        )
        val ticket = queue.open(decision.host, decision.purpose, decision.reason)
        EgressConfirmActivity.present(ticket)
        val approval = queue.await(ticket, timeoutMs)
        val granted = approval?.granted == true
        if (granted && decision.host.isNotEmpty()) {
            if (approval.remember) remember(decision.host) else sessionGranted += decision.host
        }
        AndroidAgentLogger.info("Egress confirmation resolved: purpose=${decision.purpose} granted=$granted")
        return granted
    }

    /** 用户对某条待确认请求的裁决；[remember] 会把域名写入持久白名单。 */
    fun resolve(requestId: Long, granted: Boolean, remember: Boolean = false) {
        queue.resolve(requestId, granted, remember)
    }

    fun resolveAll(granted: Boolean, remember: Boolean = false) {
        queue.resolveAll(granted, remember)
    }

    /** 清空本次会话的临时放行并拒绝仍在等待的请求；进入后台或应用锁重新上锁时调用。 */
    fun clearSessionGrants() {
        sessionGranted.clear()
        queue.cancelAll()
    }

    fun sessionGrantedHosts(): Set<String> = sessionGranted.toSet()

    /** 把域名写入持久白名单；只存主机，不存路径与凭据。 */
    fun remember(host: String): Boolean {
        val normalized = EgressHosts.parseEntry(host)?.host ?: return false
        val preferences = Prefs.localAgentPreferences() ?: return false
        val updated = (Prefs.egressAllowlist() + normalized).sorted()
        return runCatching {
            preferences.edit()
                .putString(Prefs.Keys.EGRESS_ALLOWLIST_JSON, JSONArray(updated).toString())
                .commit()
        }.getOrDefault(false)
    }

    fun forget(host: String): Boolean {
        val normalized = EgressHosts.parseEntry(host)?.host ?: return false
        val preferences = Prefs.localAgentPreferences() ?: return false
        val updated = Prefs.egressAllowlist()
            .filterNot { EgressHosts.parseEntry(it)?.host == normalized }
            .sorted()
        return runCatching {
            preferences.edit()
                .putString(Prefs.Keys.EGRESS_ALLOWLIST_JSON, JSONArray(updated).toString())
                .commit()
        }.getOrDefault(false)
    }

    /** 内置服务商域名 + 用户已配置 baseUrl；纯函数版本见 [presetHostsFrom]。 */
    suspend fun presetHosts(): Set<String> = presetHostsFrom(
        providers = runCatching { ProviderRepository.allProviders() }.getOrDefault(emptyList()),
        mcpServers = runCatching { McpServerRepository.servers() }.getOrDefault(emptyList()),
        webTools = runCatching { WebToolsSettingsRepository.settings() }.getOrDefault(WebToolsSettings()),
        speech = runCatching { SpeechSettingsRepository.settings() }.getOrDefault(SpeechSettings()),
        imageGen = runCatching { ImageGenSettingsRepository.settings() }.getOrDefault(ImageGenSettings()),
    )

    /** 进程内同步预置域名，供桌面入口判断空状态时使用，避免在广播/磁贴回调里挂起。 */
    fun cachedPresetHosts(): Set<String> = presetHostsFrom(providers = ProviderRepository.cachedProviders())

    /**
     * 预置域名集合。
     *
     * 内置 12 家服务商的 base URL 永远在集合内；用户自定义服务商的 baseUrl、MCP 服务器、
     * 自定义 Web 搜索/抓取地址与语音、图片生成端点一并加入，避免用户自己配的地址反复弹确认。
     */
    fun presetHostsFrom(
        providers: Collection<ProviderSetting> = emptyList(),
        mcpServers: Collection<McpServerSetting> = emptyList(),
        webTools: WebToolsSettings = WebToolsSettings(),
        speech: SpeechSettings = SpeechSettings(),
        imageGen: ImageGenSettings = ImageGenSettings(),
    ): Set<String> = buildSet {
        BuiltinProviders.PROVIDERS.forEach { add(it.baseUrl) }
        providers.forEach { add(it.baseUrl) }
        mcpServers.forEach { add(it.url) }
        add(webTools.deepSeek.baseUrl)
        add(webTools.customSearch.url)
        add(webTools.customFetch.url)
        add(speech.qwenAsr.endpoint())
        add(speech.qwenTts.endpoint())
        add(speech.doubaoAsr.baseUrl)
        add(speech.doubaoTts.baseUrl)
        add(speech.geminiTts.baseUrl)
        add(speech.minimaxTts.baseUrl)
        add(speech.mimoAsr.baseUrl)
        add(speech.mimoTts.baseUrl)
        add(speech.deepseekAsr.baseUrl)
        add(speech.deepseekTts.baseUrl)
        add(speech.oss.endpoint)
        add(imageGen.gemini.baseUrl)
        add(imageGen.openAi.baseUrl)
        add(imageGen.xai.baseUrl)
        add(imageGen.doubao.baseUrl)
        add(imageGen.qwen.defaultEndpoint())
        add(imageGen.siliconFlow.baseUrl)
    }.mapNotNullTo(mutableSetOf()) { EgressHosts.hostOf(it) ?: EgressHosts.parseEntry(it)?.host }

    fun reasonText(reason: EgressReason): String = when (reason) {
        EgressReason.NOT_ALLOWLISTED -> AppStrings.get(
            R.string.v41_security_egress_reason_not_allowlisted,
            "目标域名不在外发白名单内",
        )
        EgressReason.UNSUPPORTED_SCHEME -> AppStrings.get(
            R.string.v41_security_egress_reason_scheme,
            "目标地址使用的协议不在允许范围内",
        )
        EgressReason.UNPARSEABLE_URL -> AppStrings.get(
            R.string.v41_security_egress_reason_unparseable,
            "目标地址无法解析，请确认后再试",
        )
    }

    fun purposeText(purpose: EgressPurpose): String = when (purpose) {
        EgressPurpose.MODEL -> AppStrings.get(R.string.v41_security_egress_purpose_model, "模型请求")
        EgressPurpose.MCP -> AppStrings.get(R.string.v41_security_egress_purpose_mcp, "MCP 服务器")
        EgressPurpose.WEB_TOOL -> AppStrings.get(R.string.v41_security_egress_purpose_web, "网页工具")
        EgressPurpose.IMAGE_SEARCH -> AppStrings.get(R.string.v41_security_egress_purpose_image, "图片搜索")
        EgressPurpose.OTHER -> AppStrings.get(R.string.v41_security_egress_purpose_other, "其他外发")
    }
}
