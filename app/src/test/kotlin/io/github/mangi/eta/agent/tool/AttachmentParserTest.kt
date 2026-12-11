package io.github.mangi.eta.agent.tool

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 覆盖 Office（内置 zip + XML）文本抽取、PDF 内容流扫描、超限截断与超时。
 * PDF 的 PdfRenderer 分支通过 [AttachmentParser.PdfDocumentProbe] 注入假实现，不依赖设备。
 */
class AttachmentParserTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun kindOf_recognizesSupportedExtensionsCaseInsensitively() {
        assertEquals(AttachmentParser.DocumentKind.Pdf, AttachmentParser.kindOf("报告.PDF"))
        assertEquals(AttachmentParser.DocumentKind.Docx, AttachmentParser.kindOf("a.docx"))
        assertEquals(AttachmentParser.DocumentKind.Xlsx, AttachmentParser.kindOf("a.XLSX"))
        assertEquals(AttachmentParser.DocumentKind.Pptx, AttachmentParser.kindOf("a.pptx"))
        assertEquals(AttachmentParser.DocumentKind.Unsupported, AttachmentParser.kindOf("a.txt"))
        assertEquals(AttachmentParser.DocumentKind.Unsupported, AttachmentParser.kindOf("noextension"))
    }

    @Test
    fun docx_extractsParagraphText() {
        val file = writeZip(
            "doc.docx",
            "word/document.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>第一段</w:t></w:r></w:p>
                    <w:p><w:r><w:t>第二段</w:t></w:r></w:p>
                  </w:body>
                </w:document>
            """.trimIndent().toByteArray(),
        )

        val result = AttachmentParser.parse(file)

        assertEquals(AttachmentParser.DocumentKind.Docx, result.kind)
        assertTrue(result.hasText)
        assertTrue(result.text.contains("第一段"))
        assertTrue(result.text.contains("第二段"))
        assertFalse(result.truncated)
        assertFalse(result.timedOut)
        assertEquals(1, result.pageCount)
    }

    @Test
    fun xlsx_resolvesSharedStringsAndKeepsRowOrder() {
        val file = writeZip(
            "book.xlsx",
            "xl/sharedStrings.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>姓名</t></si>
                  <si><t>金额</t></si>
                </sst>
            """.trimIndent().toByteArray(),
            "xl/worksheets/sheet1.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row><c t="s"><v>0</v></c><c t="s"><v>1</v></c></row>
                    <row><c><v>42</v></c><c t="inlineStr"><is><t>现金</t></is></c></row>
                  </sheetData>
                </worksheet>
            """.trimIndent().toByteArray(),
        )

        val result = AttachmentParser.parse(file)

        assertEquals(AttachmentParser.DocumentKind.Xlsx, result.kind)
        assertTrue(result.text.contains("姓名"))
        assertTrue(result.text.contains("金额"))
        assertTrue(result.text.contains("42"))
        assertTrue(result.text.contains("现金"))
    }

    @Test
    fun pptx_readsSlidesInNumericOrder() {
        val slide = { text: String ->
            """
                <?xml version="1.0" encoding="UTF-8"?>
                <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>$text</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
            """.trimIndent().toByteArray()
        }
        val file = writeZip(
            "deck.pptx",
            "ppt/slides/slide10.xml" to slide("第十页"),
            "ppt/slides/slide2.xml" to slide("第二页"),
            "ppt/slides/slide1.xml" to slide("第一页"),
        )

        val result = AttachmentParser.parse(file)

        assertEquals(AttachmentParser.DocumentKind.Pptx, result.kind)
        assertEquals(3, result.pageCount)
        val first = result.text.indexOf("第一页")
        val second = result.text.indexOf("第二页")
        val tenth = result.text.indexOf("第十页")
        assertTrue(first in 0 until second)
        assertTrue(second in 0 until tenth)
    }

    @Test
    fun unsupportedAndOversizedFilesOnlyReturnMetadata() {
        val unsupported = temporaryFolder.newFile("notes.txt").apply { writeText("普通文本") }
        assertEquals(AttachmentParser.DocumentKind.Unsupported, AttachmentParser.parse(unsupported).kind)
        assertFalse(AttachmentParser.parse(unsupported).hasText)

        val missing = File(temporaryFolder.root, "missing.pdf")
        val missingResult = AttachmentParser.parse(missing)
        assertTrue(missingResult.truncated)
        assertFalse(missingResult.hasText)
    }

    @Test
    fun oversizedSourceSkipsExtraction() {
        val file = temporaryFolder.newFile("huge.docx")
        // 稀疏文件：只改长度不写内容，验证上限判定发生在读取之前。
        java.io.RandomAccessFile(file, "rw").use { it.setLength(AttachmentParser.MAX_SOURCE_BYTES + 1) }

        val result = AttachmentParser.parse(file)

        assertEquals(AttachmentParser.DocumentKind.Docx, result.kind)
        assertFalse(result.hasText)
        assertTrue(result.truncated)
    }

    @Test
    fun pdf_extractsFlateCompressedTextOperators() {
        // PDF 内容流里的非 ASCII 文本按惯例用带 BOM 的 UTF-16BE；直接写 ISO-8859-1 字节会被解码成乱码。
        // 字符串必须整体落在 (...) 里：把裸字节放在括号外不是合法 PDF 语法，扫描器不会把它当文本。
        val ascii = "BT /F1 12 Tf (Hello PDF) Tj 0 -14 Td (".toByteArray(Charsets.ISO_8859_1)
        val cjk = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "第二行".toByteArray(Charsets.UTF_16BE)
        val tail = ") Tj ET".toByteArray(Charsets.ISO_8859_1)
        val file = temporaryFolder.newFile("doc.pdf").apply {
            writeBytes(minimalPdf(compress(ascii + cjk + tail)))
        }
        val probe = FakePdfProbe(pageCount = 1)

        val result = AttachmentParser.parse(file, probe)

        assertEquals(AttachmentParser.DocumentKind.Pdf, result.kind)
        assertTrue(result.text.contains("Hello PDF"))
        assertTrue(result.text.contains("第二行"))
        assertEquals(1, result.pageCount)
        assertFalse(result.truncated)
        assertTrue(probe.renderCalls == 0)
    }

    @Test
    fun pdf_withoutTextFallsBackToRenderedPages() {
        val file = temporaryFolder.newFile("scan.pdf").apply {
            writeBytes(minimalPdf(compress("q 1 0 0 1 0 0 cm Q".toByteArray())))
        }
        val probe = FakePdfProbe(pageCount = 3, pages = listOf(byteArrayOf(1, 2, 3)))

        val result = AttachmentParser.parse(file, probe)

        assertFalse(result.hasText)
        assertEquals(1, result.fallbackImages.size)
        assertEquals(3, result.pageCount)
        assertTrue(probe.renderCalls > 0)
    }

    @Test
    fun pdf_truncatesWhenTextExceedsOutputCap() {
        // 词数要足以真正撑过 MAX_OUTPUT_CHARS（24000）：600 个短词只有约 4000 字符，达不到上限。
        val wordCount = AttachmentParser.MAX_OUTPUT_CHARS / 4
        val repeated = (1..wordCount).joinToString(" ") { "word$it" }
        val file = temporaryFolder.newFile("long.pdf").apply {
            writeBytes(minimalPdf(compress("BT ($repeated) Tj ET".toByteArray(Charsets.ISO_8859_1))))
        }

        val result = AttachmentParser.parse(file, FakePdfProbe(pageCount = 1))

        assertTrue(result.truncated)
        assertTrue(result.text.length <= AttachmentParser.MAX_OUTPUT_CHARS)
    }

    @Test
    fun parse_timesOutAndFallsBackToMetadata() {
        val file = temporaryFolder.newFile("slow.pdf").apply { writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46)) }
        val probe = object : AttachmentParser.PdfDocumentProbe {
            override fun pageCount(file: File): Int {
                Thread.sleep(5_000L)
                return 1
            }

            override fun renderFirstPages(file: File, limit: Int, maxLongEdgePx: Int) = emptyList<ByteArray>()
        }

        val result = AttachmentParser.parse(file, probe, timeoutMillis = 150L)

        assertTrue(result.timedOut)
        assertFalse(result.hasText)
        assertTrue(result.truncated)
    }

    @Test
    fun digest_reportsKindPagesAndTruncation() {
        val result = AttachmentParser.Result(
            kind = AttachmentParser.DocumentKind.Pdf,
            fileName = "报告.pdf",
            sizeBytes = 2_048,
            pageCount = 12,
            text = "正文",
            truncated = true,
            timedOut = false,
        )

        val digest = result.digest()

        assertTrue(digest.contains("报告.pdf"))
        assertTrue(digest.contains("kind=pdf"))
        assertTrue(digest.contains("pages=12"))
        assertTrue(digest.contains("truncated=true"))
        assertTrue(digest.contains("正文"))
    }

    @Test
    fun digest_withoutTextTellsModelToReadTheOriginalFile() {
        val digest = AttachmentParser.Result(
            kind = AttachmentParser.DocumentKind.Pdf,
            fileName = "scan.pdf",
            sizeBytes = 1_024,
            pageCount = null,
            text = "",
            truncated = false,
            timedOut = false,
        ).digest()

        assertTrue(digest.contains("read_file"))
    }

    @Test
    fun runBounded_completesFastWorkAndTimesOutSlowWork() {
        assertEquals(
            AttachmentParser.BoundedOutcome.Completed("ok"),
            AttachmentParser.runBounded(1_000L) { "ok" },
        )
        val timedOut = AttachmentParser.runBounded(100L) {
            Thread.sleep(3_000L)
            "never"
        }
        assertTrue(timedOut is AttachmentParser.BoundedOutcome.TimedOut)
    }

    @Test
    fun digestStore_joinsDigestsInReferenceOrder() {
        AttachmentDigestStore.clear()
        AttachmentDigestStore.put("/a.pdf", "A")
        AttachmentDigestStore.put("/b.docx", "B")

        assertEquals("A\n\nB", AttachmentDigestStore.digestFor(listOf("/a.pdf", "/b.docx")))
        assertEquals("", AttachmentDigestStore.digestFor(listOf("/missing")))
        AttachmentDigestStore.clear()
    }

    private class FakePdfProbe(
        private val pageCount: Int,
        private val pages: List<ByteArray> = emptyList(),
    ) : AttachmentParser.PdfDocumentProbe {
        var renderCalls = 0
            private set

        override fun pageCount(file: File): Int = pageCount

        override fun renderFirstPages(file: File, limit: Int, maxLongEdgePx: Int): List<ByteArray> {
            renderCalls++
            return pages.take(limit)
        }
    }

    private fun writeZip(name: String, vararg entries: Pair<String, ByteArray>): File {
        val file = temporaryFolder.newFile(name)
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (entryName, bytes) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    /** 生成一个只含一条 FlateDecode 内容流的最小 PDF。 */
    private fun minimalPdf(contentStream: ByteArray): ByteArray {
        val header = "%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1)
        val objects = buildString {
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj\n")
            append("4 0 obj\n<< /Length ${contentStream.size} /Filter /FlateDecode >>\nstream\n")
        }.toByteArray(Charsets.ISO_8859_1)
        val tail = "\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"
            .toByteArray(Charsets.ISO_8859_1)
        return ByteArrayOutputStream().apply {
            write(header)
            write(objects)
            write(contentStream)
            write(tail)
        }.toByteArray()
    }

    private fun compress(raw: ByteArray): ByteArray {
        val deflater = java.util.zip.Deflater()
        return try {
            deflater.setInput(raw)
            deflater.finish()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4 * 1024)
            while (!deflater.finished()) {
                output.write(buffer, 0, deflater.deflate(buffer))
            }
            output.toByteArray()
        } finally {
            deflater.end()
        }
    }
}
