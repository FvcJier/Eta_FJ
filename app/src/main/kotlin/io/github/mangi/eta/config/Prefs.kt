package io.github.mangi.eta.config

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import io.github.mangi.eta.agent.context.PersonalSearchTools
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.data.model.ReasoningEffort
import org.json.JSONArray

/**
 * 模块配置中枢。
 *
 * - Hook 进程（system_server / SystemUI / Google / 识屏与系统记忆等）在模块加载时调用
 *   [attachRemote]，缓存框架提供的只读 [SharedPreferences]；之后所有拦截回调用 [isEnabled]
 *   读取当前进程持有的 remote preferences。
 * - Eta Runtime 自己消费的开关保存在 App 私有配置中，不依赖 Xposed Service。
 * - Hook 消费的开关通过 [remotePreferencesForUi] 写入 RemotePreferences；
 *   XposedService 未就绪时不提供本地假 fallback。
 *
 * 基于 libxposed API 102 的 [io.github.libxposed.api.XposedInterface.getRemotePreferences]
 * 与 service 102 的 [XposedService.getRemotePreferences]，两端共用同一 group。
 */
internal object Prefs {

    /** 远程配置组名，UI 写入与 Hook 读取必须一致。 */
    const val GROUP = "eta_prefs"

    private const val LOCAL_AGENT_GROUP = "eta_agent_preferences"

    /** 所有功能开关 key。默认值按功能风险独立定义。 */
    object Keys {
        const val POWER_KEY_ASSISTANT_TARGET = "power_key_assistant_target"
        // 兼容旧版布尔协议；新 UI 不再写入，缺少三态配置时 true 仍表示 Gemini。
        const val POWER_KEY_TAKEOVER = "power_key_takeover"
        const val ASSISTANT_AUTO_CONFIG = "assistant_auto_config"
        const val GESTURE_BAR_CIRCLE_TO_SEARCH = "gesture_bar_circle_to_search"
        const val DOUBLE_FINGER_CIRCLE_TO_SEARCH = "double_finger_circle_to_search"
        const val AGENT_TERMINAL_TOOLS = "agent_terminal_tools"
        const val AGENT_BROWSER_TOOLS = "agent_browser_tools"
        const val AGENT_DEVICE_DIRECT_TOOLS = "agent_device_direct_tools"
        const val AGENT_DEVICE_SENSITIVE_READ_TOOLS = "agent_device_sensitive_read_tools"
        const val AGENT_DEVICE_SENSITIVE_ACTION_TOOLS = "agent_device_sensitive_action_tools"
        const val AGENT_DEFAULT_REASONING_EFFORT = "agent_default_reasoning_effort"
        const val AGENT_AUTO_COMPACTION_ENABLED = "agent_auto_compaction_enabled"
        const val AGENT_SUBAGENT_ENABLED = "agent_subagent_enabled"
        const val AGENT_VIRTUAL_DISPLAY_ENABLED = "agent_virtual_display_enabled"
        const val AGENT_KEEP_SCREEN_ON_ENABLED = "agent_keep_screen_on_enabled"
        const val AGENT_RUNTIME_CONFIG_JSON = "agent_runtime_config_json"
        const val AGENT_DISABLED_TOOLS_JSON = "agent_disabled_tools_json"
        const val AGENT_ARMOR_ENABLED = "agent_armor_enabled"
        const val AGENT_ARMOR_RETRY_ENABLED = "agent_armor_retry_enabled"
        const val AGENT_ARMOR_RETRY_MAX = "agent_armor_retry_max"

        // ── v4.1 模型可靠性 ──
        /** 故障转移总开关。 */
        const val AGENT_FAILOVER_ENABLED = "agent_failover_enabled"
        /** 备用模型链，JSON 数组，元素为本地 Model.id，按顺序尝试。 */
        const val AGENT_FAILOVER_CHAIN_JSON = "agent_failover_chain_json"
        /** 触发转移的 HTTP 状态码集合，JSON 数组；默认 429/500/502/503/504。 */
        const val AGENT_FAILOVER_STATUS_JSON = "agent_failover_status_json"
        /** OpenAI 侧稳定 prompt_cache_key 开关。 */
        const val AGENT_PROMPT_CACHE_KEY_ENABLED = "agent_prompt_cache_key_enabled"

