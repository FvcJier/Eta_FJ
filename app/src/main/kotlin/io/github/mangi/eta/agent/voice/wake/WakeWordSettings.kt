package io.github.mangi.eta.agent.voice.wake

import android.content.Context
import android.content.SharedPreferences
import io.github.mangi.eta.config.Prefs

/**
 * 唤醒词本地配置。
 *
 * 开关复用主代理已加好的 [Prefs.Keys.WAKE_WORD_ENABLED]（只读）；唤醒词与别名
 * 存在同一份本地 Agent 配置里，键名自建，不动 [Prefs]。
 */
internal object WakeWordSettings {

    const val KEY_PHRASE = "wake_word_phrase"
    const val KEY_ALIASES = "wake_word_aliases"

    /** 别名最多几条；再多也只是增加误触发面。 */
    const val MAX_ALIASES = 6

    private fun preferences(): SharedPreferences? = Prefs.localAgentPreferences()

    fun enabled(): Boolean = Prefs.isEnabled(Prefs.Keys.WAKE_WORD_ENABLED)

    fun setEnabled(context: Context, enabled: Boolean): Boolean {
        val prefs = preferences() ?: return false
        val committed = runCatching {
            prefs.edit().putBoolean(Prefs.Keys.WAKE_WORD_ENABLED, enabled).commit()
        }.getOrDefault(false)
        if (committed) Prefs.reconcileAgentPreferences(io.github.mangi.eta.EtaApp.serviceInstance)
        return committed
    }

    fun phrase(): String = preferences()
        ?.getString(KEY_PHRASE, null)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: WakeWordMatcher.DEFAULT_PHRASE

    /** 解析用户填写的别名；空值回退到默认中文别名。 */
    fun aliases(): List<String> {
        val raw = preferences()?.getString(KEY_ALIASES, null)
        val parsed = parseAliases(raw)
        return if (parsed.isEmpty()) WakeWordMatcher.DEFAULT_ALIASES else parsed
    }

    /** 主词加别名，供匹配与设置页预览使用。 */
    fun phrases(): List<String> = WakeWordMatcher.phrases(phrase(), aliases())

    fun setPhrase(phrase: String): Boolean {
        val prefs = preferences() ?: return false
        val value = phrase.trim()
        return runCatching {
            prefs.edit().putString(KEY_PHRASE, value.ifEmpty { WakeWordMatcher.DEFAULT_PHRASE }).commit()
        }.getOrDefault(false)
    }

    fun setAliases(raw: String): Boolean {
        val prefs = preferences() ?: return false
        val joined = parseAliases(raw).joinToString("\n")
        return runCatching { prefs.edit().putString(KEY_ALIASES, joined).commit() }.getOrDefault(false)
    }

    /** 逗号、顿号、分号、换行都是分隔符。 */
    internal fun parseAliases(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split('，', ',', '、', '；', ';', '\n', '\r')
            .map(String::trim)
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_ALIASES)
    }
}
