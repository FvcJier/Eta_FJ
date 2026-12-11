package io.github.mangi.eta.data.repository

import android.content.Context
import android.util.AtomicFile
import java.io.File

/**
 * 破甲自定义规则的单文件存储。
 *
 * 与 `MEMORY.md` 分离：记忆是「用户可编辑的背景资料」，破甲规则是「运行配置」，
 * 两者语义不同，混在一个文件里会让记忆工具误把规则当作可改写的事实。
 *
 * 不做 revision 冲突检测——规则由用户在设置页独占写入，没有并发场景。
 */
internal object ArmorRuleRepository {
    private const val DIRECTORY = "agent"
    private const val FILE_NAME = "ARMOR.md"

    /** 上限与 AgentMemoryRepository 的核心预算同量级，避免规则吃掉上下文。 */
    private const val MAX_BYTES = 32 * 1024

    private val lock = Any()

    @Volatile
    private var file: AtomicFile? = null

    fun init(context: Context) {
        if (file != null) return
        synchronized(lock) {
            if (file != null) return
            val dir = File(context.applicationContext.filesDir, DIRECTORY)
            if (!dir.exists()) dir.mkdirs()
            file = AtomicFile(File(dir, FILE_NAME))
        }
    }

    /** 未初始化或读取失败时返回空串：规则缺失不应阻断会话。 */
    fun read(): String = runCatching {
        file?.readFully()?.toString(Charsets.UTF_8).orEmpty()
    }.getOrDefault("")

    fun write(content: String): Result<Unit> = runCatching {
        val target = file ?: error("ArmorRuleRepository not initialized")
        val encoded = content.take(MAX_BYTES).toByteArray(Charsets.UTF_8)
        val stream = target.startWrite()
        try {
            stream.write(encoded)
            target.finishWrite(stream)
        } catch (failure: Throwable) {
            target.failWrite(stream)
            throw failure
        }
    }
}
