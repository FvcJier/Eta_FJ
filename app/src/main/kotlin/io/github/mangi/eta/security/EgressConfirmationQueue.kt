package io.github.mangi.eta.security

import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 用户的裁决：本次放行、可选记住该域名、拒绝。 */
internal data class EgressApproval(val granted: Boolean, val remember: Boolean = false)

/** 待确认请求；只带用途与主机，不带路径、查询串或请求体。 */
internal class EgressTicket(
    val id: Long,
    val host: String,
    val purpose: EgressPurpose,
    val reason: EgressReason,
) {
    internal val awaiter = CompletableDeferred<EgressApproval>()

    override fun equals(other: Any?): Boolean = other is EgressTicket && other.id == id
    override fun hashCode(): Int = id.hashCode()
}

/**
 * 外发确认队列。
 *
 * 纯 Kotlin、不依赖 Android：请求方挂起在 [await] 上，确认入口（Activity、磁贴、设置页）
 * 通过 [resolve] 给出裁决。超时按「未确认」处理，调用方据此放弃本次请求。
 */
internal class EgressConfirmationQueue {

    private val tickets = CopyOnWriteArraySet<EgressTicket>()
    private val listeners = CopyOnWriteArraySet<(List<EgressTicket>) -> Unit>()
    private val idSequence = AtomicLong()

    fun pending(): List<EgressTicket> = tickets.toList()

    fun addListener(listener: (List<EgressTicket>) -> Unit): () -> Unit {
        listeners += listener
        runCatching { listener(tickets.toList()) }
        return { listeners -= listener }
    }

    fun open(host: String, purpose: EgressPurpose, reason: EgressReason): EgressTicket {
        val ticket = EgressTicket(idSequence.incrementAndGet(), host, purpose, reason)
        tickets += ticket
        notifyListeners()
        return ticket
    }

    /** 等待裁决；[timeoutMs] <= 0 表示不设上限。超时或被取消时返回 null。 */
    suspend fun await(ticket: EgressTicket, timeoutMs: Long): EgressApproval? = try {
        if (timeoutMs <= 0L) {
            ticket.awaiter.await()
        } else {
            withTimeoutOrNull(timeoutMs) { ticket.awaiter.await() }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } finally {
        tickets -= ticket
        notifyListeners()
    }

    fun resolve(id: Long, granted: Boolean, remember: Boolean = false): Boolean {
        val ticket = tickets.firstOrNull { it.id == id } ?: return false
        ticket.awaiter.complete(EgressApproval(granted, remember))
        return true
    }

    fun resolveAll(granted: Boolean, remember: Boolean = false) {
        tickets.forEach { it.awaiter.complete(EgressApproval(granted, remember)) }
    }

    /** 取消所有等待中的请求（进程进入后台、应用锁重新上锁时调用），按拒绝处理。 */
    fun cancelAll() {
        tickets.forEach { it.awaiter.complete(EgressApproval(granted = false)) }
    }

    private fun notifyListeners() {
        val snapshot = tickets.toList()
        listeners.forEach { listener -> runCatching { listener(snapshot) } }
    }
}
