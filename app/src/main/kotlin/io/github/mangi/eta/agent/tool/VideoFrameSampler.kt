package io.github.mangi.eta.agent.tool

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import io.github.mangi.eta.agent.media.AgentImageCodec
import io.github.mangi.eta.agent.media.ModelImageBudget
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToLong

/**
 * 视频附件本地抽帧。
 *
 * 视频不进模型上下文当文本：模型不支持视频输入时，附件链按时间均匀抽 4–8 帧作为图片注入，
 * 并在用户消息里写明时长、分辨率与抽帧时间点。抽帧用 [MediaMetadataRetriever]，不引入新依赖。
 *
 * 硬上限的理由：
 * - [MAX_VIDEO_BYTES]：超过 256 MiB 的视频几乎都是长录屏或高码率原片，MediaMetadataRetriever
 *   在这类文件上 seek 抽帧会长时间占用解码器并触发厂商后台解码限流，用户又在等输入框恢复，
 *   因此直接拒绝并说明原因。
 * - [MAX_FRAME_LONG_EDGE_PX]：单帧长边 1280 px 时 8 帧峰值约 8×1280×720×4 ≈ 29 MB 位图，
 *   远低于常规机型堆上限；再大就可能在大屏/低内存机型上 OOM。
 * - [MIN_FRAMES]/[MAX_FRAMES]：4 帧能覆盖「开头-中段-结尾」，8 帧足以看出镜头变化；
 *   超过 8 帧对单轮问答几乎没有额外信息增量，只增加 token 与内存压力。
 * - [FRAME_TIMEOUT_MS]：单帧 seek 超时 3 秒，超时即放弃该帧而不是让整次附加挂住。
 */
internal object VideoFrameSampler {

    /** 允许抽帧的视频大小上限（256 MiB）。 */
    const val MAX_VIDEO_BYTES = 256L * 1024 * 1024

    /**
     * 走服务商原生视频上传（内联 Base64）的体积上限（20 MiB）。
     *
     * 抽帧上限 [MAX_VIDEO_BYTES] 远大于它：抽帧只读几个时间点的位图，峰值与文件大小无关；
     * 而原生上传要把整段视频读进堆、Base64 放大 4/3、再进 JSON 请求体与 OkHttp 缓冲，
     * 峰值约为文件大小的 5–6 倍。20 MiB 时峰值约 120 MB，仍在常规机型安全范围内；
     * 再大就必须退回抽帧，否则会在编码阶段 OOM。
     * 超过该上限的视频自动走抽帧兜底，不算失败。
     */
    const val MAX_NATIVE_VIDEO_BYTES = 20L * 1024 * 1024

    /** 单帧长边上限（1280 px）。 */
    const val MAX_FRAME_LONG_EDGE_PX = 1_280

    /** 单帧 seek 超时（3 秒）。 */
    const val FRAME_TIMEOUT_MS = 3_000L

    /** 抽帧数量下限与上限。 */
    const val MIN_FRAMES = 4
    const val MAX_FRAMES = 8

    /** 少于该时长的视频视为「短片」，固定抽 [MIN_FRAMES] 帧。 */
    const val SHORT_VIDEO_MILLIS = 4_000L

    /** 每 8 秒多抽一帧，直到 [MAX_FRAMES]。 */
    const val FRAMES_PER_8_SECONDS = 1

    /** 帧 JPEG 质量：抽帧本身已是缩略图，82 足够看清内容。 */
    const val FRAME_JPEG_QUALITY = 82

    /** 单帧 JPEG 字节上限（1 MiB）：超过就继续降质量，不让 8 帧把 Base64 撑爆。 */
    const val MAX_FRAME_ENCODED_BYTES = 1024 * 1024

    internal data class Metadata(
        val durationMillis: Long,
        val width: Int,
        val height: Int,
    )

