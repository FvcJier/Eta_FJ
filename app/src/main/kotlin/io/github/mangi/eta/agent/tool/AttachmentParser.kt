package io.github.mangi.eta.agent.tool

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/**
 * 附件预解析摘要的进程内缓存。
 *
 * 摘要不写入会话消息本体，也不落盘：它只是「这一轮让模型先看到文档结构」的临时上下文。
 * 解析在附加时算一次，发送时按绝对路径 O(1) 取回，避免每次发送都重新解压 PDF / Office。
 * 只用路径作键，不引用 [io.github.mangi.eta.agent.model.AgentFileReference]，
 * 这样 model 包不必反向依赖 tool 包。
 */
internal object AttachmentDigestStore {
    private const val MAX_ENTRIES = 32

    private val entries = object : LinkedHashMap<String, String>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_ENTRIES
    }

    fun put(absolutePath: String, digest: String) {
        if (absolutePath.isBlank() || digest.isBlank()) return
        synchronized(entries) { entries[absolutePath] = digest }
    }

    fun digestFor(absolutePath: String): String? =
        synchronized(entries) { entries[absolutePath] }

    fun digestFor(absolutePaths: List<String>): String {
        if (absolutePaths.isEmpty()) return ""
        return synchronized(entries) {
            absolutePaths.mapNotNull { entries[it] }
                .takeIf { it.isNotEmpty() }
                ?.joinToString("\n\n")
                .orEmpty()
        }
    }

    fun clear() = synchronized(entries) { entries.clear() }
}

/**
 * 待原生上传的视频附件暂存。
 *
 * 视频本体只在「模型 inputModalities 含 video」时进入模型上下文；它体积大、生命周期短，
 * 因此和摘要一样放进程内暂存而不是塞进会话状态：附加时写入一次，
 * [io.github.mangi.eta.agent.model.provider.AgentModelClient.complete] 按本次 prompt 里
 * 出现的文件路径取走并清空，保证不会跨 run 泄漏到别的会话。
 */
internal object AttachmentVideoStore {
    private const val MAX_ENTRIES = 8

    private val entries = object : LinkedHashMap<String, PendingVideo>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PendingVideo>?): Boolean =
            size > MAX_ENTRIES
    }

    /** 已物化为可上传引用的视频：reference 必须是 data URL 或 http(s) URL。 */
    internal data class PendingVideo(
        val absolutePath: String,
        val reference: String,
        val mimeType: String,
        val bytes: Int,
        val durationMillis: Long,
        val width: Int,
        val height: Int,
    )

    fun put(video: PendingVideo) {
        if (video.absolutePath.isBlank() || video.reference.isBlank()) return
        synchronized(entries) { entries[video.absolutePath] = video }
    }

    fun peek(absolutePath: String): PendingVideo? = synchronized(entries) { entries[absolutePath] }

    /** 按本次 prompt 里出现的路径取走视频并清空，避免同一视频在后续 run 里重复上传。 */
    fun drainFor(absolutePaths: List<String>): List<PendingVideo> {
        if (absolutePaths.isEmpty()) return emptyList()
        return synchronized(entries) {
            absolutePaths.mapNotNull { path -> entries.remove(path) }
        }
    }

    fun clear() = synchronized(entries) { entries.clear() }
}

/**
 * PDF / Office 附件预解析。
 *
 * 设计边界：
 * - 不引入任何新依赖（离线环境无法下载）。PDF 文本走自带的 FlateDecode 解压 + 内容流操作数扫描，
 *   页数与「无文本兜底图」走系统 [PdfRenderer]；Office 走内置 [ZipFile] + [XmlPullParser]。
 * - 解析结果只是**摘要**，不是全文：真正的全文仍由模型按需 read_file 读取原文件。
 *   因此体积上限以「一次用户消息里能安全塞下的字符数」为准，而不是文件大小。
 * - 所有上限都是硬数值并在下方注明理由；超限时只给元信息与前 N 页/前 N 字符。
 */
internal object AttachmentParser {

    /**
     * 解析超时（8 秒）。解析发生在发送前的后台线程，用户在等输入框恢复可用；
     * 8 秒足够解完常见 20 页以内的 PDF 与普通 Office，超过就让模型自己用 read_file 取全文。
     */
    const val PARSE_TIMEOUT_MS = 8_000L

