package io.github.mangi.eta.agent.voice.wake

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeEnergyGateTest {

    private val config = WakeEnergyGate.Config()

    /** 生成 [millis] 毫秒的正弦 PCM；amplitude 为 0 表示静音。 */
    private fun tone(millis: Int, amplitude: Int = 4_000): ByteArray {
        val samples = millis * config.sampleRate / 1000
        val bytes = ByteArray(samples * 2)
        for (index in 0 until samples) {
            val value = if (amplitude == 0) {
                0
            } else {
                (amplitude * sin(2.0 * PI * 440.0 * index / config.sampleRate)).toInt()
            }
            bytes[index * 2] = (value and 0xff).toByte()
            bytes[index * 2 + 1] = ((value shr 8) and 0xff).toByte()
        }
        return bytes
    }

    private fun silence(millis: Int) = tone(millis, amplitude = 0)

    private fun concatenate(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (part in parts) {
            part.copyInto(out, offset)
            offset += part.size
        }
        return out
    }

    @Test
    fun `rms of silence is zero and loud tone exceeds the threshold`() {
        assertEquals(0.0, pcmRms(silence(100)), 0.0)
        assertTrue(pcmRms(tone(100)) > config.rmsThreshold)
        // 很小的信号在门限以下。
        assertTrue(pcmRms(tone(100, amplitude = 100)) < config.rmsThreshold)
    }

    @Test
    fun `rms handles odd byte counts and empty frames`() {
        assertEquals(0.0, pcmRms(ByteArray(0)), 0.0)
        assertEquals(0.0, pcmRms(byteArrayOf(1)), 0.0)
        assertEquals(pcmRms(byteArrayOf(0, 1)), pcmRms(byteArrayOf(0, 1, 9)), 0.0)
    }

    @Test
    fun `single speech burst surrounded by silence is one segment`() {
        val segments = WakeEnergyGate(config).segment(
            concatenate(silence(500), tone(1_000), silence(1_000)),
        )
        assertEquals(1, segments.size)
        val segment = segments.single()
        // 前导保留 preRollMs，尾部保留 tailKeepMs，按字节精确裁剪。
        val expectedBytes = config.bytesForMs(config.preRollMs + 1_000 + config.tailKeepMs)
        assertEquals(expectedBytes, segment.pcm.size)
        assertEquals((expectedBytes * 1000L / (config.sampleRate * 2L)).toInt(), segment.durationMs)
    }

    @Test
    fun `two bursts separated by long silence become two segments`() {
        val segments = WakeEnergyGate(config).segment(
            concatenate(
                silence(300), tone(700), silence(1_200),
                tone(600), silence(1_000),
            ),
        )
        assertEquals(2, segments.size)
        assertTrue(segments[0].pcm.size < segments[1].pcm.size + config.bytesForMs(200))
    }

    @Test
    fun `pause shorter than trailing silence keeps a single segment`() {
        val segments = WakeEnergyGate(config).segment(
            concatenate(silence(200), tone(500), silence(200), tone(500), silence(1_000)),
        )
        assertEquals(1, segments.size)
    }

    @Test
    fun `short noise is dropped`() {
        val segments = WakeEnergyGate(config).segment(
            concatenate(silence(300), tone(80), silence(1_000)),
        )
        assertTrue(segments.isEmpty())
    }

    @Test
    fun `pure silence produces nothing`() {
        assertTrue(WakeEnergyGate(config).segment(silence(3_000)).isEmpty())
    }

    @Test
    fun `speech longer than the cap is force settled`() {
        val gate = WakeEnergyGate(config)
        val frames = (0 until 80).map { tone(100) }
        val segments = frames.flatMap(gate::feed)
        assertTrue(segments.isNotEmpty())
        // 强制结算后候选段不会超过上限太多（最后一块可能刚好越界）。
        assertTrue(segments.all { it.pcm.size <= config.bytesForMs(config.maxSpeechMs) + config.bytesForMs(100) })
    }

    @Test
    fun `gate reports speaking state and idle duration`() {
        val gate = WakeEnergyGate(config)
        assertFalse(gate.speaking)
        gate.feed(silence(400))
        assertFalse(gate.speaking)
        assertTrue(gate.idleMs >= 300)

        gate.feed(tone(200))
        assertTrue(gate.speaking)
        // 语音期间 idle 归零。
        assertEquals(0, gate.idleMs)

        gate.reset()
        assertFalse(gate.speaking)
        assertEquals(0, gate.idleMs)
    }

    @Test
    fun `flush settles an unfinished segment`() {
        val gate = WakeEnergyGate(config)
        gate.feed(tone(600))
        assertTrue(gate.speaking)
        val flushed = gate.flush()
        assertEquals(1, flushed.size)
        assertFalse(gate.speaking)
        // flush 之后再 flush 不产生重复段。
        assertTrue(gate.flush().isEmpty())
    }

    @Test
    fun `trailing silence is trimmed to the tail keep window`() {
        val gate = WakeEnergyGate(config)
        val segments = gate.segment(concatenate(tone(800), silence(2_000)))
        val segment = segments.single()
        assertTrue(
            "segment should not carry the whole trailing silence: ${segment.pcm.size}",
            segment.pcm.size <= config.bytesForMs(config.preRollMs + 800 + config.tailKeepMs) + 2,
        )
    }

    @Test
    fun `odd sized frames are tolerated`() {
        val gate = WakeEnergyGate(config)
        val odd = tone(100) + byteArrayOf(0)
        assertTrue(gate.feed(odd).isEmpty())
        gate.feed(tone(200))
        gate.feed(silence(1_000))
        assertEquals(1, gate.segment(concatenate(tone(500), silence(1_000))).size)
    }

    @Test
    fun `invalid configuration is rejected`() {
        assertThrowsIllegalArgument { WakeEnergyGate.Config(sampleRate = 0) }
        assertThrowsIllegalArgument { WakeEnergyGate.Config(rmsThreshold = 0.0) }
        assertThrowsIllegalArgument { WakeEnergyGate.Config(minSpeechMs = 5_000, maxSpeechMs = 1_000) }
        assertThrowsIllegalArgument { WakeEnergyGate.Config(trailingSilenceMs = -1) }
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // 期望结果。
        }
    }

    @Test
    fun `pcm frames keep every byte and stay sample aligned`() {
        val pcm = ByteArray(7_777)
        val frames = pcmFrames(pcm, chunkBytes = 3_200)
        assertEquals(7_777, frames.sumOf { it.size })
        assertTrue(frames.all { it.size % 2 == 0 || it === frames.last() })
        assertTrue(pcmFrames(ByteArray(0)).isEmpty())
    }
}
