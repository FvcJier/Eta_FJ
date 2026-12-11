package io.github.mangi.eta.security

/**
 * 外发用途。
 *
 * 只用于确认事件的归属与提示文案，不参与域名匹配；同一域名在不同用途下的放行结论一致。
 */
internal enum class EgressPurpose { MODEL, MCP, WEB_TOOL, IMAGE_SEARCH, OTHER }

/** 需要用户确认的原因。 */
internal enum class EgressReason {
    /** 目标主机不在白名单与预置服务商域名内。 */
    NOT_ALLOWLISTED,

    /** 协议不在 http/https/ws/wss 之内，且没有任何条目显式声明该协议。 */
    UNSUPPORTED_SCHEME,

    /** 地址无法解析出主机，必须按未知目标处理。 */
    UNPARSEABLE_URL,
}

internal sealed interface EgressDecision {
    /** 直接放行：确认开关关闭、命中白名单/预置域名，或本次会话已确认。 */
    data object Allow : EgressDecision

    /** 需要用户确认；[host] 为空表示地址无法解析。 */
    data class NeedsConfirmation(
        val host: String,
        val purpose: EgressPurpose,
        val reason: EgressReason,
    ) : EgressDecision
}

/** 解析后的外发目标：协议、主机（小写、不含端口）与显式端口。 */
internal data class EgressUrl(val scheme: String, val host: String, val port: Int?)

/**
 * 解析后的白名单条目。
 *
 * [wildcard] 为 true 时只匹配子域（`*.example.com` 不含 apex），为 false 时同时匹配主机本身与子域。
 */
internal data class EgressEntry(
    val host: String,
    val port: Int?,
    val scheme: String?,
    val wildcard: Boolean,
)

/**
 * 外发域名匹配规则。
 *
 * 纯函数、不依赖 Android：白名单条目可以是完整 URL（`https://api.openai.com/v1`）、裸主机
 * （`api.openai.com`）、带端口（`example.com:8443`）、通配子域（`*.example.com`）或 IPv6 字面量。
 *
 * 匹配口径：
 * - 主机大小写与结尾点归一化；条目带端口时要求端口一致（含协议默认端口），带协议时要求协议一致。
 * - 域名条目匹配主机本身与其子域；IP 字面量只做全等，不做子域后缀匹配。
 * - 白名单内容只在内存中参与匹配，任何实现都不得把条目或确认记录写入日志。
 */
internal object EgressHosts {

    val SUPPORTED_SCHEMES: Set<String> = setOf("http", "https", "ws", "wss")

    private val DEFAULT_PORTS: Map<String, Int> = mapOf(
        "http" to 80,
        "https" to 443,
        "ws" to 80,
        "wss" to 443,
    )

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /** 解析请求地址；无法解析出主机时返回 null，由调用方按未知目标处理。 */
    fun parseUrl(raw: String): EgressUrl? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
        val rest = trimmed.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (authorityEnd >= 0) rest.substring(0, authorityEnd) else rest
        val at = authority.lastIndexOf('@')
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        if (hostPort.isEmpty()) return null

