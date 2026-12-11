package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.tool.AttachmentDigestStore

enum class AgentFileReferenceKind {
    File,
    Directory,
    /**
     * 视频附件。视频不进模型上下文当文本：附件链按时间抽帧并作为图片注入，
     * 这里只保留路径供模型定位，因此不要求终端工具可用。
     */
    Video,
}

data class AgentFileReference(
    val displayName: String,
    val absolutePath: String,
    val kind: AgentFileReferenceKind,
)

internal data class AgentFileReferencePrompt(
    val request: String,
    val references: List<AgentFileReference>,
)

/**
 * 视频文件扩展名；网关、提示编解码与附件链共用同一份判定。
 * 不含 `ts`：TypeScript 源码同样是 .ts，按扩展名判定视频会误伤用户代码附件。
 */
internal val VIDEO_FILE_EXTENSIONS = setOf(
    "mp4", "mkv", "webm", "mov", "avi", "flv", "wmv", "m4v", "3gp", "mpg", "mpeg", "m2ts",
)

internal fun String.isVideoPath(): Boolean {
    val name = substringAfterLast('/')
    return name.substringAfterLast('.', "").lowercase() in VIDEO_FILE_EXTENSIONS
}

internal object AgentFileReferencePolicy {
    fun canSend(
        references: List<AgentFileReference>,
        terminalToolsEnabled: Boolean,
    ): Boolean = references.isEmpty() ||
        terminalToolsEnabled ||
        // 视频附件由抽帧链路处理，不需要模型自己 read_file。
        references.all { it.kind == AgentFileReferenceKind.Video }

    fun titleSource(
        request: String,
        references: List<AgentFileReference>,
    ): String = request.ifBlank { references.firstOrNull()?.displayName.orEmpty() }
}

/** 生成并解析 Eta 自己写入用户消息的本地路径上下文。 */
internal object AgentFileReferencePromptCodec {
    private const val FILES_HEADER = "# Files mentioned by the user:"
    private const val REQUEST_HEADER = "## My request:"
    private const val DIGEST_HEADER = "# Attachment digests:"
    private const val DIGEST_DELIMITER = "\n\n$DIGEST_HEADER\n"
    private const val ENTRY_PREFIX = "## "

    fun format(
        request: String,
        references: List<AgentFileReference>,
    ): String {
        val uniqueReferences = references.distinctBy { it.absolutePath }
        if (uniqueReferences.isEmpty()) return request

        // 预解析摘要由 AgentAttachmentController 在附加时异步算好放进内存缓存；
        // 发送路径只做 O(1) 查表，不做任何 IO，避免解析阻塞输入框。
        val digest = AttachmentDigestStore.digestFor(uniqueReferences.map { it.absolutePath })

        return buildString {
            appendLine(FILES_HEADER)
            appendLine()
            uniqueReferences.forEachIndexed { index, reference ->
                if (index > 0) appendLine()
                append(ENTRY_PREFIX)
                append(reference.displayLabel)
                append(": ")
                appendLine(reference.absolutePath)
            }
            appendLine()
            append(REQUEST_HEADER)
            if (request.isNotEmpty()) {
                appendLine()
                append(request)
            }
            if (digest.isNotEmpty()) {
                appendLine()
                appendLine()
                appendLine(DIGEST_HEADER)
                appendLine()
                append(digest)
            }
        }
    }

    fun parse(content: String): AgentFileReferencePrompt {
        val prefix = "$FILES_HEADER\n\n"
        if (!content.startsWith(prefix)) {
            return AgentFileReferencePrompt(request = content, references = emptyList())
        }
        val requestDelimiter = "\n\n$REQUEST_HEADER"
        val requestHeaderIndex = content.indexOf(requestDelimiter, startIndex = prefix.length)
        if (requestHeaderIndex < 0) {
            return AgentFileReferencePrompt(request = content, references = emptyList())
        }

        val entriesText = content.substring(prefix.length, requestHeaderIndex)
        val references = entriesText
            .split("\n\n")
            .mapNotNull(::parseReference)
        if (references.isEmpty() || references.size != entriesText.split("\n\n").size) {
            return AgentFileReferencePrompt(request = content, references = emptyList())
        }

        val requestStart = requestHeaderIndex + requestDelimiter.length
        // 摘要段永远在请求正文之后；取最后一次出现可避免用户自己打出同样标题时把正文截断。
        val digestIndex = content.lastIndexOf(DIGEST_DELIMITER)
            .takeIf { it >= requestStart }
            ?: content.length
        val request = when {
            requestStart >= digestIndex -> ""
            content.getOrNull(requestStart) == '\n' -> content.substring(requestStart + 1, digestIndex)
            else -> return AgentFileReferencePrompt(request = content, references = emptyList())
        }
        return AgentFileReferencePrompt(
            request = request,
            references = references.distinctBy { it.absolutePath },
        )
    }

    private fun parseReference(line: String): AgentFileReference? {
        if (!line.startsWith(ENTRY_PREFIX) || line.contains('\n')) return null
        val body = line.removePrefix(ENTRY_PREFIX)
        val delimiterIndex = body.lastIndexOf(": /")
        if (delimiterIndex <= 0) return null
        val rawLabel = body.substring(0, delimiterIndex)
        val absolutePath = body.substring(delimiterIndex + 2)
        val isDirectory = rawLabel.endsWith('/')
        val displayName = rawLabel.removeSuffix("/")
        if (
            displayName.isBlank() ||
            displayName.hasUnsupportedControlCharacter() ||
            !absolutePath.startsWith('/') ||
            absolutePath.hasUnsupportedControlCharacter()
        ) {
            return null
        }
        // 视频种类按路径扩展名还原：标签本身不承载种类，文件名往返保持无损。
        val kind = when {
            isDirectory -> AgentFileReferenceKind.Directory
            absolutePath.isVideoPath() -> AgentFileReferenceKind.Video
            else -> AgentFileReferenceKind.File
        }
        return AgentFileReference(
            displayName = displayName,
            absolutePath = absolutePath,
            kind = kind,
        )
    }

    private val AgentFileReference.displayLabel: String
        get() = displayName + if (kind == AgentFileReferenceKind.Directory) "/" else ""
}

internal fun String.hasUnsupportedControlCharacter(): Boolean =
    any { it == '\u0000' || it == '\r' || it == '\n' || it.isISOControl() }
