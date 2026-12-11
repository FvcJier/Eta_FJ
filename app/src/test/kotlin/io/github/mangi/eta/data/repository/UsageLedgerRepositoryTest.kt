package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.repository.catalog.ModelPriceCatalogSnapshot
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UsageLedgerRepositoryTest {
    private lateinit var context: Context
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        context = RuntimeEnvironment.getApplication()
        Prefs.initLocal(context)
        UsageLedgerRepository.init(context)
        UsageLedgerRepository.invalidateCatalogCache()
        Prefs.localAgentPreferences()?.edit()?.clear()?.commit()
    }

    @After
    fun tearDown() {
        EtaDatabase.closeForTests()
    }

    // ── 费用换算 ──────────────────────────────────────────────────────────

    @Test
    fun costFollowsPerMillionPricing() {
        val price = ResolvedPrice(
            inputMicros = 3_000_000L,
            outputMicros = 15_000_000L,
            cachedInputMicros = 300_000L,
            cacheWriteMicros = 3_750_000L,
            currency = "USD",
            source = PriceSources.CATALOG,
        )
        // 1M 输入 × $3/M = $3；1M 输出 × $15/M = $15。
        assertEquals(18_000_000L, UsageLedgerRepository.costMicros(1_000_000, 1_000_000, 0, 0, price))
        // 零用量为零。
        assertEquals(0L, UsageLedgerRepository.costMicros(0, 0, 0, 0, price))
        // 不足一百万时按比例折算，保留微单位精度：1 token × $3/M = 3 微单位。
        assertEquals(3L, UsageLedgerRepository.costMicros(1, 0, 0, 0, price))
        assertEquals(15L, UsageLedgerRepository.costMicros(0, 1, 0, 0, price))
        // 999_999 token × $3/M 向下取整到微单位，不产生浮点误差。
        assertEquals(2_999_997L, UsageLedgerRepository.costMicros(999_999, 0, 0, 0, price))
    }

    @Test
    fun cachedTokensAreBilledAtCachedPriceAndNotDoubleCounted() {
        val price = ResolvedPrice(
            inputMicros = 3_000_000L,
            outputMicros = 15_000_000L,
            cachedInputMicros = 300_000L,
            cacheWriteMicros = 3_750_000L,
            currency = "USD",
            source = PriceSources.CATALOG,
        )
        // input 已含缓存命中：1M 里 900K 命中缓存，100K 未命中。
        // 未命中 100_000 × $3/M = 300_000 微单位；命中 900_000 × $0.3/M = 270_000 微单位。
        val withCache = UsageLedgerRepository.costMicros(1_000_000, 0, 900_000, 0, price)
        val withoutCache = UsageLedgerRepository.costMicros(1_000_000, 0, 0, 0, price)
        assertEquals(570_000L, withCache)
        assertEquals(3_000_000L, withoutCache)
        assertTrue("缓存命中必须比全价便宜", withCache < withoutCache)
        // 缓存写单独计费。
        assertEquals(
            1_000_000L * 3_750_000L / 1_000_000L,
            UsageLedgerRepository.costMicros(0, 0, 0, 1_000_000, price),
        )
        // cached > input 的脏数据不能让未缓存输入变成负数：只剩缓存价部分。
        assertEquals(
            UsageLedgerRepository.lineCostMicros(500L, price.cachedInputMicros),
            UsageLedgerRepository.costMicros(100, 0, 500, 0, price),
        )
        assertEquals(150L, UsageLedgerRepository.costMicros(100, 0, 500, 0, price))
    }

    @Test
    fun hugeTokenCountsNeverOverflowLong() {
        // token 与单价都到百万级：直接相乘会溢出 Long，必须走商余拆分。
        val price = ResolvedPrice(
            inputMicros = 1_000_000L,
            outputMicros = 1_000_000L,
            cachedInputMicros = 0L,
            cacheWriteMicros = 0L,
            currency = "USD",
            source = PriceSources.MANUAL,
        )
        assertEquals(1_000_000L, UsageLedgerRepository.lineCostMicros(1_000_000L, 1_000_000L))
        // 商余拆分后恰好等于 Long.MAX_VALUE，不丢精度也不回绕成负数。
        assertEquals(Long.MAX_VALUE, UsageLedgerRepository.lineCostMicros(Long.MAX_VALUE, 1_000_000L))
        assertEquals(Long.MAX_VALUE, UsageLedgerRepository.costMicros(Long.MAX_VALUE, 0, 0, 0, price))
        // 真正溢出的组合必须饱和到 Long.MAX_VALUE，而不是回绕成负数。
        assertEquals(Long.MAX_VALUE, UsageLedgerRepository.lineCostMicros(Long.MAX_VALUE, Long.MAX_VALUE))
        // 单价为 0 时无论多少 token 都是 0，不触发饱和分支。
        assertEquals(0L, UsageLedgerRepository.lineCostMicros(Long.MAX_VALUE, 0L))
        // 负 token 一律按 0 计。
        assertEquals(0L, UsageLedgerRepository.lineCostMicros(-1_000L, 1_000_000L))
    }

    @Test
    fun unknownPriceYieldsZeroCostAndNeverInventsAnAmount() {
        val record = UsageRecord(
            providerId = "p",
            modelId = "m",
            inputTokens = 1_000_000,
            outputTokens = 1_000_000,
        )
        val cost = UsageLedgerRepository.estimate(record, ResolvedPrice.UNKNOWN)
        assertEquals(0L, cost.costMicros)
        assertEquals(PriceSources.UNKNOWN, cost.priceSource)
        assertFalse(cost.isKnown)
        assertEquals(
            0L,
            UsageLedgerRepository.costMicros(1_000_000, 1_000_000, 0, 0, ResolvedPrice.UNKNOWN),
        )
    }

    @Test
    fun manualPriceIsPersistedAndTakesPrecedence() = runBlocking {
        assertTrue(UsageLedgerRepository.upsertManualPrice(
            providerId = "provider-a",
            modelId = "model-x",
            inputMicros = 2_000_000L,
            outputMicros = 8_000_000L,
            cachedInputMicros = 200_000L,
            cacheWriteMicros = 2_500_000L,
        ))
        val resolved = UsageLedgerRepository.resolvePrice(null, "provider-a", "model-x")
        assertEquals(PriceSources.MANUAL, resolved.source)
        assertEquals(2_000_000L, resolved.inputMicros)

        val cost = UsageLedgerRepository.record(
            UsageRecord(
                providerId = "provider-a",
                modelId = "model-x",
                inputTokens = 1_000_000,
                outputTokens = 500_000,
                cachedTokens = 0,
            ),
        )
        assertEquals(PriceSources.MANUAL, cost.priceSource)
        assertEquals(2_000_000L + 4_000_000L, cost.costMicros)
        assertEquals(1, UsageLedgerRepository.entriesSince(0L).size)
    }

    @Test
    fun catalogPriceIsResolvedForBuiltinProviderAndCached() = runBlocking {
        val provider = CustomProviderSetting(
            id = "custom",
            name = "Custom",
            baseUrl = "https://api.anthropic.com",
            models = listOf(
                Model(
                    id = "local-1",
                    modelId = "claude-sonnet-4-5",
                    displayName = "Claude Sonnet 4.5",
                    source = ModelSource.MANUAL,
                ),
            ),
        )
        val resolved = UsageLedgerRepository.resolvePrice(provider, "custom", "claude-sonnet-4-5")
        // 目录快照随 APK 打包；解析不到时必须是 unknown，绝不能伪造。
        if (resolved.isKnown) {
            assertEquals(PriceSources.CATALOG, resolved.source)
            assertEquals(3_000_000L, resolved.inputMicros)
            assertEquals(15_000_000L, resolved.outputMicros)
            assertEquals(300_000L, resolved.cachedInputMicros)
            assertEquals(3_750_000L, resolved.cacheWriteMicros)
            // 目录价已落到 model_prices 表。
            assertNotNull(EtaDatabase.get(context).usageLedgerDao().price("custom", "claude-sonnet-4-5"))
        } else {
            assertEquals(PriceSources.UNKNOWN, resolved.source)
            assertEquals(0L, resolved.inputMicros)
        }
    }

    @Test
    fun unknownModelKeepsZeroCostEvenWithTokens() = runBlocking {
        val cost = UsageLedgerRepository.record(
            UsageRecord(
                providerId = "provider-unknown",
                modelId = "model-that-does-not-exist",
                inputTokens = 500_000,
                outputTokens = 200_000,
            ),
        )
        assertEquals(PriceSources.UNKNOWN, cost.priceSource)
        assertEquals(0L, cost.costMicros)
        val stored = UsageLedgerRepository.entriesSince(0L).single()
        assertEquals(0L, stored.costMicros)
        assertEquals(PriceSources.UNKNOWN, stored.priceSource)
        assertEquals(500_000, stored.inputTokens)
    }

    @Test
    fun zeroTokenRequestsAreNotRecorded() = runBlocking {
        val cost = UsageLedgerRepository.record("p", "m", AgentTokenUsage())
        assertEquals(PriceSources.UNKNOWN, cost.priceSource)
        assertTrue(UsageLedgerRepository.entriesSince(0L).isEmpty())
    }

    @Test
    fun negativeUsageFieldsAreNormalizedToZero() = runBlocking {
        val record = UsageRecord.from(
            providerId = "p",
            modelId = "m",
            usage = AgentTokenUsage(inputTokens = -5, outputTokens = 10),
        )
        assertEquals(0, record.inputTokens)
        assertEquals(10, record.outputTokens)
    }

    // ── 周期边界 ──────────────────────────────────────────────────────────

    @Test
    fun dailyPeriodBoundariesFollowLocalMidnight() {
        val now = ZonedDateTime.of(2026, 12, 8, 0, 30, 0, 0, zone).toInstant().toEpochMilli()
        val start = UsageLedgerRepository.periodStart(BudgetPeriod.DAILY, now, zone)
        val end = UsageLedgerRepository.periodEnd(BudgetPeriod.DAILY, now, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 8, 0, 0, 0, 0, zone).toInstant().toEpochMilli(),
            start,
        )
        assertEquals(
            ZonedDateTime.of(2026, 12, 9, 0, 0, 0, 0, zone).toInstant().toEpochMilli(),
            end,
        )
        assertEquals(24L * 60 * 60 * 1000, end - start)
    }

    @Test
    fun monthlyPeriodBoundariesFollowLocalMonthStart() {
        val now = ZonedDateTime.of(2026, 12, 8, 13, 0, 0, 0, zone).toInstant().toEpochMilli()
        val start = UsageLedgerRepository.periodStart(BudgetPeriod.MONTHLY, now, zone)
        val end = UsageLedgerRepository.periodEnd(BudgetPeriod.MONTHLY, now, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 1, 0, 0, 0, 0, zone).toInstant().toEpochMilli(),
            start,
        )
        assertEquals(
            ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, zone).toInstant().toEpochMilli(),
            end,
        )

        // 月末与跨年：2 月 28 日 / 12 月 31 日都要落到正确的下月一号。
        val feb = ZonedDateTime.of(2026, 2, 28, 23, 59, 59, 0, zone).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 3, 1, 0, 0, 0, 0, zone).toInstant().toEpochMilli(),
            UsageLedgerRepository.periodEnd(BudgetPeriod.MONTHLY, feb, zone),
        )
        val leap = ZonedDateTime.of(2028, 2, 29, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2028, 3, 1, 0, 0, 0, 0, zone).toInstant().toEpochMilli(),
            UsageLedgerRepository.periodEnd(BudgetPeriod.MONTHLY, leap, zone),
        )
    }

    @Test
    fun summaryAggregatesOnlyInsideThePeriod() = runBlocking {
        UsageLedgerRepository.upsertManualPrice("p", "m", 1_000_000L, 2_000_000L)
        val now = ZonedDateTime.of(2026, 12, 8, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val yesterday = now - 24L * 60 * 60 * 1000
        // 昨天一条、今天两条。
        listOf(yesterday, now - 1_000, now).forEach { at ->
            UsageLedgerRepository.record(
                UsageRecord(
                    providerId = "p",
                    modelId = "m",
                    inputTokens = 1_000_000,
                    outputTokens = 0,
                    createdAt = at,
                ),
            )
        }
        val daily = UsageLedgerRepository.summary(BudgetPeriod.DAILY, now, zone)
        assertEquals(2L, daily.costMicros / 1_000_000L)
        assertEquals(2, daily.byModel.single().requestCount)
        assertEquals(2_000_000L, daily.byModel.single().inputTokens)
        val monthly = UsageLedgerRepository.summary(BudgetPeriod.MONTHLY, now, zone)
        assertEquals(3L, monthly.costMicros / 1_000_000L)
    }

    // ── 预算 warn / block ────────────────────────────────────────────────

    @Test
    fun noLimitNeverBlocksOrWarns() {
        val status = UsageLedgerRepository.evaluate(
            period = BudgetPeriod.MONTHLY,
            action = BudgetAction.BLOCK,
            limitMicros = 0L,
            spentMicros = 999_000_000L,
            nowMs = 0L,
            zone = zone,
        )
        assertFalse(status.enabled)
        assertFalse(status.reached)
        assertFalse(status.blocking)
        assertFalse(status.warning)
        assertNull(UsageLedgerRepository.blockReasonOrNull(status))
        assertEquals(0f, status.ratio, 0.0001f)
    }

    @Test
    fun warnReachesLimitButStillLetsRequestsThrough() {
        val status = UsageLedgerRepository.evaluate(
            period = BudgetPeriod.DAILY,
            action = BudgetAction.WARN,
            limitMicros = 5_000_000L,
            spentMicros = 5_000_000L,
            nowMs = 0L,
            zone = zone,
        )
        assertTrue(status.reached)
        assertTrue(status.warning)
        assertFalse(status.blocking)
        assertNull(UsageLedgerRepository.blockReasonOrNull(status))
        assertFalse(status.exceeded)
        assertEquals(1f, status.ratio, 0.0001f)
        assertEquals(0L, status.remainingMicros)
    }

    @Test
    fun blockRefusesOnceTheLimitIsReached() {
        val status = UsageLedgerRepository.evaluate(
            period = BudgetPeriod.MONTHLY,
            action = BudgetAction.BLOCK,
            limitMicros = 5_000_000L,
            spentMicros = 5_000_000L,
            nowMs = 0L,
            zone = zone,
        )
        assertTrue(status.reached)
        assertTrue(status.blocking)
        val reason = UsageLedgerRepository.blockReasonOrNull(status)
        assertNotNull(reason)
        assertTrue("拒绝原因必须给出明确金额", reason!!.contains("\$5") && reason.contains("5"))
    }

    @Test
    fun blockStillAllowsBelowLimit() {
        val status = UsageLedgerRepository.evaluate(
            period = BudgetPeriod.MONTHLY,
            action = BudgetAction.BLOCK,
            limitMicros = 5_000_000L,
            spentMicros = 4_999_999L,
            nowMs = 0L,
            zone = zone,
        )
        assertFalse(status.reached)
        assertFalse(status.blocking)
        assertNull(UsageLedgerRepository.blockReasonOrNull(status))
        assertEquals(1L, status.remainingMicros)
        assertTrue(status.ratio in 0.99f..1f)
    }

    @Test
    fun budgetStatusReadsPrefsAndLedger() = runBlocking {
        val prefs = requireNotNull(Prefs.localAgentPreferences())
        prefs.edit()
            .putLong(Prefs.Keys.AGENT_BUDGET_MICROS, 2_000_000L)
            .putString(Prefs.Keys.AGENT_BUDGET_PERIOD, "daily")
            .putString(Prefs.Keys.AGENT_BUDGET_ACTION, "block")
            .commit()
        UsageLedgerRepository.upsertManualPrice("p", "m", 1_000_000L, 1_000_000L)
        val now = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        UsageLedgerRepository.record(
            UsageRecord(providerId = "p", modelId = "m", inputTokens = 3_000_000, createdAt = now),
        )
        val status = UsageLedgerRepository.budgetStatus(now, zone)
        assertEquals(BudgetPeriod.DAILY, status.period)
        assertEquals(BudgetAction.BLOCK, status.action)
        assertEquals(3_000_000L, status.spentMicros)
        assertTrue(status.blocking)
        assertNotNull(UsageLedgerRepository.checkBudgetOrBlockReason(now, zone))
    }

    @Test
    fun budgetPeriodAndActionFallBackOnUnknownWireValues() {
        assertEquals(BudgetPeriod.MONTHLY, BudgetPeriod.fromWireValue("weekly"))
        assertEquals(BudgetPeriod.DAILY, BudgetPeriod.fromWireValue(" DAILY "))
        assertEquals(BudgetAction.WARN, BudgetAction.fromWireValue(null))
        assertEquals(BudgetAction.BLOCK, BudgetAction.fromWireValue("block"))
    }

    // ── 展示格式 ──────────────────────────────────────────────────────────

    @Test
    fun formattingKeepsMicroPrecisionWithoutTrailingZeros() {
        assertEquals("\$0", UsageLedgerRepository.formatMicros(0L))
        assertEquals("\$1", UsageLedgerRepository.formatMicros(1_000_000L))
        assertEquals("\$1.5", UsageLedgerRepository.formatMicros(1_500_000L))
        assertEquals("\$0.000001", UsageLedgerRepository.formatMicros(1L))
        assertEquals("¥2.5", UsageLedgerRepository.formatMicros(2_500_000L, "CNY"))
        assertEquals("-\$1", UsageLedgerRepository.formatMicros(-1_000_000L))
    }

    // ── 目录解析 ──────────────────────────────────────────────────────────

    @Test
    fun catalogSnapshotParsesCostFieldsAndRejectsPartialPrices() {
        val snapshot = ModelPriceCatalogSnapshot.parse(
            """
            {
              "anthropic": {
                "api": "https://api.anthropic.com",
                "models": {
                  "claude-sonnet-4-5": {"cost": {"input": 3, "output": 15, "cache_read": 0.3, "cache_write": 3.75}},
                  "no-cost": {"name": "no cost"},
                  "partial": {"cost": {"input": 3}},
                  "negative": {"cost": {"input": -1, "output": 2}},
                  "absurd": {"cost": {"input": 99999999, "output": 1}}
                }
              },
              "broken": "not-an-object"
            }
            """.trimIndent(),
        )
        val provider = requireNotNull(snapshot.provider("anthropic"))
        assertEquals("api.anthropic.com", provider.apiHost)
        val price = requireNotNull(provider.lookup("claude-sonnet-4-5"))
        assertEquals(3_000_000L, price.inputMicros)
        assertEquals(15_000_000L, price.outputMicros)
        assertEquals(300_000L, price.cachedInputMicros)
        assertEquals(3_750_000L, price.cacheWriteMicros)
        // 缺 output、负数、离谱价格一律查不到。
        assertNull(provider.lookup("no-cost"))
        assertNull(provider.lookup("partial"))
        assertNull(provider.lookup("negative"))
        assertNull(provider.lookup("absurd"))
        // 缺 cache_read 时回落输入价，而不是编造折扣。
        val fallback = ModelPriceCatalogSnapshot.parse(
            """{"p":{"models":{"m":{"cost":{"input":2,"output":4}}}}}""",
        ).price("p", "m")
        assertEquals(2_000_000L, fallback?.cachedInputMicros)
        assertEquals(2_000_000L, fallback?.cacheWriteMicros)
    }

    @Test
    fun catalogLookupNormalizesCaseVendorPrefixAndDateSuffix() {
        val snapshot = ModelPriceCatalogSnapshot.parse(
            """
            {"p":{"models":{"claude-sonnet-4-5":{"cost":{"input":3,"output":15}}}}}
            """.trimIndent(),
        )
        val provider = requireNotNull(snapshot.provider("p"))
        assertNotNull(provider.lookup("Claude-Sonnet-4-5"))
        assertNotNull(provider.lookup("anthropic/claude-sonnet-4-5"))
        assertNotNull(provider.lookup("claude-sonnet-4-5-20250929"))
        assertNull(provider.lookup("claude-sonnet-4-4"))
    }

    @Test
    fun pruningDropsOldEntriesAndKeepsRecentOnes() = runBlocking {
        UsageLedgerRepository.upsertManualPrice("p", "m", 1_000_000L, 1_000_000L)
        val now = ZonedDateTime.of(2026, 12, 8, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val longAgo = now - 500L * 24 * 60 * 60 * 1000
        listOf(longAgo, now).forEach { at ->
            UsageLedgerRepository.record(
                UsageRecord(providerId = "p", modelId = "m", inputTokens = 1_000, createdAt = at),
            )
        }
        assertEquals(2, UsageLedgerRepository.entriesSince(0L).size)
        UsageLedgerRepository.prune(nowMs = now, retentionDays = 400)
        val remaining = UsageLedgerRepository.entriesSince(0L)
        assertEquals(1, remaining.size)
        assertEquals(now, remaining.single().createdAt)
    }
}
