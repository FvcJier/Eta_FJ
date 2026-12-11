package io.github.mangi.eta.data.repository

import android.content.Context
import android.util.AtomicFile
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ModelPriceEntity
import io.github.mangi.eta.data.db.UsageLedgerDao
import io.github.mangi.eta.data.db.UsageLedgerEntity
import io.github.mangi.eta.data.db.UsageTotalsRow
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import io.github.mangi.eta.data.repository.catalog.CatalogModelPrice
import io.github.mangi.eta.data.repository.catalog.ModelPriceCatalogSnapshot
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 预算周期。 */
internal enum class BudgetPeriod(val wireValue: String) {
    DAILY("daily"),
    MONTHLY("monthly"),
    ;

    companion object {
        fun fromWireValue(value: String?): BudgetPeriod =
            entries.firstOrNull { it.wireValue == value?.trim()?.lowercase() } ?: MONTHLY
    }
}

/** 达到预算上限后的动作。 */
internal enum class BudgetAction(val wireValue: String) {
    WARN("warn"),
    BLOCK("block"),
    ;

    companion object {
        fun fromWireValue(value: String?): BudgetAction =
            entries.firstOrNull { it.wireValue == value?.trim()?.lowercase() } ?: WARN
    }
}

/** 单价来源；`unknown` 表示取不到价，此时台账金额必须是 0。 */
internal object PriceSources {
    const val CATALOG = "catalog"
    const val MANUAL = "manual"
    const val UNKNOWN = "unknown"
}

/** 一次请求的用量（已归一为非负计数）。 */
internal data class UsageRecord(
    val providerId: String,
    val modelId: String,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val conversationId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val id: String = UUID.randomUUID().toString(),
) {
    val hasTokens: Boolean
        get() = inputTokens > 0 || outputTokens > 0 || cachedTokens > 0 ||
            cacheWriteTokens > 0 || reasoningTokens > 0

    companion object {
        fun from(
            providerId: String,
            modelId: String,
            usage: AgentTokenUsage,
            conversationId: String? = null,
            createdAt: Long = System.currentTimeMillis(),
            id: String = UUID.randomUUID().toString(),
        ): UsageRecord = UsageRecord(
            providerId = providerId,
            modelId = modelId,
            inputTokens = usage.inputTokens.orZero(),
            outputTokens = usage.outputTokens.orZero(),
            cachedTokens = usage.cachedTokens.orZero(),
            cacheWriteTokens = usage.cacheWriteTokens.orZero(),
            reasoningTokens = usage.reasoningTokens.orZero(),
            conversationId = conversationId,
            createdAt = createdAt,
            id = id,
        )

        private fun Int?.orZero(): Int = this?.takeIf { it > 0 } ?: 0
    }
}

/** 一次用量折算出的金额与单价来源。 */
internal data class UsageCost(
    val costMicros: Long,
    val currency: String,
    val priceSource: String,
) {
    val isKnown: Boolean get() = priceSource != PriceSources.UNKNOWN

    companion object {
        val UNKNOWN = UsageCost(0L, CatalogModelPrice.CURRENCY_USD, PriceSources.UNKNOWN)
    }
}

/**
 * 预算占用快照。纯数据 + 纯判定，不依赖 Android，可直接单测。
 *
 * @param limitMicros 0 表示不限制。
 */
internal data class BudgetStatus(
    val period: BudgetPeriod,
    val action: BudgetAction,
    /** 周期起点（含）的 epoch 毫秒。 */
    val periodStart: Long,
    /** 周期终点（不含）的 epoch 毫秒。 */
    val periodEnd: Long,
    val limitMicros: Long,
    val spentMicros: Long,
) {
    /** 0 表示不限制。 */
    val enabled: Boolean get() = limitMicros > 0L

    val remainingMicros: Long get() = (limitMicros - spentMicros).coerceAtLeast(0L)

    /** 达到或超过上限；未设上限时恒为 false。 */
    val reached: Boolean get() = enabled && spentMicros >= limitMicros

    /** 已越过上限；用于 warn 的措辞：达到与超出都提示，但只有超出才说“已超出”。 */
    val exceeded: Boolean get() = enabled && spentMicros > limitMicros

    /** block 动作下必须拒绝新请求。 */
    val blocking: Boolean get() = reached && action == BudgetAction.BLOCK

    /** 达到上限且只提示：调用方应发提示事件但放行请求。 */
    val warning: Boolean get() = reached && action == BudgetAction.WARN

    /** 占用比例，0f..1f；未设上限或花费为 0 时为 0f。 */
    val ratio: Float
        get() = when {
            !enabled || spentMicros <= 0L -> 0f
            else -> (spentMicros.toDouble() / limitMicros.toDouble()).coerceIn(0.0, 1.0).toFloat()
        }
}

