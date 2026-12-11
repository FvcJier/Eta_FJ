package io.github.mangi.eta.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只测抽帧的纯函数部分：数量与时间点计算、分辨率收敛、摘要预算提示。
 * 真正的 MediaMetadataRetriever 抽帧依赖设备解码器，不进单测。
 */
class VideoFrameSamplerTest {

    @Test
    fun frameCount_clampsBetweenMinAndMax() {
        assertEquals(VideoFrameSampler.MIN_FRAMES, VideoFrameSampler.frameCountFor(0L))
        assertEquals(VideoFrameSampler.MIN_FRAMES, VideoFrameSampler.frameCountFor(-1L))
        assertEquals(VideoFrameSampler.MIN_FRAMES, VideoFrameSampler.frameCountFor(1_000L))
        assertEquals(VideoFrameSampler.MIN_FRAMES, VideoFrameSampler.frameCountFor(3_999L))
        assertEquals(VideoFrameSampler.MAX_FRAMES, VideoFrameSampler.frameCountFor(10 * 60_000L))
        assertEquals(VideoFrameSampler.MAX_FRAMES, VideoFrameSampler.frameCountFor(Long.MAX_VALUE / 2))
    }

    @Test
    fun frameCount_growsWithDurationUntilCap() {
        val short = VideoFrameSampler.frameCountFor(VideoFrameSampler.SHORT_VIDEO_MILLIS)
        val longer = VideoFrameSampler.frameCountFor(VideoFrameSampler.SHORT_VIDEO_MILLIS + 16_000L)
        assertTrue(longer > short)
        assertTrue(longer <= VideoFrameSampler.MAX_FRAMES)
    }

    @Test
    fun timestamps_areEvenlySpacedInsideTheDuration() {
        val duration = 60_000L
        val count = VideoFrameSampler.frameCountFor(duration)
        val timestamps = VideoFrameSampler.frameTimestamps(duration, count)

        assertEquals(count, timestamps.size)
        assertTrue(timestamps.all { it in 0L until duration })
        assertEquals(timestamps.sorted(), timestamps)
        // 等分点：相邻间隔与 duration/count 一致（允许取整误差 1ms）。
        val step = duration / count
        timestamps.zipWithNext().forEach { (first, second) ->
            assertTrue(Math.abs((second - first) - step) <= 1L)
        }
    }

    @Test
    fun timestamps_avoidTheVeryFirstAndVeryLastFrame() {
        val duration = 10_000L
        val timestamps = VideoFrameSampler.frameTimestamps(duration, 4)

        assertTrue(timestamps.first() > 0L)
        assertTrue(timestamps.last() < duration)
    }

    @Test
    fun timestamps_collapseToZeroWhenDurationUnknown() {
        assertEquals(listOf(0L, 0L, 0L, 0L), VideoFrameSampler.frameTimestamps(0L, 4))
    }

    @Test
    fun scaledSize_keepsSmallFramesAndConvergesLargeOnes() {
        assertEquals(640 to 360, VideoFrameSampler.scaledSize(640, 360))
        val (width, height) = VideoFrameSampler.scaledSize(3_840, 2_160)
        assertEquals(VideoFrameSampler.MAX_FRAME_LONG_EDGE_PX, width)
        assertEquals(720, height)
        assertTrue(height < 2_160)
    }

    @Test
    fun scaledSize_neverReturnsZeroForDegenerateInput() {
        assertEquals(0 to 0, VideoFrameSampler.scaledSize(0, 0))
        val (width, height) = VideoFrameSampler.scaledSize(4_096, 1)
        assertTrue(width >= 1)
        assertTrue(height >= 1)
    }

    @Test
    fun plan_matchesFrameCountAndTimestamps() {
        val duration = 45_000L
        assertEquals(
            VideoFrameSampler.frameTimestamps(duration, VideoFrameSampler.frameCountFor(duration)),
            VideoFrameSampler.plan(duration),
        )
    }

    @Test
    fun frameBudgetHint_reportsConfiguredCaps() {
        val hint = VideoFrameSampler.frameBudgetHint(60_000L)
        assertTrue(hint.contains("min=${VideoFrameSampler.MIN_FRAMES}"))
        assertTrue(hint.contains("max=${VideoFrameSampler.MAX_FRAMES}"))
        assertTrue(hint.contains("long_edge_px=${VideoFrameSampler.MAX_FRAME_LONG_EDGE_PX}"))
    }

    @Test
    fun nativeUploadCapStaysFarBelowSamplingCap() {
        // 原生上传要把整段视频读进堆并 Base64 放大 4/3，峰值与文件大小成正比；
        // 抽帧峰值与文件大小无关。因此内联上限必须显著低于抽帧上限，否则大视频会在编码阶段 OOM。
        assertTrue(VideoFrameSampler.MAX_NATIVE_VIDEO_BYTES > 0L)
        assertTrue(VideoFrameSampler.MAX_NATIVE_VIDEO_BYTES <= VideoFrameSampler.MAX_VIDEO_BYTES / 4)
    }
}
