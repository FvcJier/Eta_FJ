package io.github.mangi.eta.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 应用锁宽限期与状态机的纯函数覆盖。 */
class AppLockPolicyTest {

    @Test
    fun `宽限秒数归一化`() {
        assertEquals(0, AppLockPolicy.normalizeGraceSeconds(-5))
        assertEquals(0, AppLockPolicy.normalizeGraceSeconds(0))
        assertEquals(30, AppLockPolicy.normalizeGraceSeconds(30))
        assertEquals(AppLockPolicy.MAX_GRACE_SECONDS, AppLockPolicy.normalizeGraceSeconds(100_000))
    }

    @Test
    fun `后台驻留未超宽限期不要求解锁`() {
        val state = AppLockPolicy.State(lastUnlockedAtMs = 1_000L, backgroundedAtMs = 10_000L)
        assertFalse(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = state,
                nowMs = 10_000L + 29_999L,
                graceSeconds = 30,
            ),
        )
    }

    @Test
    fun `后台驻留达到宽限期要求解锁`() {
        val state = AppLockPolicy.State(lastUnlockedAtMs = 1_000L, backgroundedAtMs = 10_000L)
        assertTrue(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = state,
                nowMs = 10_000L + 30_000L,
                graceSeconds = 30,
            ),
        )
    }

    @Test
    fun `宽限期为零时离开前台即上锁`() {
        val state = AppLockPolicy.State(lastUnlockedAtMs = 1_000L, backgroundedAtMs = 10_000L)
        assertTrue(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = state,
                nowMs = 10_000L,
                graceSeconds = 0,
            ),
        )
        val foreground = AppLockPolicy.State(lastUnlockedAtMs = 1_000L)
        assertFalse(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = foreground,
                nowMs = 10_000L,
                graceSeconds = 0,
            ),
        )
    }

    @Test
    fun `从未确认过必须验证`() {
        assertTrue(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = AppLockPolicy.State(),
                nowMs = 1_000L,
                graceSeconds = 300,
            ),
        )
    }

    @Test
    fun `开关关闭永不上锁`() {
        assertFalse(
            AppLockPolicy.requiresUnlock(
                enabled = false,
                state = AppLockPolicy.State(),
                nowMs = 1_000L,
                graceSeconds = 0,
            ),
        )
    }

    @Test
    fun `设备锁屏立即上锁不看宽限期`() {
        val state = AppLockPolicy.State(lastUnlockedAtMs = 1_000L, lockedAtMs = 2_000L)
        assertTrue(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = state,
                nowMs = 2_001L,
                graceSeconds = 600,
            ),
        )
    }

    @Test
    fun `时钟回拨不误判为超期`() {
        val state = AppLockPolicy.State(lastUnlockedAtMs = 1_000L, backgroundedAtMs = 50_000L)
        assertFalse(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = state,
                nowMs = 10_000L,
                graceSeconds = 30,
            ),
        )
        assertFalse(AppLockPolicy.isGraceExpired(50_000L, 10_000L, 30))
    }

    @Test
    fun `解锁后清空后台与锁屏标记`() {
        val state = AppLockPolicy.State(
            lastUnlockedAtMs = 1_000L,
            backgroundedAtMs = 5_000L,
            lockedAtMs = 6_000L,
        )
        val unlocked = AppLockPolicy.onUnlocked(state, 7_000L)
        assertEquals(7_000L, unlocked.lastUnlockedAtMs)
        assertEquals(0L, unlocked.backgroundedAtMs)
        assertEquals(0L, unlocked.lockedAtMs)
        assertFalse(
            AppLockPolicy.requiresUnlock(
                enabled = true,
                state = unlocked,
                nowMs = 8_000L,
                graceSeconds = 0,
            ),
        )
    }

    @Test
    fun `敏感入口在上锁时被拦截`() {
        val locked = AppLockPolicy.State(lastUnlockedAtMs = 1_000L, backgroundedAtMs = 2_000L)
        assertTrue(
            AppLockPolicy.blocksSensitiveEntry(
                enabled = true,
                state = locked,
                nowMs = 2_000L + 60_000L,
                graceSeconds = 30,
            ),
        )
        val unlocked = AppLockPolicy.onUnlocked(locked, 3_000L)
        assertFalse(
            AppLockPolicy.blocksSensitiveEntry(
                enabled = true,
                state = unlocked,
                nowMs = 3_001L,
                graceSeconds = 30,
            ),
        )
    }
}