/** 周期账单汇总。 */
internal data class UsageSummary(
    val period: BudgetPeriod,
    val periodStart: Long,
    val periodEnd: Long,
    val costMicros: Long,
    val totalTokens: Long,
    val byModel: List<UsageTotalsRow>,
)

/** 单价解析结果。 */
internal data class ResolvedPrice(
    val inputMicros: Long,
    val outputMicros: Long,
    val cachedInputMicros: Long,
    val cacheWriteMicros: Long,
    val currency: String,
    val source: String,
) {
    val isKnown: Boolean get() = source != PriceSources.UNKNOWN

    companion object {
        val UNKNOWN = ResolvedPrice(0L, 0L, 0L, 0L, CatalogModelPrice.CURRENCY_USD, PriceSources.UNKNOWN)
    }
}

/**
 * 花费台账、单价与预算。
 *
 * 金额一律用百万分之一货币单位的 Long 累加，避免浮点漂移。
 * 任何取不到单价的用量都写 `priceSource = "unknown"` 且 `costMicros = 0`——宁可报「未知」，
 * 也不给出编造的金额。
 */
internal object UsageLedgerRepository {
    private const val SNAPSHOT_ASSET = "catalog/models-dev-api.json.gzip"
    private const val CACHE_FILE = "catalog/models-dev-api.json"
    private const val MAX_JSON_BYTES = 8 * 1024 * 1024
    private const val DEFAULT_RETENTION_DAYS = 400
    private const val TOKENS_PER_MILLION = 1_000_000L
    private const val MICRO_PER_UNIT = 1_000_000L
    private const val MICRO_DIGITS = 6
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedCatalog: ModelPriceCatalogSnapshot? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    // ── 费用换算 ──────────────────────────────────────────────────────────

    /**
     * 把 token 数与「每百万 token 单价」折算成百万分之一货币单位。
     *
     * `tokens * microsPerMillion / 1_000_000`：token 可达百万级、单价也可达百万级，
     * 直接相乘会溢出 Long。这里先拆成商与余数分别相乘（商部分用 [Math.multiplyHigh]
     * 做饱和检测），再相加，全程无浮点参与。
     */
    fun lineCostMicros(tokens: Long, microsPerMillion: Long): Long {
        if (tokens <= 0L || microsPerMillion <= 0L) return 0L
        val quotient = tokens / TOKENS_PER_MILLION
        val remainder = tokens % TOKENS_PER_MILLION
        val fromQuotient = saturatingMultiply(quotient, microsPerMillion)
        val fromRemainder = saturatingMultiply(remainder, microsPerMillion) / TOKENS_PER_MILLION
        return saturatingAdd(fromQuotient, fromRemainder)
    }

    /**
     * 一次请求的费用。
     *
     * `inputTokens` 视为已包含缓存读命中部分（OpenAI 的 `prompt_tokens` 与 Gemini 的
     * `promptTokenCount` 都是如此），因此未缓存输入 = input - cached；缓存读按缓存价、
     * 缓存写按缓存写价计。推理 token 已包含在 output 中，不重复计费。
     *
     * 取不到单价时恒为 0，调用方据 [ResolvedPrice.isKnown] 写 `priceSource`。
     */
    fun costMicros(
        inputTokens: Long,
        outputTokens: Long,
        cachedTokens: Long,
        cacheWriteTokens: Long,
        price: ResolvedPrice,
    ): Long {
        if (!price.isKnown) return 0L
        val cached = cachedTokens.coerceAtLeast(0L)
        val uncachedInput = (inputTokens - cached).coerceAtLeast(0L)
        return saturatingAdd(
            saturatingAdd(
                lineCostMicros(uncachedInput, price.inputMicros),
                lineCostMicros(cached, price.cachedInputMicros),
            ),
            saturatingAdd(
                lineCostMicros(cacheWriteTokens.coerceAtLeast(0L), price.cacheWriteMicros),
                lineCostMicros(outputTokens.coerceAtLeast(0L), price.outputMicros),
            ),
        )
    }

