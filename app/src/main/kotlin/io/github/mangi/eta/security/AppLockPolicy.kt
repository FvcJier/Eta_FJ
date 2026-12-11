package io.github.mangi.eta.security

/**
 * 应用锁状态机。
 *
 * 纯函数、不依赖 Android：给定上锁开关、宽限秒数与进出前后台的时间戳，算出
 * 「现在是否需要重新验证」。单测直接覆盖宽限期边界与时钟回拨。
 */
internal object AppLockPolicy {

    /** 后台驻留时长超过宽限期就重新上锁。 */
    const val DEFAULT_GRACE_SECONDS = 30
    const val MAX_GRACE_SECONDS = 600

    data class State(
        /** 上一次确认通过的时刻；0 表示本进程从未确认过。 */
        val lastUnlockedAtMs: Long = 0L,
        /** 进程离开前台（最后一个可见入口 onStop）的时刻；0 表示当前在前台或从未后台。 */
        val backgroundedAtMs: Long = 0L,
        /** 设备锁屏的时刻；0 表示未观察到锁屏。 */
        val lockedAtMs: Long = 0L,
    )

    /**
     * 宽限秒数归一化。
     *
     * 与 [io.github.mangi.eta.config.Prefs.appLockGraceSeconds] 的取值范围保持一致：
     * 0 表示立即上锁，负数按 0 处理，超过上限按上限处理。
     */
    fun normalizeGraceSeconds(seconds: Int): Int =
        if (seconds < 0) 0 else if (seconds > MAX_GRACE_SECONDS) MAX_GRACE_SECONDS else seconds

    /** 后台驻留时长是否已超出宽限期。 */
    fun isGraceExpired(
        backgroundedAtMs: Long,
        nowMs: Long,
        graceSeconds: Int,
    ): Boolean {
        if (backgroundedAtMs <= 0L) return false
        val elapsed = nowMs - backgroundedAtMs
        if (elapsed < 0L) return false // 时钟回拨：不做上锁判定，交给下一次真实的后台时长
        return elapsed >= normalizeGraceSeconds(graceSeconds) * 1_000L
    }

    /**
     * 当前是否必须要求用户重新验证。
     *
     * - 开关关闭：永不上锁。
     * - 从未确认过：必须验证。
     * - 宽限期为 0：离开前台即上锁（后台时长为 0 也算）。
     * - 观察到设备锁屏：立即上锁，不看宽限期。
     * - 否则按后台驻留时长与宽限期比较。
     */
    fun requiresUnlock(
        enabled: Boolean,
        state: State,
        nowMs: Long,
        graceSeconds: Int,
    ): Boolean {
        if (!enabled) return false
        if (state.lastUnlockedAtMs <= 0L) return true
        if (state.lockedAtMs > 0L && state.lockedAtMs >= state.lastUnlockedAtMs) return true
        val grace = normalizeGraceSeconds(graceSeconds)
        if (grace == 0) return state.backgroundedAtMs > 0L
        return isGraceExpired(state.backgroundedAtMs, nowMs, grace)
    }

    fun onUnlocked(state: State, nowMs: Long): State =
        state.copy(lastUnlockedAtMs = nowMs, backgroundedAtMs = 0L, lockedAtMs = 0L)

    fun onBackgrounded(state: State, nowMs: Long): State =
        state.copy(backgroundedAtMs = nowMs)

    fun onForegrounded(state: State): State =
        if (state.backgroundedAtMs == 0L) state else state.copy(backgroundedAtMs = 0L)

    fun onDeviceLocked(state: State, nowMs: Long): State =
        state.copy(lockedAtMs = nowMs)

    /** 敏感入口（备份导入、凭据导出等）在锁定的进程里一律拒绝。 */
    fun blocksSensitiveEntry(
        enabled: Boolean,
        state: State,
        nowMs: Long,
        graceSeconds: Int,
    ): Boolean = requiresUnlock(enabled, state, nowMs, graceSeconds)
}