    /**
     * 允许进入解析流程的源文件上限（32 MiB）。
     * 超过它的附件几乎必然是扫描件合集或超大工作簿，全文抽取既慢又没有信息增量，只给元信息即可。
     */
    const val MAX_SOURCE_BYTES = 32L * 1024 * 1024

    /**
     * PDF 内容流扫描实际读入堆内存的字节上限（16 MiB）。
     * 扫描需要整段内容流在内存里做标记匹配；16 MiB 连同解压缓冲把峰值堆压在 64 MiB 以内，
     * 再大就可能在低内存机型上被系统杀掉。超过该前缀的部分直接放弃并在摘要里标 truncated。
     */
    const val MAX_PDF_SCAN_BYTES = 16 * 1024 * 1024

    /**
     * 注入用户消息的摘要字符上限（24 000 字符，约 6–8k token）。
     * 摘要拼在用户消息尾部，会占用整轮上下文；再大就会明显挤压对话历史与工具结果。
     */
    const val MAX_OUTPUT_CHARS = 24_000

    /**
     * PDF 兜底渲染的页面数上限（4 页）。与视频抽帧思路一致：够看清版式即可，
     * 页面位图是纯像素开销，多渲染对单轮问答没有额外信息增量。
     */
    const val MAX_PDF_FALLBACK_IMAGES = 4

    /** PDF 兜底渲染长边上限（1024 px）：单页 ARGB_8888 位图约 1.4 MB，4 页峰值可控。 */
    const val MAX_PDF_FALLBACK_LONG_EDGE_PX = 1_024

    /** PDF 兜底渲染 JPEG 质量：版式可读即可，不追求无损。 */
    const val PDF_FALLBACK_JPEG_QUALITY = 78

    /**
     * 单个 Office XML 条目解压上限（8 MiB）。
     * 防御 zip bomb：word/document.xml 正常在几十 KB 到 1 MB，8 MiB 已是极宽裕的边界。
     */
    const val MAX_XML_ENTRY_BYTES = 8L * 1024 * 1024

    /**
     * 一次解析累计读取的 XML 字节上限（32 MiB）。
     * 与 [MAX_XML_ENTRY_BYTES] 共同限制「多个条目各自合法但总量爆炸」的情形。
     */
    const val MAX_XML_TOTAL_BYTES = 32L * 1024 * 1024

    internal enum class DocumentKind(val label: String) {
        Pdf("pdf"),
        Docx("docx"),
        Xlsx("xlsx"),
        Pptx("pptx"),
        Unsupported("unsupported"),
    }

    internal data class Result(
        val kind: DocumentKind,
        val fileName: String,
        val sizeBytes: Long,
        /** 总页数（PDF）/ 工作表或幻灯片数（Office）；未知为 null。 */
        val pageCount: Int?,
        val text: String,
        val truncated: Boolean,
        val timedOut: Boolean,
        /** 无文本 PDF 的页面兜底图，JPEG 字节。 */
        val fallbackImages: List<ByteArray> = emptyList(),
    ) {
        val hasText: Boolean get() = text.isNotBlank()

        fun digest(): String = buildString {
            append("## ").append(fileName).append('\n')
            append("kind=").append(kind.label)
            pageCount?.let { append(" pages=").append(it) }
            append(" bytes=").append(sizeBytes)
            append(" truncated=").append(truncated)
            append(" timed_out=").append(timedOut).append('\n')
            if (hasText) {
                append(text)
            } else {
                append("[no extractable text; use read_file on the original file for its content]")
            }
        }
    }

    internal sealed interface BoundedOutcome<out T> {
        data class Completed<T>(val value: T) : BoundedOutcome<T>
        data object TimedOut : BoundedOutcome<Nothing>
        data class Failed(val reason: String) : BoundedOutcome<Nothing>
    }