        var host: String
        var portText: String? = null
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close <= 1) return null
            host = hostPort.substring(1, close)
            val tail = hostPort.substring(close + 1)
            if (tail.isNotEmpty()) {
                if (!tail.startsWith(":")) return null
                portText = tail.substring(1)
            }
        } else {
            val colon = hostPort.lastIndexOf(':')
            if (colon >= 0) {
                host = hostPort.substring(0, colon)
                portText = hostPort.substring(colon + 1)
            } else {
                host = hostPort
            }
        }
        val normalizedHost = normalizeHost(host) ?: return null
        val port = when {
            portText.isNullOrEmpty() -> null
            else -> portText.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
        }
        return EgressUrl(scheme, normalizedHost, port)
    }

    /** 解析白名单条目；无法识别时返回 null，该条目按无效处理。 */
    fun parseEntry(raw: String): EgressEntry? {
        val trimmed = raw.trim().lowercase()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains("://")) {
            val url = parseUrl(trimmed) ?: return null
            return EgressEntry(url.host, url.port, url.scheme, wildcard = false)
        }
        val wildcard = trimmed.startsWith("*.")
        val body = trimmed.removePrefix("*.").substringBefore('/').substringBefore('?').substringBefore('#')
        if (body.isEmpty()) return null

        var host = body
        var port: Int? = null
        if (body.startsWith("[")) {
            val close = body.indexOf(']')
            if (close <= 1) return null
            host = body.substring(1, close)
            val tail = body.substring(close + 1)
            when {
                tail.isEmpty() -> Unit
                tail.startsWith(":") -> port = tail.substring(1).toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
                else -> return null
            }
        } else {
            val colon = body.lastIndexOf(':')
            if (colon > 0 && body.indexOf(':') == colon) {
                port = body.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
                host = body.substring(0, colon)
            }
        }
        val normalizedHost = normalizeHost(host) ?: return null
        return EgressEntry(normalizedHost, port, scheme = null, wildcard = wildcard)
    }

    fun hostOf(raw: String): String? = parseUrl(raw)?.host

    fun isIpLiteral(host: String): Boolean = host.contains(':') || IPV4.matches(host)

    /** 显式端口优先，缺省时回落到协议默认端口。 */
    fun effectivePort(url: EgressUrl): Int? = url.port ?: DEFAULT_PORTS[url.scheme]

    fun hostMatches(host: String, entry: EgressEntry): Boolean {
        val ipLike = isIpLiteral(host) || isIpLiteral(entry.host)
        if (entry.wildcard) return !ipLike && host.endsWith("." + entry.host)
        if (host == entry.host) return true
        return !ipLike && host.endsWith("." + entry.host)
    }

    fun matches(url: EgressUrl, entry: EgressEntry): Boolean {
        if (!hostMatches(url.host, entry)) return false
        if (entry.scheme != null && entry.scheme != url.scheme) return false
        if (entry.port != null && entry.port != effectivePort(url)) return false
        return true
    }

    fun matches(url: EgressUrl, entries: Collection<String>): Boolean =
        entries.any { raw -> parseEntry(raw)?.let { matches(url, it) } == true }

    fun matches(rawUrl: String, entries: Collection<String>): Boolean {
        val url = parseUrl(rawUrl) ?: return false
        return matches(url, entries)
    }

    private fun normalizeHost(host: String): String? {
        val normalized = host.trim().trim('.').lowercase()
        return normalized.takeIf { it.isNotEmpty() && !it.contains(' ') }
    }
}

/**
 * 外发判定策略。
 *
 * 纯函数：所有输入（开关、白名单、预置域名、本次会话已确认域名）都由调用方给出，
 * 便于单测覆盖白名单命中、子域匹配、端口与协议处理以及确认后放行。
 */
internal object EgressPolicy {

    fun evaluate(
        url: String,
        allowlist: Collection<String> = emptyList(),
        presetHosts: Collection<String> = emptyList(),
        sessionGranted: Collection<String> = emptyList(),
        enabled: Boolean = true,
        purpose: EgressPurpose = EgressPurpose.MODEL,
    ): EgressDecision {
        if (!enabled) return EgressDecision.Allow
        val parsed = EgressHosts.parseUrl(url)
            ?: return EgressDecision.NeedsConfirmation("", purpose, EgressReason.UNPARSEABLE_URL)
        val allowed = EgressHosts.matches(parsed, allowlist) ||
            EgressHosts.matches(parsed, presetHosts) ||
            EgressHosts.matches(parsed, sessionGranted)
        if (allowed) return EgressDecision.Allow
        val reason = if (parsed.scheme in EgressHosts.SUPPORTED_SCHEMES) {
            EgressReason.NOT_ALLOWLISTED
        } else {
            EgressReason.UNSUPPORTED_SCHEME
        }
        return EgressDecision.NeedsConfirmation(parsed.host, purpose, reason)
    }
}