        // ── v4.1 花费与预算 ──
        /** 预算上限，单位为百万分之一货币单位；0 表示不限制。 */
        const val AGENT_BUDGET_MICROS = "agent_budget_micros"
        /** 预算周期：daily / monthly。 */
        const val AGENT_BUDGET_PERIOD = "agent_budget_period"
        /** 达到上限后的动作：warn / block。 */
        const val AGENT_BUDGET_ACTION = "agent_budget_action"

        // ── v4.1 记忆 ──
        /** 每轮结束后自动提取事实。 */
        const val AGENT_MEMORY_EXTRACT_ENABLED = "agent_memory_extract_enabled"
        /** 提取结果需用户确认后才进入检索。 */
        const val AGENT_MEMORY_REQUIRE_CONFIRM = "agent_memory_require_confirm"
        /** 注入系统提示的最大记忆条数。 */
        const val AGENT_MEMORY_MAX_INJECT = "agent_memory_max_inject"

        // ── v4.1 安全 ──
        /** 应用锁（生物识别或设备凭据）。 */
        const val APP_LOCK_ENABLED = "app_lock_enabled"
        /** 锁定前的空闲宽限秒数。 */
        const val APP_LOCK_GRACE_SECONDS = "app_lock_grace_seconds"
        /** 向非白名单域名外发前确认。 */
        const val EGRESS_CONFIRM_ENABLED = "egress_confirm_enabled"
        /** 外发白名单域名，JSON 数组。 */
        const val EGRESS_ALLOWLIST_JSON = "egress_allowlist_json"

        // ── v4.1 多模态 ──
        /** 视频附件开关。 */
        const val AGENT_VIDEO_INPUT_ENABLED = "agent_video_input_enabled"
        /** 附件预解析（PDF/Office）开关。 */
        const val AGENT_ATTACHMENT_PARSER_ENABLED = "agent_attachment_parser_enabled"
        /** 语音唤醒词监听。 */
        const val WAKE_WORD_ENABLED = "wake_word_enabled"

        /** 全部布尔开关及其默认值。 */
        val BOOLEAN_DEFAULTS: Map<String, Boolean> = mapOf(
            POWER_KEY_TAKEOVER to false,
            ASSISTANT_AUTO_CONFIG to false,
            GESTURE_BAR_CIRCLE_TO_SEARCH to true,
            DOUBLE_FINGER_CIRCLE_TO_SEARCH to false,
            AGENT_TERMINAL_TOOLS to true,
            AGENT_BROWSER_TOOLS to true,
            AGENT_DEVICE_DIRECT_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS to true,
            AGENT_AUTO_COMPACTION_ENABLED to true,
            AGENT_SUBAGENT_ENABLED to true,
            AGENT_VIRTUAL_DISPLAY_ENABLED to true,
            AGENT_KEEP_SCREEN_ON_ENABLED to true,
            AGENT_ARMOR_ENABLED to true,
            AGENT_ARMOR_RETRY_ENABLED to true,
            AGENT_FAILOVER_ENABLED to true,
            AGENT_PROMPT_CACHE_KEY_ENABLED to true,
            AGENT_MEMORY_EXTRACT_ENABLED to false,
            AGENT_MEMORY_REQUIRE_CONFIRM to true,
            APP_LOCK_ENABLED to false,
            EGRESS_CONFIRM_ENABLED to true,
            AGENT_VIDEO_INPUT_ENABLED to true,
            AGENT_ATTACHMENT_PARSER_ENABLED to true,
            WAKE_WORD_ENABLED to false,
        )