    /**
     * 在独立守护线程上执行解析并施加硬超时。
     * 超时后中断工作线程；解析本身只读源文件，中断不会留下半成品。
     */
    internal fun <T> runBounded(timeoutMillis: Long, block: () -> T): BoundedOutcome<T> {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "eta-attachment-parse").apply { isDaemon = true }
        }
        var future: Future<T>? = null
        return try {
            future = executor.submit(block)
            BoundedOutcome.Completed(future.get(timeoutMillis.coerceAtLeast(1L), TimeUnit.MILLISECONDS))
        } catch (_: TimeoutException) {
            future?.cancel(true)
            BoundedOutcome.TimedOut
        } catch (failure: Exception) {
            future?.cancel(true)
            BoundedOutcome.Failed(failure.javaClass.simpleName)
        } finally {
            executor.shutdownNow()
        }
    }

    fun kindOf(fileName: String): DocumentKind =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "pdf" -> DocumentKind.Pdf
            "docx" -> DocumentKind.Docx
            "xlsx" -> DocumentKind.Xlsx
            "pptx" -> DocumentKind.Pptx
            else -> DocumentKind.Unsupported
        }

    /**
     * 解析一个本地文件。[pdfProbe] 只在 PDF 分支使用，单测可注入假实现。
     * 永不抛异常：任何失败都退化成「只给元信息」的摘要。
     */
    fun parse(
        file: File,
        pdfProbe: PdfDocumentProbe? = null,
        timeoutMillis: Long = PARSE_TIMEOUT_MS,
    ): Result {
        val kind = kindOf(file.name)
        val size = runCatching { if (file.isFile) file.length() else 0L }.getOrDefault(0L)
        val metadataOnly = Result(
            kind = kind,
            fileName = file.name,
            sizeBytes = size,
            pageCount = null,
            text = "",
            truncated = true,
            timedOut = false,
        )
        if (kind == DocumentKind.Unsupported) return metadataOnly
        if (!file.isFile || size <= 0L) return metadataOnly
        if (size > MAX_SOURCE_BYTES) return metadataOnly

        val probe = pdfProbe ?: AndroidPdfRendererProbe
        return when (val outcome = runBounded(timeoutMillis) { extract(file, kind, probe) }) {
            is BoundedOutcome.Completed -> outcome.value
            BoundedOutcome.TimedOut -> metadataOnly.copy(timedOut = true)
            is BoundedOutcome.Failed -> metadataOnly
        }
    }

    private fun extract(file: File, kind: DocumentKind, probe: PdfDocumentProbe): Result = when (kind) {
        DocumentKind.Pdf -> extractPdf(file, probe)
        else -> extractOffice(file, kind)
    }

    // ── PDF ────────────────────────────────────────────────────────────────

    /** PDF 页数与兜底渲染的抽象；默认实现走 [PdfRenderer]，单测可注入假实现。 */
    internal interface PdfDocumentProbe {
        fun pageCount(file: File): Int
        fun renderFirstPages(file: File, limit: Int, maxLongEdgePx: Int): List<ByteArray>
    }

    private fun extractPdf(file: File, probe: PdfDocumentProbe): Result {
        val totalPages = runCatching { probe.pageCount(file) }.getOrNull()
        val raw = file.readBytesBounded(MAX_PDF_SCAN_BYTES)
        val scanned = PdfContentStreamText.scan(raw, MAX_OUTPUT_CHARS)
        val truncated = scanned.truncated || raw.size < file.length()
        val fallback = if (scanned.text.isBlank()) {
            runCatching {
                probe.renderFirstPages(file, MAX_PDF_FALLBACK_IMAGES, MAX_PDF_FALLBACK_LONG_EDGE_PX)
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return Result(
            kind = DocumentKind.Pdf,
            fileName = file.name,
            sizeBytes = file.length(),
            pageCount = totalPages ?: scanned.streamCount.takeIf { it > 0 },
            text = scanned.text,
            truncated = truncated,
            timedOut = false,
            fallbackImages = fallback,
        )
    }

    /** PDF 内容流文本扫描：解压 FlateDecode 流后提取 Tj / TJ / ' / " 的字符串操作数。 */
    internal object PdfContentStreamText {
        internal data class Scan(val text: String, val truncated: Boolean, val streamCount: Int)

        private const val STREAM_MARKER = "stream"
        private const val END_STREAM_MARKER = "endstream"
        private const val IMAGE_SUBTYPE = "/Image"
        private const val HEADER_LOOKBEHIND = 512

        fun scan(source: ByteArray, maxChars: Int): Scan {
            val builder = StringBuilder()
            var truncated = false
            var streams = 0
            var index = 0
            while (index < source.size && !truncated) {
                val start = indexOfAscii(source, STREAM_MARKER, index)
                if (start < 0) break
                val bodyStart = skipStreamNewline(source, start + STREAM_MARKER.length)
                val end = indexOfAscii(source, END_STREAM_MARKER, bodyStart)
                if (end < 0) break
                index = end + END_STREAM_MARKER.length
                // 对象头里标了 /Subtype /Image 的流是像素数据，不含可读文本。
                if (asciiSlice(source, (start - HEADER_LOOKBEHIND).coerceAtLeast(0), start).contains(IMAGE_SUBTYPE)) {
                    continue
                }
                val body = source.copyOfRange(bodyStart, end)
                val decoded = inflateOrNull(body) ?: body
                val extracted = extractOperators(decoded)
                if (extracted.isEmpty()) continue
                streams++
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(extracted)
                if (builder.length >= maxChars) truncated = true
            }
            val text = builder.toString().let { if (truncated) it.take(maxChars) else it }.trim()
            return Scan(text = text, truncated = truncated, streamCount = streams)
        }

        private fun extractOperators(content: ByteArray): String {
            val builder = StringBuilder()
            var index = 0
            var pendingSpace = false
            while (index < content.size) {
                when (content[index]) {
                    '('.code.toByte() -> {
                        val (value, next) = readLiteralString(content, index)
                        builder.append(value)
                        index = next
                        pendingSpace = true
                    }
                    '<'.code.toByte() -> {
                        if (index + 1 < content.size && content[index + 1] == '<'.code.toByte()) {
                            index += 2
                        } else {
                            val (value, next) = readHexString(content, index)
                            builder.append(value)
                            index = next
                            pendingSpace = true
                        }
                    }
                    'T'.code.toByte() -> {
                        when (content.getOrNull(index + 1)?.toInt()?.toChar()) {
                            'd', 'D', '*' -> { builder.append('\n'); pendingSpace = false }
                        }
                        index += 2
                    }
                    'E'.code.toByte() -> {
                        if (content.getOrNull(index + 1)?.toInt()?.toChar() == 'T') {
                            builder.append('\n')
                            pendingSpace = false
                        }
                        index += 2
                    }
                    else -> {
                        // 字符串之间的空白只作为词间隔保留一次，避免把 kerning 数组拆成碎片。
                        val byte = content[index]
                        if (pendingSpace && (byte == ' '.code.toByte() || byte == '\n'.code.toByte())) {
                            builder.append(' ')
                            pendingSpace = false
                        }
                        index++
                    }
                }
            }
            return builder.toString()
        }

        private fun readLiteralString(content: ByteArray, start: Int): Pair<String, Int> {
            val bytes = ByteArrayOutputStream()
            var index = start + 1
            var depth = 1
            while (index < content.size && depth > 0) {
                val byte = content[index]
                when {
                    byte == '\\'.code.toByte() && index + 1 < content.size -> {
                        val escaped = content[index + 1].toInt().toChar()
                        when {
                            escaped in '0'..'7' -> {
                                // 八进制转义最多三位数字。
                                var value = escaped - '0'
                                var consumed = 2
                                while (consumed <= 3 && index + consumed < content.size) {
                                    val digit = content[index + consumed].toInt().toChar()
                                    if (digit !in '0'..'7') break
                                    value = value * 8 + (digit - '0')
                                    consumed++
                                }
                                bytes.write(value and 0xFF)
                                index += consumed
                            }
                            escaped == '\n' || escaped == '\r' -> {
                                // 行续接：反斜杠后紧跟换行不产生任何字节。
                                index += 2
                            }
                            else -> {
                                when (escaped) {
                                    'n' -> bytes.write('\n'.code)
                                    'r' -> bytes.write('\r'.code)
                                    't' -> bytes.write('\t'.code)
                                    'b' -> bytes.write(0x08)
                                    'f' -> bytes.write(0x0C)
                                    else -> bytes.write(escaped.code and 0xFF)
                                }
                                index += 2
                            }
                        }
                    }
                    byte == '('.code.toByte() -> { depth++; bytes.write(byte.toInt()); index++ }
                    byte == ')'.code.toByte() -> { depth--; if (depth > 0) bytes.write(byte.toInt()); index++ }
                    else -> { bytes.write(byte.toInt()); index++ }
                }
            }
            return decodeTextString(bytes.toByteArray()) to index
        }

        /**
         * PDF 文本字符串的编码不写在内容流里：非 ASCII 文本（中日韩）按惯例用带
         * UTF-16BE BOM（FE FF）或按 ToUnicode 映射后的双字节序列编码。
         * 直接按 Latin-1 逐字节转字符会把每个字拆成两个乱码字符，因此这里识别 BOM。
         */
        private fun decodeTextString(raw: ByteArray): String = when {
            raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte() ->
                String(raw, 2, raw.size - 2, Charsets.UTF_16BE)
            raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte() ->
                String(raw, 2, raw.size - 2, Charsets.UTF_16LE)
            else -> String(raw, Charsets.ISO_8859_1)
        }

        private fun readHexString(content: ByteArray, start: Int): Pair<String, Int> {
            val bytes = ByteArrayOutputStream()
            var index = start + 1
            var high = -1
            while (index < content.size) {
                val char = content[index].toInt().toChar()
                index++
                if (char == '>') break
                val digit = Character.digit(char, 16)
                if (digit < 0) continue
                if (high < 0) {
                    high = digit
                } else {
                    bytes.write((high shl 4) or digit)
                    high = -1
                }
            }
            // 奇数个十六进制数字按 PDF 规范末位补 0。
            if (high >= 0) bytes.write(high shl 4)
            val raw = bytes.toByteArray()
            // 非 ASCII 文本（中日韩）在 PDF 里常以带 UTF-16BE BOM 的十六进制字符串出现；
            // 直接按 Latin-1 解会把每个字拆成两个乱码字符。
            val text = if (raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()) {
                String(raw, 2, raw.size - 2, Charsets.UTF_16BE)
            } else {
                String(raw, Charsets.ISO_8859_1)
            }
            return text to index
        }

        private fun inflateOrNull(body: ByteArray): ByteArray? {
            if (body.size < 2) return null
            // zlib 头：低四位是 CM=8，且 (CMF<<8|FLG) 能被 31 整除。不满足时先试裸 deflate。
            val header = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
            val looksLikeZlib = (body[0].toInt() and 0x0F) == 8 && header % 31 == 0
            for (nowrap in if (looksLikeZlib) booleanArrayOf(false, true) else booleanArrayOf(true)) {
                val inflater = Inflater(nowrap)
                try {
                    inflater.setInput(body)
                    val output = ByteArrayOutputStream(body.size.coerceAtLeast(64))
                    val buffer = ByteArray(8 * 1024)
                    while (!inflater.finished()) {
                        val produced = inflater.inflate(buffer)
                        if (produced == 0) break
                        output.write(buffer, 0, produced)
                    }
                    val bytes = output.toByteArray()
                    if (bytes.isNotEmpty()) return bytes
                } catch (_: Exception) {
                    // 换成另一种封装再试。
                } finally {
                    inflater.end()
                }
            }
            return null
        }

        private fun skipStreamNewline(source: ByteArray, from: Int): Int {
            var index = from
            if (source.getOrNull(index)?.toInt()?.toChar() == '\r') index++
            if (source.getOrNull(index)?.toInt()?.toChar() == '\n') index++
            return index.coerceAtMost(source.size)
        }

        private fun indexOfAscii(source: ByteArray, needle: String, from: Int): Int {
            val first = needle[0].code.toByte()
            var index = from.coerceAtLeast(0)
            val limit = source.size - needle.length
            while (index <= limit) {
                if (source[index] == first && matchesAscii(source, needle, index)) return index
                index++
            }
            return -1
        }

        private fun matchesAscii(source: ByteArray, needle: String, at: Int): Boolean {
            for (offset in needle.indices) {
                if (source[at + offset] != needle[offset].code.toByte()) return false
            }
            return true
        }

        private fun asciiSlice(source: ByteArray, from: Int, to: Int): String {
            if (from >= to) return ""
            return String(source, from, to - from, Charsets.ISO_8859_1)
        }
    }

    /** 系统 [PdfRenderer] 实现：页数 + 无文本时的首页兜底图。 */
    internal object AndroidPdfRendererProbe : PdfDocumentProbe {
        override fun pageCount(file: File): Int =
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { it.pageCount }

        override fun renderFirstPages(file: File, limit: Int, maxLongEdgePx: Int): List<ByteArray> =
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                val pages = minOf(limit, renderer.pageCount)
                buildList(pages) {
                    for (index in 0 until pages) {
                        renderer.openPage(index).use { page ->
                            val longest = maxOf(page.width, page.height).coerceAtLeast(1)
                            val scale = maxLongEdgePx.toDouble() / longest
                            val width = (page.width * scale).toInt().coerceIn(1, maxLongEdgePx)
                            val height = (page.height * scale).toInt().coerceIn(1, maxLongEdgePx)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            try {
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val output = ByteArrayOutputStream(64 * 1024)
                                if (bitmap.compress(Bitmap.CompressFormat.JPEG, PDF_FALLBACK_JPEG_QUALITY, output)) {
                                    add(output.toByteArray())
                                }
                            } finally {
                                if (!bitmap.isRecycled) bitmap.recycle()
                            }
                        }
                    }
                }
            }
    }

    // ── Office（zip + XML）────────────────────────────────────────────────

    private fun extractOffice(file: File, kind: DocumentKind): Result {
        var text = ""
        var truncated = false
        var units = 0
        ZipFile(file).use { zip ->
            val entryNames = zip.entries().asSequence().map(ZipEntry::getName).toList()
            val targets = when (kind) {
                DocumentKind.Docx -> listOf("word/document.xml")
                DocumentKind.Xlsx -> listOf("xl/sharedStrings.xml") +
                    entryNames.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
                        .sortedByNumericSuffix("sheet")
                DocumentKind.Pptx -> entryNames
                    .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
                    .sortedByNumericSuffix("slide")
                else -> emptyList()
            }
            units = targets.count { it != "xl/sharedStrings.xml" }
            val sharedStrings = if (kind == DocumentKind.Xlsx) {
                readEntryBounded(zip, "xl/sharedStrings.xml")?.let(::parseSharedStrings).orEmpty()
            } else {
                emptyList()
            }
            val builder = StringBuilder()
            var budget = MAX_XML_TOTAL_BYTES
            for (name in targets) {
                if (name == "xl/sharedStrings.xml") continue
                if (builder.length >= MAX_OUTPUT_CHARS || budget <= 0L) {
                    truncated = true
                    break
                }
                val bytes = readEntryBounded(zip, name) ?: continue
                budget -= bytes.size
                // 单个条目解析失败只丢这一部分：OOXML 允许个别部件带非标准 XML，
                // 让一个坏部件拖垮整份文档的摘要会直接丢掉用户能看到的全部正文。
                val part = runCatching {
                    when (kind) {
                        DocumentKind.Docx -> parseWordDocument(bytes)
                        DocumentKind.Xlsx -> parseSheet(bytes, sharedStrings)
                        DocumentKind.Pptx -> parseSlide(bytes)
                        else -> ""
                    }
                }.getOrDefault("")
                if (part.isBlank()) continue
                if (builder.isNotEmpty()) builder.append("\n\n")
                builder.append(part)
            }
            if (builder.length > MAX_OUTPUT_CHARS) {
                truncated = true
                builder.setLength(MAX_OUTPUT_CHARS)
            }
            text = builder.toString().trim()
        }
        return Result(
            kind = kind,
            fileName = file.name,
            sizeBytes = file.length(),
            pageCount = units.takeIf { it > 0 },
            text = text,
            truncated = truncated,
            timedOut = false,
        )
    }

    /** slide10 必须排在 slide2 之后；按文件名的数字后缀排序而不是字典序。 */
    private fun List<String>.sortedByNumericSuffix(token: String): List<String> =
        sortedBy { name ->
            name.substringAfterLast(token).substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE
        }

    private fun readEntryBounded(zip: ZipFile, name: String): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        if (entry.isDirectory) return null
        return zip.getInputStream(entry).use { input -> input.readBounded(MAX_XML_ENTRY_BYTES) }
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val result = mutableListOf<String>()
        var current: StringBuilder? = null
        var inText = false
        scanXml(bytes) { event ->
            when (event) {
                is XmlEvent.Start -> when (event.localName) {
                    "si" -> current = StringBuilder()
                    "t" -> inText = true
                }
                is XmlEvent.Text -> if (inText) current?.append(event.value)
                is XmlEvent.End -> when (event.localName) {
                    "t" -> inText = false
                    "si" -> { result += current?.toString().orEmpty(); current = null }
                }
            }
        }
        return result
    }

    private fun parseWordDocument(bytes: ByteArray): String {
        val builder = StringBuilder()
        var inText = false
        scanXml(bytes) { event ->
            when (event) {
                is XmlEvent.Start -> when (event.localName) {
                    "t" -> inText = true
                    "tab" -> builder.append('\t')
                    "br", "cr" -> builder.append('\n')
                }
                is XmlEvent.Text -> if (inText) builder.append(event.value)
                is XmlEvent.End -> when (event.localName) {
                    "t" -> inText = false
                    "p" -> builder.append('\n')
                }
            }
        }
        return builder.toString().trim()
    }

    private fun parseSlide(bytes: ByteArray): String {
        val builder = StringBuilder()
        var inText = false
        scanXml(bytes) { event ->
            when (event) {
                is XmlEvent.Start -> if (event.localName == "t") inText = true
                is XmlEvent.Text -> if (inText) builder.append(event.value)
                is XmlEvent.End -> when (event.localName) {
                    "t" -> inText = false
                    "p" -> builder.append('\n')
                }
            }
        }
        return builder.toString().trim()
    }

    private fun parseSheet(bytes: ByteArray, sharedStrings: List<String>): String {
        val builder = StringBuilder()
        var cellType = ""
        var inValue = false
        var inInlineText = false
        var cell = StringBuilder()
        scanXml(bytes) { event ->
            when (event) {
                is XmlEvent.Start -> when (event.localName) {
                    "c" -> {
                        cellType = event.attributes["t"].orEmpty()
                        cell = StringBuilder()
                    }
                    "v" -> inValue = true
                    "t" -> inInlineText = true
                }
                is XmlEvent.Text -> if (inValue || inInlineText) cell.append(event.value)
                is XmlEvent.End -> when (event.localName) {
                    "v" -> inValue = false
                    "t" -> inInlineText = false
                    "c" -> {
                        val raw = cell.toString().trim()
                        val resolved = if (cellType == "s") {
                            raw.toIntOrNull()?.let(sharedStrings::getOrNull).orEmpty()
                        } else {
                            raw
                        }
                        builder.append(resolved).append('\t')
                    }
                    "row" -> builder.append('\n')
                }
            }
        }
        return builder.toString().trim()
    }

    /** SAX 事件的三种形态；本地名已剥掉命名空间前缀，OOXML 全程带前缀（`w:t`、`a:t`）。 */
    private sealed interface XmlEvent {
        data class Start(val localName: String, val attributes: Map<String, String>) : XmlEvent
        data class End(val localName: String) : XmlEvent
        data class Text(val value: String) : XmlEvent
    }

    /**
     * 用 JDK 内置 SAX 扫描 XML。
     *
     * 不使用 `org.xmlpull.v1.XmlPullParserFactory`：它只有接口，JVM 单测 classpath 上没有实现
     * （`newInstance()` 直接抛异常），抽取结果会被上层 `runCatching` 静默吞成空串。
     * SAX 在 Android 与 JVM 上都可用，且关闭外部实体，避免解析不可信文档时读本地文件或打内网。
     */
    private fun scanXml(bytes: ByteArray, onEvent: (XmlEvent) -> Unit) {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val parser = factory.newSAXParser()
        parser.parse(
            InputSource(bytes.inputStream()),
            object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()
                    val map = buildMap {
                        for (index in 0 until (attributes?.length ?: 0)) {
                            val key = attributes!!.getLocalName(index).takeIf { it.isNotEmpty() }
                                ?: attributes.getQName(index).substringAfter(':')
                            put(key, attributes.getValue(index))
                        }
                    }
                    onEvent(XmlEvent.Start(name, map))
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()
                    onEvent(XmlEvent.End(name))
                }

                override fun characters(ch: CharArray?, start: Int, length: Int) {
                    if (ch != null && length > 0) onEvent(XmlEvent.Text(String(ch, start, length)))
                }
            },
        )
    }

    private fun InputStream.readBounded(maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var copied = 0L
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            copied += read
            output.write(buffer, 0, read)
            if (copied >= maxBytes) break
        }
        return output.toByteArray()
    }

    private fun File.readBytesBounded(maxBytes: Int): ByteArray {
        val length = length().coerceAtMost(maxBytes.toLong()).toInt()
        return inputStream().use { input ->
            val buffer = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(buffer, offset, length - offset)
                if (read < 0) break
                offset += read
            }
            if (offset == length) buffer else buffer.copyOf(offset)
        }
    }
}
