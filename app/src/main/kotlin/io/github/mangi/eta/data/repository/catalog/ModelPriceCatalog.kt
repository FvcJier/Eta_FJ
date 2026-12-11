package io.github.mangi.eta.data.repository.catalog

import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import org.json.JSONObject

/**
 * models.dev 目录中一个模型的单价。
 *
 * 单位与 [io.github.mangi.eta.data.db.ModelPriceEntity] 一致：每百万 token 的价格，
 * 用百万分之一货币单位表示。目录里的 `cost.input` 等字段是「每百万 token 的美元数」，
 * 因此 3 美元/百万 token 对应 3_000_000。
 */
internal data class CatalogModelPrice(
    val providerKey: String,
    val modelId: String,
    val inputMicros: Long,
    val outputMicros: Long,
    val cachedInputMicros: Long,
    val cacheWriteMicros: Long,
    val currency: String = CURRENCY_USD,
) {
    companion object {
        const val CURRENCY_USD = "USD"
    }
}

/** 单个目录服务商的全部单价；`models` 以小写 modelId 为键。 */
internal data class CatalogProviderPrices(
    val key: String,
    val apiHost: String?,
    val models: Map<String, CatalogModelPrice>,
) {
    /**
     * 按 modelId 取价：精确 → 去掉 `vendor/` 前缀 → 去掉末尾日期后缀。
     *
     * 只做有界的三次查表，不做任何模糊相似度匹配——猜出来的价格比没有价格更危险。
     */
    fun lookup(modelId: String): CatalogModelPrice? {
        val normalized = modelId.trim().lowercase()
        if (normalized.isEmpty()) return null
        models[normalized]?.let { return it }
        val bare = normalized.substringAfterLast('/')
        models[bare]?.let { return it }
        val withoutDate = MODEL_DATE_SUFFIX.replace(normalized, "")
        if (withoutDate != normalized) {
            models[withoutDate]?.let { return it }
            models[withoutDate.substringAfterLast('/')]?.let { return it }
        }
        return null
    }
}

/**
 * models.dev 目录的单价快照。
 *
 * 与 [CommunityCatalogParser] 刻意分开：那边只保留可导入的对话模型并丢弃 `cost`，
 * 这边只关心价格，因此不走「可导入」过滤（`tool_call`、`modalities` 等），
 * 避免某个模型因为不可导入就查不到价。
 */
internal data class ModelPriceCatalogSnapshot(
    val providers: List<CatalogProviderPrices>,
) {
    private val byKey: Map<String, CatalogProviderPrices> =
        providers.associateBy { it.key.lowercase() }

    private val byHost: Map<String, CatalogProviderPrices> =
        providers.mapNotNull { provider -> provider.apiHost?.let { it to provider } }.toMap()

    val priceCount: Int get() = providers.sumOf { it.models.size }

    fun provider(key: String): CatalogProviderPrices? = byKey[key.trim().lowercase()]

    /** 自定义服务商按 baseUrl 主机匹配目录服务商；同主机多个条目时取后者。 */
    fun providerByHost(host: String): CatalogProviderPrices? = byHost[host.trim().lowercase()]

    fun price(providerKey: String, modelId: String): CatalogModelPrice? =
        provider(providerKey)?.lookup(modelId)

    companion object {
        val EMPTY = ModelPriceCatalogSnapshot(emptyList())

        /** 目录单价的合理上限：每百万 token 100 万美元，超过视为脏数据丢弃。 */
        private const val MAX_USD_PER_MILLION = 1_000_000.0

        private const val MICRO_SCALE = 6

        fun parse(raw: String): ModelPriceCatalogSnapshot {
            val root = JSONObject(raw)
            val providers = buildList {
                val ids = root.keys()
                while (ids.hasNext()) {
                    val id = ids.next()
                    val item = root.optJSONObject(id) ?: continue
                    parseProvider(id, item)?.let(::add)
                }
            }
            return ModelPriceCatalogSnapshot(providers)
        }

        private fun parseProvider(key: String, source: JSONObject): CatalogProviderPrices? {
            if (key.isBlank()) return null
            val models = source.optJSONObject("models") ?: return null
            val prices = buildMap {
                val ids = models.keys()
                while (ids.hasNext()) {
                    val modelId = ids.next()
                    val model = models.optJSONObject(modelId) ?: continue
                    parsePrice(key, modelId, model)?.let { put(it.modelId.lowercase(), it) }
                }
            }
            if (prices.isEmpty()) return null
            val apiHost = source.optString("api").trim().takeIf(String::isNotBlank)?.let(::hostOf)
            return CatalogProviderPrices(key = key, apiHost = apiHost, models = prices)
        }

        /**
         * 只有同时给出 input 与 output 的模型才算「已知价格」。
         *
         * 缺任一项都整体放弃：只拿一半价格去折算会得到一个看起来合理、实际虚构的金额。
         * 缓存读写单价缺失时按输入单价计费——这是偏低的下限，但不会凭空造出折扣。
         */
        private fun parsePrice(
            providerKey: String,
            modelId: String,
            source: JSONObject,
        ): CatalogModelPrice? {
            if (modelId.isBlank() || modelId.length > MAX_MODEL_ID_CHARS) return null
            val cost = source.optJSONObject("cost") ?: return null
            val input = cost.microsOrNull("input") ?: return null
            val output = cost.microsOrNull("output") ?: return null
            return CatalogModelPrice(
                providerKey = providerKey,
                modelId = modelId,
                inputMicros = input,
                outputMicros = output,
                cachedInputMicros = cost.microsOrNull("cache_read") ?: input,
                cacheWriteMicros = cost.microsOrNull("cache_write") ?: input,
            )
        }

        private fun JSONObject.microsOrNull(name: String): Long? {
            if (!has(name) || isNull(name)) return null
            val raw = opt(name)
            val usd = when (raw) {
                is Number -> raw.toDouble()
                is String -> raw.trim().toDoubleOrNull() ?: return null
                else -> return null
            }
            if (!usd.isFinite() || usd < 0.0 || usd > MAX_USD_PER_MILLION) return null
            return runCatching {
                BigDecimal.valueOf(usd)
                    .movePointRight(MICRO_SCALE)
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact()
            }.getOrNull()
        }

        private fun hostOf(url: String): String? =
            runCatching { URI(url).host?.lowercase() }.getOrNull()?.takeIf(String::isNotBlank)

        private const val MAX_MODEL_ID_CHARS = 200
    }
}

private val MODEL_DATE_SUFFIX = Regex("-\\d{8}$|-\\d{4}-\\d{2}-\\d{2}$")