        /** 由 Eta Runtime 最终裁决、不要求 Xposed 框架在线的开关。 */
        val LOCAL_AGENT_KEYS: Set<String> = setOf(
            AGENT_TERMINAL_TOOLS,
            AGENT_BROWSER_TOOLS,
            AGENT_DEVICE_DIRECT_TOOLS,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
            AGENT_AUTO_COMPACTION_ENABLED,
            AGENT_SUBAGENT_ENABLED,
            AGENT_VIRTUAL_DISPLAY_ENABLED,
            AGENT_KEEP_SCREEN_ON_ENABLED,
            AGENT_ARMOR_ENABLED,
            AGENT_ARMOR_RETRY_ENABLED,
            AGENT_FAILOVER_ENABLED,
            AGENT_FAILOVER_CHAIN_JSON,
            AGENT_FAILOVER_STATUS_JSON,
            AGENT_PROMPT_CACHE_KEY_ENABLED,
            AGENT_BUDGET_MICROS,
            AGENT_BUDGET_PERIOD,
            AGENT_BUDGET_ACTION,
            AGENT_MEMORY_EXTRACT_ENABLED,
            AGENT_MEMORY_REQUIRE_CONFIRM,
            AGENT_MEMORY_MAX_INJECT,
            APP_LOCK_ENABLED,
            APP_LOCK_GRACE_SECONDS,
            EGRESS_CONFIRM_ENABLED,
            EGRESS_ALLOWLIST_JSON,
            AGENT_VIDEO_INPUT_ENABLED,
            AGENT_ATTACHMENT_PARSER_ENABLED,
            WAKE_WORD_ENABLED,
        )
    }

    /** Hook 进程缓存的只读 remote preferences，由 ModuleMain 在 onModuleLoaded 注入。 */
    @Volatile
    private var remote: SharedPreferences? = null

    @Volatile
    private var localAgent: SharedPreferences? = null

    /** App 进程调用：初始化不依赖 Xposed Service 的 Agent 配置。 */
    fun initLocal(context: Context) {
        if (localAgent == null) {
            synchronized(this) {
                if (localAgent == null) {
                    localAgent = context.applicationContext.getSharedPreferences(
                        LOCAL_AGENT_GROUP,
                        Context.MODE_PRIVATE,
                    ).also {
                        migrateLegacyGroupSwitchesIfNeeded(it)
                        migrateLegacyThinkingSwitchIfNeeded(it)
                    }
                }
            }
        }
    }

    /** Hook 进程调用：缓存框架提供的只读 SharedPreferences。 */
    fun attachRemote(prefs: SharedPreferences?) {
        remote = prefs
    }

    /** Hook 进程监听框架下发的配置变化；listener 必须由调用方在进程生命周期内强引用。 */
    fun registerRemoteListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Boolean {
        val preferences = remote ?: return false
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return true
    }

    /**
     * 读取布尔开关。remote 不可用（框架未注入或调用失败）时回退各功能自己的默认值；
     * 默认值与设置页展示保持一致。
     */
    fun isEnabled(key: String): Boolean {
        val default = Keys.BOOLEAN_DEFAULTS[key] ?: true
        val preferences = if (key in Keys.LOCAL_AGENT_KEYS) localAgent ?: remote else remote
        return preferences?.getBoolean(key, default) ?: default
    }

    fun getString(key: String): String {
        return remote?.getString(key, "") ?: ""
    }

    /**
     * 破甲重试上限。
     *
     * 默认 3 档，与 dsh-purge 的 nudge / fiction / decompose 三档对齐：
     * 整链请求被拒后，拆到最小可交付组件通常能出成品。
     * 上限仍锁 3——超过后收益递减，而延迟线性增长。
     */
    fun armorRetryMax(): Int {
        val raw = runCatching {
            (localAgent ?: remote)?.getInt(Keys.AGENT_ARMOR_RETRY_MAX, DEFAULT_ARMOR_RETRY_MAX)
        }.getOrNull() ?: DEFAULT_ARMOR_RETRY_MAX
        return raw.coerceIn(0, MAX_ARMOR_RETRY)
    }