    /**
     * 纯函数：按时长决定抽帧数量。
     * - 时长未知或 <= 0：抽 [MIN_FRAMES]（后续按 0 时刻重复取帧，仍然给出可用画面）。
     * - 短片（< [SHORT_VIDEO_MILLIS]）：[MIN_FRAMES]。
     * - 其余：每 8 秒 +1 帧，夹在 [[MIN_FRAMES], [MAX_FRAMES]]。
     */
    internal fun frameCountFor(durationMillis: Long): Int {
        if (durationMillis <= 0L) return MIN_FRAMES
        if (durationMillis < SHORT_VIDEO_MILLIS) return MIN_FRAMES
        // 先在 Long 上夹到上限再转 Int：超长时长（Long.MAX_VALUE/2 之类）直接 toInt() 会整数溢出，
        // 溢出值可能为 0 或负数，最终被 coerceIn 夹回 MIN_FRAMES，表现为「永远抽不到上限帧数」。
        val extra = (durationMillis / 8_000L).coerceAtMost(MAX_FRAMES.toLong()) * FRAMES_PER_8_SECONDS
        return (MIN_FRAMES + extra.toInt()).coerceIn(MIN_FRAMES, MAX_FRAMES)
    }

    /**
     * 纯函数：按帧数在 [0, durationMillis] 上均匀取时间点。
     * 取区间内部的等分点（首尾各留半个间隔），避免第 0 帧常常是黑场封面。
     * 时长为 0 时全部落在 0。
     */
    internal fun frameTimestamps(durationMillis: Long, count: Int): List<Long> {
        val frames = count.coerceAtLeast(1)
        if (durationMillis <= 0L) return List(frames) { 0L }
        val step = durationMillis.toDouble() / frames
        return List(frames) { index ->
            ((index + 0.5) * step).roundToLong().coerceIn(0L, (durationMillis - 1L).coerceAtLeast(0L))
        }
    }

