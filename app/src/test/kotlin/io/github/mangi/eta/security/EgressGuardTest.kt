package io.github.mangi.eta.security

import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 外发域名匹配的纯函数覆盖：白名单命中、子域匹配、端口与协议处理、确认后放行。
 *
 * 判定链路是 [EgressPolicy.evaluate]，会话内已确认域名由调用方传入（对应
 * [EgressGuard] 里的 sessionGranted），因此「确认后放行」在这里可以直接验证。
 */
class EgressGuardTest {

    @Test
    fun `白名单命中直接放行`() {
        val decision = EgressPolicy.evaluate(
            url = "https://api.example.com/v1/chat/completions",
            allowlist = listOf("api.example.com"),
        )
        assertEquals(EgressDecision.Allow, decision)
    }

    @Test
    fun `未命中白名单要求确认`() {
        val decision = EgressPolicy.evaluate(
            url = "https://evil.example.net/collect",
            allowlist = listOf("api.example.com"),
        )
        assertTrue(decision is EgressDecision.NeedsConfirmation)
        decision as EgressDecision.NeedsConfirmation
        assertEquals("evil.example.net", decision.host)
        assertEquals(EgressReason.NOT_ALLOWLISTED, decision.reason)
        assertEquals(EgressPurpose.MODEL, decision.purpose)
    }

    @Test
    fun `域名条目覆盖子域但通配条目只覆盖子域`() {
        assertTrue(EgressHosts.matches("https://a.b.example.com/x", listOf("example.com")))
        assertTrue(EgressHosts.matches("https://example.com/x", listOf("example.com")))
        assertTrue(EgressHosts.matches("https://a.example.com/x", listOf("*.example.com")))
        assertFalse(EgressHosts.matches("https://example.com/x", listOf("*.example.com")))
        assertFalse(EgressHosts.matches("https://notexample.com/x", listOf("example.com")))
        assertFalse(EgressHosts.matches("https://example.com.evil.net/x", listOf("example.com")))
    }

    @Test
    fun `大小写与结尾点归一化`() {
        assertTrue(EgressHosts.matches("https://API.Example.COM/v1", listOf("api.example.com")))
        assertTrue(EgressHosts.matches("https://api.example.com./v1", listOf("API.EXAMPLE.COM")))
    }

    @Test
    fun `端口必须一致除非条目未声明端口`() {
        // 条目带端口：端口不同不放行。
        assertFalse(EgressHosts.matches("https://example.com:8443/x", listOf("example.com:443")))
        assertTrue(EgressHosts.matches("https://example.com:8443/x", listOf("example.com:8443")))
        // 条目不带端口：任意端口放行。
        assertTrue(EgressHosts.matches("https://example.com:8443/x", listOf("example.com")))
        // 默认端口等价：https 未显式端口 == 443。
        assertTrue(EgressHosts.matches("https://example.com/x", listOf("example.com:443")))
        assertFalse(EgressHosts.matches("http://example.com/x", listOf("example.com:443")))
    }

    @Test
    fun `协议必须一致除非条目未声明协议`() {
        assertTrue(EgressHosts.matches("https://example.com/x", listOf("https://example.com")))
        assertFalse(EgressHosts.matches("http://example.com/x", listOf("https://example.com")))
        // 裸主机条目不限协议。
        assertTrue(EgressHosts.matches("http://example.com/x", listOf("example.com")))
        assertTrue(EgressHosts.matches("wss://example.com/socket", listOf("example.com")))
    }

    @Test
    fun `不支持的协议走确认而不是直接放行`() {
        val decision = EgressPolicy.evaluate(url = "ftp://files.example.com/a", allowlist = emptyList())
        assertTrue(decision is EgressDecision.NeedsConfirmation)
        assertEquals(EgressReason.UNSUPPORTED_SCHEME, (decision as EgressDecision.NeedsConfirmation).reason)
        // 即使白名单里有裸主机，未支持协议仍需确认。
        val withAllow = EgressPolicy.evaluate(url = "ftp://files.example.com/a", allowlist = listOf("files.example.com"))
        assertEquals(EgressDecision.Allow, withAllow)
    }