    // ── v4.1 读取器 ──

    private fun local(): SharedPreferences? = localAgent ?: remote

    private fun stringList(key: String): List<String> {
        val raw = runCatching { local()?.getString(key, null) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (index in 0 until array.length()) {
                    val item = array.optString(index).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptyList())
    }

    /** 备用模型链；按顺序尝试，元素为本地 Model.id。 */
    fun failoverChain(): List<String> = stringList(Keys.AGENT_FAILOVER_CHAIN_JSON)

    fun setFailoverChain(modelIds: List<String>): Boolean {
        val preferences = local() ?: return false
        val cleaned = modelIds.map(String::trim).filter(String::isNotEmpty).distinct()
        return runCatching {
            preferences.edit().putString(Keys.AGENT_FAILOVER_CHAIN_JSON, JSONArray(cleaned).toString()).commit()
        }.getOrDefault(false)
    }

    /** 触发转移的 HTTP 状态码；未配置时用默认集合。 */
    fun failoverStatusCodes(): Set<Int> {
        val raw = runCatching { local()?.getString(Keys.AGENT_FAILOVER_STATUS_JSON, null) }.getOrNull()
        if (raw.isNullOrBlank()) return DEFAULT_FAILOVER_STATUS
        return runCatching {
            val array = JSONArray(raw)
            buildSet(array.length()) {
                for (index in 0 until array.length()) {
                    val code = array.optInt(index, -1)
                    if (code in 100..599) add(code)
                }
            }
        }.getOrDefault(DEFAULT_FAILOVER_STATUS)
    }

    /** 预算上限（百万分之一货币单位）；0 表示不限制。 */
    fun budgetMicros(): Long =
        runCatching { local()?.getLong(Keys.AGENT_BUDGET_MICROS, 0L) }.getOrNull()?.coerceAtLeast(0L) ?: 0L

    fun budgetPeriod(): String =
        runCatching { local()?.getString(Keys.AGENT_BUDGET_PERIOD, "monthly") }.getOrNull()
            ?.takeIf { it == "daily" || it == "monthly" } ?: "monthly"

    fun budgetAction(): String =
        runCatching { local()?.getString(Keys.AGENT_BUDGET_ACTION, "warn") }.getOrNull()
            ?.takeIf { it == "warn" || it == "block" } ?: "warn"

    fun memoryMaxInject(): Int =
        runCatching { local()?.getInt(Keys.AGENT_MEMORY_MAX_INJECT, DEFAULT_MEMORY_MAX_INJECT) }.getOrNull()
            ?.coerceIn(0, MAX_MEMORY_INJECT) ?: DEFAULT_MEMORY_MAX_INJECT

    /** 应用锁宽限秒数；0 表示立即锁定。 */
    fun appLockGraceSeconds(): Int =
        runCatching { local()?.getInt(Keys.APP_LOCK_GRACE_SECONDS, DEFAULT_APP_LOCK_GRACE) }.getOrNull()
            ?.coerceIn(0, MAX_APP_LOCK_GRACE) ?: DEFAULT_APP_LOCK_GRACE

    fun egressAllowlist(): Set<String> =
        stringList(Keys.EGRESS_ALLOWLIST_JSON).mapTo(mutableSetOf()) { it.lowercase() }

    fun defaultReasoningEffort(
        preferences: SharedPreferences? = localAgent ?: remote,
    ): ReasoningEffort {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_DEFAULT_REASONING_EFFORT, null)
        }.getOrNull()
        return ReasoningEffort.fromWireValue(raw) ?: ReasoningEffort.DEFAULT
    }

    fun powerAssistantTarget(): PowerAssistantTarget = powerAssistantTarget(remote)

    fun powerAssistantTarget(preferences: SharedPreferences?): PowerAssistantTarget {
        val persistedValue = runCatching {
            preferences?.getString(Keys.POWER_KEY_ASSISTANT_TARGET, null)
        }.getOrNull()
        val legacyDefault = Keys.BOOLEAN_DEFAULTS.getValue(Keys.POWER_KEY_TAKEOVER)
        val legacyTakeover = runCatching {
            preferences?.getBoolean(Keys.POWER_KEY_TAKEOVER, legacyDefault)
        }.getOrNull() ?: legacyDefault
        return PowerAssistantTarget.resolve(persistedValue, legacyTakeover)
    }

    @Volatile
    private var cachedRemoteService: XposedService? = null

    @Volatile
    private var cachedRemotePrefs: SharedPreferences? = null

    /**
     * 仅从进程内缓存读取已绑定服务的 RemotePreferences，避免 UI 首帧在主线程触发同步 Binder。
     */
    fun cachedRemotePreferencesForUi(service: XposedService?): SharedPreferences? {
        if (service == null) return null
        return cachedRemotePrefs?.takeIf { cachedRemoteService === service }
    }

    /**
     * UI 进程获取可写的 RemotePreferences。
     *
     * [XposedService.getRemotePreferences] 的 commit 会同步等待 binder 提交到 LSPosed
     * 数据库，失败返回 false；service 未就绪时返回 null，让 UI 保持不可写。
     */
    fun remotePreferencesForUi(service: XposedService?): SharedPreferences? {
        if (service == null) {
            cachedRemoteService = null
            cachedRemotePrefs = null
            return null
        }
        cachedRemotePrefs?.takeIf { cachedRemoteService === service }?.let { return it }
        return runCatching { service.getRemotePreferences(GROUP) }
            .getOrNull()
            ?.also { resolved ->
                cachedRemoteService = service
                cachedRemotePrefs = resolved
            }
    }

    /** Eta 设置页与 Runtime 使用的本地 Agent 配置，不依赖 LSPosed。 */
    fun localAgentPreferences(): SharedPreferences? = localAgent

    /**
     * 首次升级优先把已有 RemotePreferences 值迁入本地；之后本地值是事实源，并在框架
     * 可用时回写远端，让仍在目标进程中组装请求的 Hook 入口拿到一致的初始配置。
     */
    fun reconcileAgentPreferences(service: XposedService?) {
        val local = localAgent ?: return
        val remotePreferences = remotePreferencesForUi(service) ?: return
        val localEditor = local.edit()
        val remoteEditor = remotePreferences.edit()
        var updateLocal = false
        var updateRemote = false

        Keys.LOCAL_AGENT_KEYS.forEach { key ->
            val default = Keys.BOOLEAN_DEFAULTS[key] ?: return@forEach
            when {
                local.contains(key) -> {
                    remoteEditor.putBoolean(key, local.getBoolean(key, default))
                    updateRemote = true
                }
                remotePreferences.contains(key) -> {
                    localEditor.putBoolean(key, remotePreferences.getBoolean(key, default))
                    updateLocal = true
                }
            }
        }
        when {
            local.contains(Keys.AGENT_DEFAULT_REASONING_EFFORT) -> {
                remoteEditor.putString(
                    Keys.AGENT_DEFAULT_REASONING_EFFORT,
                    local.getString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.DEFAULT.wireValue),
                )
                updateRemote = true
            }
            remotePreferences.contains(Keys.AGENT_DEFAULT_REASONING_EFFORT) -> {
                localEditor.putString(
                    Keys.AGENT_DEFAULT_REASONING_EFFORT,
                    remotePreferences.getString(
                        Keys.AGENT_DEFAULT_REASONING_EFFORT,
                        ReasoningEffort.DEFAULT.wireValue,
                    ),
                )
                updateLocal = true
            }
            remotePreferences.contains(LEGACY_AGENT_THINKING_ENABLED) &&
                !remotePreferences.getBoolean(LEGACY_AGENT_THINKING_ENABLED, true) -> {
                localEditor.putString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.OFF.wireValue)
                remoteEditor.putString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.OFF.wireValue)
                updateLocal = true
                updateRemote = true
            }
        }
        if (remotePreferences.contains(LEGACY_AGENT_THINKING_ENABLED)) {
            remoteEditor.remove(LEGACY_AGENT_THINKING_ENABLED)
            updateRemote = true
        }
        when {
            local.contains(Keys.AGENT_DISABLED_TOOLS_JSON) -> {
                remoteEditor.putString(
                    Keys.AGENT_DISABLED_TOOLS_JSON,
                    local.getString(Keys.AGENT_DISABLED_TOOLS_JSON, "[]"),
                )
                updateRemote = true
            }
            remotePreferences.contains(Keys.AGENT_DISABLED_TOOLS_JSON) -> {
                localEditor.putString(
                    Keys.AGENT_DISABLED_TOOLS_JSON,
                    remotePreferences.getString(Keys.AGENT_DISABLED_TOOLS_JSON, "[]"),
                )
                updateLocal = true
            }
        }
        if (updateLocal) localEditor.commit()
        if (updateRemote) runCatching { remoteEditor.commit() }
    }

    /** 将运行时工具名映射为工具列表中的主开关标识，确保同一能力的不同动作变体受同一开关约束。 */
    fun canonicalToolSwitchId(toolName: String): String = when (toolName) {
        "tap" -> "tap_area"
        "long_press_element" -> "long_press"
        "scroll_element" -> "scroll"
        "input_text", "replace_text", "clear_text", "paste_text" -> "type_text"
        "wait", "wait_for_package" -> "wait_for_text"
        "browser_read", "browser_interact", "browser_screenshot" -> "browser_use"
        "search_coloros_notes" -> "search_notes"
        "search_coloros_memories" -> "search_system_memories"
        else -> PersonalSearchTools.canonical(toolName)
    }

    fun disabledTools(preferences: SharedPreferences? = localAgent ?: remote): Set<String> {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_DISABLED_TOOLS_JSON, null)
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            buildSet(array.length()) {
                for (index in 0 until array.length()) {
                    val item = array.optString(index).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptySet())
    }

    fun isToolEnabledInSet(toolName: String, disabled: Set<String>): Boolean {
        if (disabled.isEmpty()) return true
        val canonical = canonicalToolSwitchId(toolName)
        return toolName !in disabled && canonical !in disabled
    }

    fun isToolEnabled(
        toolName: String,
        preferences: SharedPreferences? = localAgent ?: remote,
    ): Boolean = isToolEnabledInSet(toolName, disabledTools(preferences))

    fun setToolEnabled(
        toolName: String,
        enabled: Boolean,
        service: XposedService? = null,
    ): Boolean = setToolsEnabled(listOf(toolName), enabled, service)

    fun setToolsEnabled(
        toolNames: Collection<String>,
        enabled: Boolean,
        service: XposedService? = null,
    ): Boolean {
        val local = localAgent ?: return false
        val updated = disabledTools(local).toMutableSet()
        toolNames.forEach { rawName ->
            val canonical = canonicalToolSwitchId(rawName)
            if (enabled) {
                updated -= rawName
                updated -= canonical
            } else {
                updated += canonical
            }
        }
        val encoded = JSONArray(updated.sorted()).toString()
        val editor = local.edit().putString(Keys.AGENT_DISABLED_TOOLS_JSON, encoded)
        LEGACY_TOOL_GROUP_KEYS.forEach { key ->
            if (local.contains(key) && !local.getBoolean(key, true)) {
                editor.putBoolean(key, true)
            }
        }
        val committed = runCatching { editor.commit() }.getOrDefault(false)
        if (committed && service != null) {
            reconcileAgentPreferences(service)
        }
        return committed
    }

    private fun migrateLegacyGroupSwitchesIfNeeded(local: SharedPreferences) {
        if (local.contains(Keys.AGENT_DISABLED_TOOLS_JSON)) return
        val disabledLegacyGroups = LEGACY_TOOL_GROUP_KEYS.filter { key ->
            local.contains(key) && !local.getBoolean(key, true)
        }
        if (disabledLegacyGroups.isEmpty()) return
        val migratedDisabled = linkedSetOf<String>()
        if (Keys.AGENT_BROWSER_TOOLS in disabledLegacyGroups) {
            migratedDisabled += listOf("web_search", "image_search", "fetch_url", "browser_use")
        }
        if (Keys.AGENT_TERMINAL_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentTerminalToolCatalog.names
            migratedDisabled += AgentFileToolCatalog.names
            migratedDisabled += "read_image"
        }
        if (Keys.AGENT_DEVICE_DIRECT_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentPhoneToolCatalog.direct
            migratedDisabled += listOf(
                "set_alarm", "set_timer", "device_status", "inspect_app",
                "network_info", "top_memory_apps", "top_storage_apps",
                "media_control", "set_volume",
            )
        }
        if (Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS in disabledLegacyGroups) {
            migratedDisabled += PersonalSearchTools.names
            migratedDisabled += AgentPhoneToolCatalog.reads
            migratedDisabled += listOf(
                "read_personal_item", "summarize_bills", "get_setting", "wifi_credentials",
                "recent_notifications", "search_notification_history", "recent_app_activity",
                "app_usage_summary", "get_current_location", "get_device_environment",
                "list_alarms", "list_active_timers", "search_clipboard_history",
                "get_health_summary", "read_sms_code", "get_logcat", "search_media",
                "search_audio", "search_recordings", "search_files", "search_calendar_events",
                "search_contacts", "search_call_history", "search_messages", "search_downloads",
                "search_notes", "search_coloros_recordings", "search_recording_summaries",
                "search_system_memories", "search_saved_places", "search_personal_orders",
                "search_qq_chat_images", "search_wechat_chat_images",
            )
        }
        if (Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS in disabledLegacyGroups) {
            migratedDisabled += AgentPhoneToolCatalog.writes
            migratedDisabled += listOf("set_setting", "set_device_state", "app_state_control")
        }
        val editor = local.edit()
            .putString(Keys.AGENT_DISABLED_TOOLS_JSON, JSONArray(migratedDisabled.sorted()).toString())
        disabledLegacyGroups.forEach { key -> editor.putBoolean(key, true) }
        editor.commit()
    }

    /** 旧版「默认启用思考」开关关闭时一次性迁为默认思考强度 Off，避免升级后静默重新开启。 */
    private fun migrateLegacyThinkingSwitchIfNeeded(local: SharedPreferences) {
        if (!local.contains(LEGACY_AGENT_THINKING_ENABLED)) return
        val editor = local.edit().remove(LEGACY_AGENT_THINKING_ENABLED)
        if (!local.getBoolean(LEGACY_AGENT_THINKING_ENABLED, true)) {
            editor.putString(Keys.AGENT_DEFAULT_REASONING_EFFORT, ReasoningEffort.OFF.wireValue)
        }
        editor.commit()
    }

    private const val LEGACY_AGENT_THINKING_ENABLED = "agent_thinking_enabled"

    private val LEGACY_TOOL_GROUP_KEYS = listOf(
        Keys.AGENT_TERMINAL_TOOLS,
        Keys.AGENT_BROWSER_TOOLS,
        Keys.AGENT_DEVICE_DIRECT_TOOLS,
        Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS,
        Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
    )

    private const val DEFAULT_ARMOR_RETRY_MAX = 3
    private const val MAX_ARMOR_RETRY = 3

    private val DEFAULT_FAILOVER_STATUS = setOf(429, 500, 502, 503, 504)
    private const val DEFAULT_MEMORY_MAX_INJECT = 12
    private const val MAX_MEMORY_INJECT = 40
    private const val DEFAULT_APP_LOCK_GRACE = 30
    private const val MAX_APP_LOCK_GRACE = 600
}