    /** 纯函数：按长边上限等比缩小，抽帧分辨率与原片分辨率都从这里过。 */
    internal fun scaledSize(width: Int, height: Int, maxLongEdgePx: Int = MAX_FRAME_LONG_EDGE_PX): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return width to height
        val longest = maxOf(width, height)
        if (longest <= maxLongEdgePx) return width to height
        val scale = maxLongEdgePx.toDouble() / longest
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    /** 只读元数据，不抽帧；原生视频上传需要时长与分辨率写进请求块。 */
    fun metadataOf(file: File): Metadata {
        val retriever = runCatching { MediaMetadataRetriever() }.getOrNull() ?: return Metadata(0L, 0, 0)
        return try {
            retriever.setDataSource(file.absolutePath)
            Metadata(
                durationMillis = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_DURATION),
                width = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(),
                height = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt(),
            )
        } catch (_: RuntimeException) {
            Metadata(0L, 0, 0)
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 抽帧结果：给模型的图片 + 写进用户消息的说明文本。 */
    internal data class Sampled(
        val frames: List<AgentModelClient.ModelImage>,
        val summary: String,
    )

    internal sealed interface SampleOutcome {
        data class Success(val sampled: Sampled) : SampleOutcome
        data object TooLarge : SampleOutcome
        data object Unreadable : SampleOutcome
        data object NoFrames : SampleOutcome
    }

    /**
     * 对一个本地视频文件抽帧。[budget] 复用图片预算，避免 8 帧叠加后超出渠道限制。
     */
    fun sample(
        file: File,
        budget: ModelImageBudget = ModelImageBudget.DEFAULT,
        retrieverFactory: () -> MediaMetadataRetriever = { MediaMetadataRetriever() },
    ): SampleOutcome {
        if (!file.isFile) return SampleOutcome.Unreadable
        val size = runCatching { file.length() }.getOrDefault(0L)
        if (size <= 0L) return SampleOutcome.Unreadable
        if (size > MAX_VIDEO_BYTES) return SampleOutcome.TooLarge

        val retriever = runCatching { retrieverFactory() }.getOrNull() ?: return SampleOutcome.Unreadable
        return try {
            retriever.setDataSource(file.absolutePath)
            val metadata = Metadata(
                durationMillis = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_DURATION),
                width = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(),
                height = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt(),
            )
            val count = frameCountFor(metadata.durationMillis)
            val timestamps = frameTimestamps(metadata.durationMillis, count)
            val (targetWidth, targetHeight) = scaledSize(metadata.width, metadata.height)
            val frames = mutableListOf<AgentModelClient.ModelImage>()
            timestamps.forEach { timestamp ->
                val bitmap = runCatching {
                    retriever.getFrameAtTime(timestamp * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull() ?: return@forEach
                try {
                    val encoded = encodeFrame(bitmap, targetWidth, targetHeight) ?: return@forEach
                    frames += AgentImageCodec.fromBytes(encoded, source = "video_frame", mimeHint = "image/jpeg")
                        .copy(source = "video_frame_$timestamp")
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            if (frames.isEmpty()) return SampleOutcome.NoFrames
            SampleOutcome.Success(
                Sampled(
                    frames = frames,
                    summary = summary(file.name, size, metadata, timestamps, frames.size),
                )
            )
        } catch (_: RuntimeException) {
            SampleOutcome.Unreadable
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 对 content URI 抽帧（系统 Photo Picker 返回的授权 URI）。 */
    fun sample(
        context: Context,
        uri: Uri,
        displayName: String,
        budget: ModelImageBudget = ModelImageBudget.DEFAULT,
    ): SampleOutcome {
        val declaredSize = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull() ?: -1L
        if (declaredSize > MAX_VIDEO_BYTES) return SampleOutcome.TooLarge
        val retriever = runCatching { MediaMetadataRetriever() }.getOrNull() ?: return SampleOutcome.Unreadable
        return try {
            retriever.setDataSource(context, uri)
            val metadata = Metadata(
                durationMillis = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_DURATION),
                width = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(),
                height = retriever.longOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt(),
            )
            val count = frameCountFor(metadata.durationMillis)
            val timestamps = frameTimestamps(metadata.durationMillis, count)
            val (targetWidth, targetHeight) = scaledSize(metadata.width, metadata.height)
            val frames = mutableListOf<AgentModelClient.ModelImage>()
            timestamps.forEach { timestamp ->
                val bitmap = runCatching {
                    retriever.getFrameAtTime(timestamp * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull() ?: return@forEach
                try {
                    val encoded = encodeFrame(bitmap, targetWidth, targetHeight) ?: return@forEach
                    frames += AgentImageCodec.fromBytes(encoded, source = "video_frame", mimeHint = "image/jpeg")
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            if (frames.isEmpty()) return SampleOutcome.NoFrames
            SampleOutcome.Success(
                Sampled(
                    frames = frames,
                    summary = summary(displayName, declaredSize.coerceAtLeast(0L), metadata, timestamps, frames.size),
                )
            )
        } catch (_: RuntimeException) {
            SampleOutcome.Unreadable
        } catch (_: SecurityException) {
            SampleOutcome.Unreadable
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun summary(
        displayName: String,
        sizeBytes: Long,
        metadata: Metadata,
        timestamps: List<Long>,
        frameCount: Int,
    ): String = buildString {
        append("video=").append(displayName)
        append(" bytes=").append(sizeBytes)
        append(" duration_ms=").append(metadata.durationMillis)
        append(" resolution=").append(metadata.width).append('x').append(metadata.height)
        append(" sampled_frames=").append(frameCount)
        append(" sample_points_ms=").append(timestamps.joinToString(","))
    }

    private fun encodeFrame(bitmap: Bitmap, targetWidth: Int, targetHeight: Int): ByteArray? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val scaled = if (targetWidth > 0 && targetHeight > 0 &&
            (bitmap.width > targetWidth || bitmap.height > targetHeight)
        ) {
            Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
        } else {
            bitmap
        }
        return try {
            var quality = FRAME_JPEG_QUALITY
            var encoded: ByteArray
            do {
                val output = ByteArrayOutputStream(64 * 1024)
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)) return null
                encoded = output.toByteArray()
                quality -= 12
            } while (encoded.size > MAX_FRAME_ENCODED_BYTES && quality >= 40)
            encoded.takeIf { it.isNotEmpty() }
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    private fun MediaMetadataRetriever.longOf(key: Int): Long =
        runCatching { extractMetadata(key)?.trim()?.toLongOrNull() }.getOrNull() ?: 0L

    /** 抽帧数量与时间点同时算出的便捷入口，供单测与 UI 复用。 */
    internal fun plan(durationMillis: Long): List<Long> =
        frameTimestamps(durationMillis, frameCountFor(durationMillis))

    /** 摘要文本的行数固定为 1，便于拼进用户消息。 */
    internal fun frameBudgetHint(durationMillis: Long): String {
        val count = frameCountFor(durationMillis)
        return "frames=$count min=$MIN_FRAMES max=$MAX_FRAMES long_edge_px=$MAX_FRAME_LONG_EDGE_PX"
    }

}