    fun estimate(record: UsageRecord, price: ResolvedPrice): UsageCost {
        if (!price.isKnown) return UsageCost.UNKNOWN
        return UsageCost(
            costMicros = costMicros(
                inputTokens = record.inputTokens.toLong(),
                outputTokens = record.outputTokens.toLong(),
                cachedTokens = record.cachedTokens.toLong(),
                cacheWriteTokens = record.cacheWriteTokens.toLong(),
                price = price,
            ),
            currency = price.currency,
            priceSource = price.source,
        )
    }

    // ── 周期边界 ──────────────────────────────────────────────────────────

    fun periodStart(period: BudgetPeriod, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        when (period) {
            BudgetPeriod.DAILY -> nowMs.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            BudgetPeriod.MONTHLY -> nowMs.atZone(zone).toLocalDate().withDayOfMonth(1)
                .atStartOfDay(zone).toInstant().toEpochMilli()
        }

    fun periodEnd(period: BudgetPeriod, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        when (period) {
            // 按日历日推进而不是加 24 小时：夏令时切换日只有 23 或 25 小时。
            BudgetPeriod.DAILY -> nowMs.atZone(zone).toLocalDate().plusDays(1)
                .atStartOfDay(zone).toInstant().toEpochMilli()
            BudgetPeriod.MONTHLY -> YearMonth.from(nowMs.atZone(zone)).plusMonths(1)
                .atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }

    // ── 预算判定（纯函数） ────────────────────────────────────────────────

    /** 按给定参数评估预算占用；[budgetStatus] 只是把 Prefs 与台账喂进来。 */
    fun evaluate(
        period: BudgetPeriod,
        action: BudgetAction,
        limitMicros: Long,
        spentMicros: Long,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): BudgetStatus = BudgetStatus(
        period = period,
        action = action,
        periodStart = periodStart(period, nowMs, zone),
        periodEnd = periodEnd(period, nowMs, zone),
        limitMicros = limitMicros.coerceAtLeast(0L),
        spentMicros = spentMicros.coerceAtLeast(0L),
    )

    // ── 单价 ──────────────────────────────────────────────────────────────

    /**
     * 目录单价快照：优先读在线缓存，其次读随 APK 打包的快照。
     *
     * 与 [io.github.mangi.eta.data.repository.catalog.CommunityCatalogRepository] 共用同一份
     * models.dev 数据，但这里走独立的轻量解析，不受「可导入对话模型」过滤影响
     * （embedding / rerank 等模型也能查到价）。
     */
    suspend fun catalog(): ModelPriceCatalogSnapshot {
        cachedCatalog?.let { return it }
        val context = appContext ?: return ModelPriceCatalogSnapshot.EMPTY
        return withContext(Dispatchers.IO) {
            cachedCatalog?.let { return@withContext it }
            val snapshot = loadCatalog(context)
            cachedCatalog = snapshot
            snapshot
        }
    }

    /** 丢弃进程内缓存，下次读取重新解析（目录刷新后调用）。 */
    fun invalidateCatalogCache() {
        cachedCatalog = null
    }

    private fun loadCatalog(context: Context): ModelPriceCatalogSnapshot {
        val fromCache = runCatching {
            AtomicFile(cacheFile(context)).openRead().use { it.readUtf8Limited() }
        }.getOrNull()
        if (!fromCache.isNullOrBlank()) {
            runCatching { ModelPriceCatalogSnapshot.parse(fromCache) }.getOrNull()?.let { return it }
        }
        val fromAsset = runCatching {
            context.assets.open(SNAPSHOT_ASSET).use { asset ->
                GZIPInputStream(asset).use { it.readUtf8Limited() }
            }
        }.getOrNull()
        if (!fromAsset.isNullOrBlank()) {
            runCatching { ModelPriceCatalogSnapshot.parse(fromAsset) }.getOrNull()?.let { return it }
        }
        return ModelPriceCatalogSnapshot.EMPTY
    }

    /**
     * 解析一个服务商 + 模型的单价。优先级：
     * 1. 手动覆盖（`source = manual`）或库中已缓存的目录价；
     * 2. models.dev 目录（内置服务商按 sourceType 映射，自定义服务商按 baseUrl 主机匹配）；
     * 3. 取不到 → `unknown`，金额 0。
     */
    suspend fun resolvePrice(provider: ProviderSetting?, providerId: String, modelId: String): ResolvedPrice {
        val dao = daoOrNull() ?: return ResolvedPrice.UNKNOWN
        dao.price(providerId, modelId)?.let { return it.toResolved() }
        val catalogPrice = catalogPriceFor(provider, providerId, modelId) ?: return ResolvedPrice.UNKNOWN
        val entity = ModelPriceEntity(
            providerId = providerId,
            modelId = modelId,
            inputMicros = catalogPrice.inputMicros,
            outputMicros = catalogPrice.outputMicros,
            cachedInputMicros = catalogPrice.cachedInputMicros,
            cacheWriteMicros = catalogPrice.cacheWriteMicros,
            currency = catalogPrice.currency,
            source = PriceSources.CATALOG,
            updatedAt = System.currentTimeMillis(),
        )
        // 缓存目录价时不能覆盖用户手动值：并发写入时以库中现存值为准。
        if (dao.price(providerId, modelId) == null) {
            runCatching { dao.upsertPrice(entity) }
        }
        return entity.toResolved()
    }

    private suspend fun catalogPriceFor(
        provider: ProviderSetting?,
        providerId: String,
        modelId: String,
    ): CatalogModelPrice? {
        if (modelId.isBlank()) return null
        val snapshot = catalog()
        if (snapshot.providers.isEmpty()) return null
        for (key in catalogKeysFor(provider, providerId, snapshot)) {
            snapshot.price(key, modelId)?.let { return it }
        }
        return null
    }

    private fun catalogKeysFor(
        provider: ProviderSetting?,
        providerId: String,
        snapshot: ModelPriceCatalogSnapshot,
    ): List<String> {
        val keys = linkedSetOf<String>()
        val sourceType = provider?.let(ProviderSourceRegistry::resolve)
            ?: builtinSourceType(providerId)
        CATALOG_KEY_BY_SOURCE_TYPE[sourceType]?.let(keys::add)
        provider?.baseUrl?.let(::hostOf)?.let(snapshot::providerByHost)?.key?.let(keys::add)
        return keys.toList()
    }

    /** 台账里的 providerId 是本地主键，取价时可能已没有 ProviderSetting：只能按内置 ID 兜底。 */
    private fun builtinSourceType(providerId: String): String? = when (providerId) {
        BuiltinProviders.OPENAI_ID -> ProviderSourceTypes.OPENAI
        BuiltinProviders.ANTHROPIC_ID -> ProviderSourceTypes.ANTHROPIC
        BuiltinProviders.GEMINI_ID -> ProviderSourceTypes.GEMINI
        BuiltinProviders.XAI_ID -> ProviderSourceTypes.XAI
        BuiltinProviders.BAILIAN_ID -> ProviderSourceTypes.BAILIAN
        BuiltinProviders.DEEPSEEK_ID -> ProviderSourceTypes.DEEPSEEK
        BuiltinProviders.KIMI_ID -> ProviderSourceTypes.MOONSHOT
        BuiltinProviders.MIMO_ID -> ProviderSourceTypes.MIMO
        BuiltinProviders.MINIMAX_ID -> ProviderSourceTypes.MINIMAX
        BuiltinProviders.STEPFUN_ID -> ProviderSourceTypes.STEPFUN
        BuiltinProviders.SILICONFLOW_ID -> ProviderSourceTypes.SILICONFLOW
        BuiltinProviders.OPENROUTER_ID -> ProviderSourceTypes.OPENROUTER
        else -> null
    }

    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()?.takeIf(String::isNotBlank)

    private val CATALOG_KEY_BY_SOURCE_TYPE: Map<String, String> = mapOf(
        ProviderSourceTypes.OPENAI to "openai",
        ProviderSourceTypes.ANTHROPIC to "anthropic",
        ProviderSourceTypes.GEMINI to "google",
        ProviderSourceTypes.XAI to "xai",
        ProviderSourceTypes.BAILIAN to "alibaba-cn",
        ProviderSourceTypes.DEEPSEEK to "deepseek",
        ProviderSourceTypes.MOONSHOT to "moonshotai-cn",
        ProviderSourceTypes.MIMO to "xiaomi",
        ProviderSourceTypes.MINIMAX to "minimax-cn",
        ProviderSourceTypes.STEPFUN to "stepfun",
        ProviderSourceTypes.SILICONFLOW to "siliconflow-cn",
        ProviderSourceTypes.OPENROUTER to "openrouter",
    )

    private fun ModelPriceEntity.toResolved(): ResolvedPrice = ResolvedPrice(
        inputMicros = inputMicros,
        outputMicros = outputMicros,
        cachedInputMicros = cachedInputMicros,
        cacheWriteMicros = cacheWriteMicros,
        currency = currency,
        source = source,
    )

    /** 手动覆盖单价；负数按 0 处理。 */
    suspend fun upsertManualPrice(
        providerId: String,
        modelId: String,
        inputMicros: Long,
        outputMicros: Long,
        cachedInputMicros: Long = inputMicros,
        cacheWriteMicros: Long = inputMicros,
        currency: String = CatalogModelPrice.CURRENCY_USD,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (providerId.isBlank() || modelId.isBlank()) return false
        val dao = daoOrNull() ?: return false
        dao.upsertPrice(
            ModelPriceEntity(
                providerId = providerId,
                modelId = modelId,
                inputMicros = inputMicros.coerceAtLeast(0L),
                outputMicros = outputMicros.coerceAtLeast(0L),
                cachedInputMicros = cachedInputMicros.coerceAtLeast(0L),
                cacheWriteMicros = cacheWriteMicros.coerceAtLeast(0L),
                currency = currency,
                source = PriceSources.MANUAL,
                updatedAt = nowMs,
            ),
        )
        return true
    }

    suspend fun prices(): List<ModelPriceEntity> = daoOrNull()?.prices().orEmpty()

    // ── 台账写入 ──────────────────────────────────────────────────────────

    /**
     * 写入一条台账并返回折算结果。
     *
     * 用量全为 0 的请求不写库（没有可计量的东西，留着只会污染按模型聚合的请求数）。
     */
    suspend fun record(record: UsageRecord, provider: ProviderSetting? = null): UsageCost {
        if (!record.hasTokens || record.providerId.isBlank() || record.modelId.isBlank()) {
            return UsageCost.UNKNOWN
        }
        val price = resolvePrice(provider, record.providerId, record.modelId)
        val cost = estimate(record, price)
        val dao = daoOrNull() ?: return cost
        dao.insert(
            UsageLedgerEntity(
                id = record.id,
                conversationId = record.conversationId,
                providerId = record.providerId,
                modelId = record.modelId,
                inputTokens = record.inputTokens,
                outputTokens = record.outputTokens,
                cachedTokens = record.cachedTokens,
                cacheWriteTokens = record.cacheWriteTokens,
                reasoningTokens = record.reasoningTokens,
                costMicros = cost.costMicros,
                currency = cost.currency,
                priceSource = cost.priceSource,
                createdAt = record.createdAt,
            ),
        )
        return cost
    }

    suspend fun record(
        providerId: String,
        modelId: String,
        usage: AgentTokenUsage,
        conversationId: String? = null,
        provider: ProviderSetting? = null,
        createdAt: Long = System.currentTimeMillis(),
    ): UsageCost = record(
        record = UsageRecord.from(providerId, modelId, usage, conversationId, createdAt),
        provider = provider,
    )

    // ── 聚合 ──────────────────────────────────────────────────────────────

    suspend fun summary(
        period: BudgetPeriod,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): UsageSummary {
        val from = periodStart(period, nowMs, zone)
        val to = periodEnd(period, nowMs, zone)
        val dao = daoOrNull()
        return UsageSummary(
            period = period,
            periodStart = from,
            periodEnd = to,
            costMicros = dao?.totalCost(from) ?: 0L,
            totalTokens = dao?.totalTokens(from) ?: 0L,
            byModel = dao?.totalsByModel(from).orEmpty(),
        )
    }

    suspend fun entriesSince(from: Long): List<UsageLedgerEntity> = daoOrNull()?.since(from).orEmpty()

    suspend fun entriesForConversation(conversationId: String): List<UsageLedgerEntity> =
        daoOrNull()?.forConversation(conversationId).orEmpty()

    // ── 预算 ──────────────────────────────────────────────────────────────

    suspend fun budgetStatus(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): BudgetStatus {
        val period = BudgetPeriod.fromWireValue(Prefs.budgetPeriod())
        val action = BudgetAction.fromWireValue(Prefs.budgetAction())
        val limit = Prefs.budgetMicros()
        val from = periodStart(period, nowMs, zone)
        // 未设上限时不必查库：没人在意的数字不值得一次数据库往返。
        val spent = if (limit > 0L) daoOrNull()?.totalCost(from) ?: 0L else 0L
        return evaluate(period, action, limit, spent, nowMs, zone)
    }

    /**
     * 请求发出前的预算闸门。
     *
     * 只在 [BudgetAction.BLOCK] 且本周期已用满时拒绝；返回 null 表示放行。
     * 必须在发出网络请求之前调用——已经发出去的请求再拦截毫无意义。
     */
    suspend fun checkBudgetOrBlockReason(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String? {
        val status = budgetStatus(nowMs, zone)
        return blockReasonOrNull(status)
    }

    /** 纯判定：block 且已用满才给拒绝原因，否则 null。 */
    fun blockReasonOrNull(status: BudgetStatus): String? =
        if (status.blocking) budgetReachedMessage(status) else null

    /** 达到上限时给用户看的说明（block 的拒绝原因与 warn 的提示共用）。 */
    fun budgetReachedMessage(status: BudgetStatus): String {
        val periodLabel = when (status.period) {
            BudgetPeriod.DAILY -> AppStrings.get(R.string.usage_budget_period_daily, "今日")
            BudgetPeriod.MONTHLY -> AppStrings.get(R.string.usage_budget_period_monthly, "本月")
        }
        return AppStrings.get(
            R.string.usage_budget_reached,
            "%1\$s花费 %2\$s 已达到预算上限 %3\$s",
            periodLabel,
            formatMicros(status.spentMicros),
            formatMicros(status.limitMicros),
        )
    }

    // ── 展示 ──────────────────────────────────────────────────────────────

    /** 把百万分之一货币单位格式化为带符号的金额串，例如 `$1.2345`。 */
    fun formatMicros(micros: Long, currency: String = CatalogModelPrice.CURRENCY_USD): String {
        val symbol = when (currency.uppercase()) {
            "USD" -> "\$"
            "CNY", "RMB" -> "¥"
            "EUR" -> "€"
            else -> "$currency "
        }
        val negative = micros < 0L
        val absolute = if (negative) -micros else micros
        val whole = absolute / MICRO_PER_UNIT
        val fraction = absolute % MICRO_PER_UNIT
        return buildString {
            if (negative) append('-')
            append(symbol)
            append(whole)
            if (fraction != 0L) {
                append('.')
                append(fraction.toString().padStart(MICRO_DIGITS, '0').trimEnd('0'))
            }
        }
    }

    /** 清理过期台账，默认保留 400 天，足够覆盖一个自然年的月账单复核。 */
    suspend fun prune(nowMs: Long = System.currentTimeMillis(), retentionDays: Int = DEFAULT_RETENTION_DAYS) {
        val dao = daoOrNull() ?: return
        dao.prune(nowMs - retentionDays.coerceAtLeast(1) * DAY_MS)
    }

    suspend fun clearAll() {
        val dao = daoOrNull() ?: return
        dao.deleteAllEntries()
        dao.deleteAllPrices()
    }

    // ── 内部 ──────────────────────────────────────────────────────────────

    private suspend fun daoOrNull(): UsageLedgerDao? {
        val context = appContext ?: return null
        return withContext(Dispatchers.IO) { EtaDatabase.get(context).usageLedgerDao() }
    }

    private fun cacheFile(context: Context): File =
        File(context.filesDir, CACHE_FILE).also { it.parentFile?.mkdirs() }

    private fun InputStream.readUtf8Limited(): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(output.size() + count <= MAX_JSON_BYTES) { "catalog exceeds size limit" }
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun Long.atZone(zone: ZoneId) = Instant.ofEpochMilli(this).atZone(zone)

    private fun saturatingMultiply(a: Long, b: Long): Long {
        if (a == 0L || b == 0L) return 0L
        val high = Math.multiplyHigh(a, b)
        val low = a * b
        if (high == (low shr (Long.SIZE_BITS - 1))) return low
        return if ((a > 0L) == (b > 0L)) Long.MAX_VALUE else Long.MIN_VALUE
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b
        if (((a xor sum) and (b xor sum)) < 0L) return if (a > 0L) Long.MAX_VALUE else Long.MIN_VALUE
        return sum
    }
}