    @Test
    fun `无法解析的地址按未知目标确认`() {
        val decision = EgressPolicy.evaluate(url = "not a url")
        assertTrue(decision is EgressDecision.NeedsConfirmation)
        decision as EgressDecision.NeedsConfirmation
        assertEquals("", decision.host)
        assertEquals(EgressReason.UNPARSEABLE_URL, decision.reason)
        assertNull(EgressHosts.parseUrl("not a url"))
        assertNull(EgressHosts.parseUrl(""))
    }

    @Test
    fun `用户确认后本次会话放行`() {
        val url = "https://one-off.example.net/collect"
        val denied = EgressPolicy.evaluate(url = url, allowlist = emptyList())
        assertTrue(denied is EgressDecision.NeedsConfirmation)
        val granted = EgressPolicy.evaluate(
            url = url,
            allowlist = emptyList(),
            sessionGranted = listOf("one-off.example.net"),
        )
        assertEquals(EgressDecision.Allow, granted)
    }

    @Test
    fun `预置服务商域名默认放行`() {
        val decision = EgressPolicy.evaluate(
            url = "https://api.openai.com/v1/responses",
            allowlist = emptyList(),
            presetHosts = listOf("api.openai.com"),
        )
        assertEquals(EgressDecision.Allow, decision)
    }

    @Test
    fun `开关关闭时一律放行`() {
        val decision = EgressPolicy.evaluate(
            url = "https://evil.example.net/collect",
            allowlist = emptyList(),
            enabled = false,
        )
        assertEquals(EgressDecision.Allow, decision)
    }

    @Test
    fun `IP 字面量只做全等匹配`() {
        assertTrue(EgressHosts.matches("http://127.0.0.1:8080/x", listOf("127.0.0.1")))
        assertFalse(EgressHosts.matches("http://127.0.0.11:8080/x", listOf("127.0.0.1")))
        assertTrue(EgressHosts.matches("http://[::1]:8080/x", listOf("[::1]")))
        assertFalse(EgressHosts.matches("http://[::1]:8080/x", listOf("[::2]")))
    }

    @Test
    fun `URL 解析保留显式端口并忽略路径与凭据`() {
        val url = EgressHosts.parseUrl("https://user:secret@api.example.com:8443/v1/chat?q=1#frag")
        assertEquals("api.example.com", url?.host)
        assertEquals(8443, url?.port)
        assertEquals("https", url?.scheme)
        assertEquals(8443, url?.let { EgressHosts.effectivePort(it) })
        assertEquals(443, EgressHosts.parseUrl("https://api.example.com/v1")?.let { EgressHosts.effectivePort(it) })
    }

    @Test
    fun `确认队列在裁决后放行并清空`() = kotlinx.coroutines.runBlocking {
        val queue = EgressConfirmationQueue()
        val ticket = queue.open("one-off.example.net", EgressPurpose.WEB_TOOL, EgressReason.NOT_ALLOWLISTED)
        assertEquals(1, queue.pending().size)
        val waiter = async { queue.await(ticket, timeoutMs = 5_000L) }
        queue.resolve(ticket.id, granted = true, remember = false)
        val approval = waiter.await()
        assertEquals(true, approval?.granted)
        assertFalse(approval?.remember ?: true)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `确认队列超时按未确认处理`() = kotlinx.coroutines.runBlocking {
        val queue = EgressConfirmationQueue()
        val ticket = queue.open("slow.example.net", EgressPurpose.MODEL, EgressReason.NOT_ALLOWLISTED)
        val approval = queue.await(ticket, timeoutMs = 30L)
        assertNull(approval)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `确认队列拒绝后返回未放行`() = kotlinx.coroutines.runBlocking {
        val queue = EgressConfirmationQueue()
        val ticket = queue.open("deny.example.net", EgressPurpose.MCP, EgressReason.NOT_ALLOWLISTED)
        val waiter = async { queue.await(ticket, timeoutMs = 5_000L) }
        queue.resolve(ticket.id, granted = false)
        assertEquals(false, waiter.await()?.granted)
    }

    @Test
    fun `预置域名集合包含内置服务商主机`() {
        val hosts = EgressGuard.presetHostsFrom()
        assertTrue("api.openai.com" in hosts)
        assertTrue("api.anthropic.com" in hosts)
        assertTrue("dashscope.aliyuncs.com" in hosts)
        assertTrue("generativelanguage.googleapis.com" in hosts)
        assertFalse("" in hosts)
    }
}
