package io.github.mangi.eta.agent.voice.wake

import kotlin.math.sqrt

/** 16 位小端单声道 PCM 的均方根；[length] 不足一整个采样时按整采样截断。 */
internal fun pcmRms(frame: ByteArray, length: Int = frame.size): Double {
    val samples = length.coerceIn(0, frame.size) / 2
    if (samples <= 0) return 0.0
    var sum = 0.0
    for (index in 0 until samples) {
        val low = frame[index * 2].toInt() and 255
        val high = frame[index * 2 + 1].toInt()
        val sample = ((high shl 8) or low).toShort().toDouble()
        sum += sample * sample
    }
    return sqrt(sum / samples)
}

/**
 * 把一段 PCM 切成识别通道吃得下的帧；默认 100 ms 一帧（16 kHz 单声道 16 位）。
 * 最后一帧允许是奇数长度，其余帧保持采样对齐。纯函数，不依赖 Android。
 */
internal fun pcmFrames(pcm: ByteArray, chunkBytes: Int = 3_200): List<ByteArray> {
    if (pcm.isEmpty()) return emptyList()
    val step = (chunkBytes.coerceAtLeast(2) / 2) * 2
    val frames = mutableListOf<ByteArray>()
    var offset = 0
    while (offset < pcm.size) {
        val end = minOf(pcm.size, offset + step)
        frames += pcm.copyOfRange(offset, end)
        offset = end
    }
    return frames
}

/**
 * 能量门限切分：把连续的 16 kHz 单声道 PCM 切成一段段“有人说话”的语音段。
 *
 * 纯 Kotlin 实现，不依赖 Android，可直接进纯 JVM 单测。检测器每次把 AudioRecord
 * 读到的一帧喂进 [feed]，门限把响帧之前的一小段前导（[Config.preRollMs]）一起收进
 * 候选段，避免把词头辅音切掉；尾静音超过 [Config.trailingSilenceMs] 或候选段超过
 * [Config.maxSpeechMs] 时结算。结算时只保留到最后一次“响帧”之后 [Config.tailKeepMs]，
 * 既给服务端 VAD 留一点余量，又不把整段静音上传。
 *
 * 短于 [Config.minSpeechMs] 的候选段（敲击、按键、关门声）直接丢弃，不进识别。
 */
internal class WakeEnergyGate(val config: Config = Config()) {

    data class Config(
        val sampleRate: Int = 16_000,
        /** 帧均方根高于此值算“有人在说话”。 */
        val rmsThreshold: Double = 700.0,
        /** 有效语音段最短时长，短于此视为噪声。 */
        val minSpeechMs: Int = 200,
        /** 单段最长时长，超过强制结算，避免长环境噪声一直占着识别通道。 */
        val maxSpeechMs: Int = 5_000,
        /** 尾部静音达到此时长即认为一句话说完。 */
        val trailingSilenceMs: Int = 600,
        /** 语音开始前保留的静音时长，避免切掉词头。 */
        val preRollMs: Int = 250,
        /** 结算时在最后一次响帧之后保留的静音时长。 */
        val tailKeepMs: Int = 120,
    ) {
        init {
            require(sampleRate > 0) { "sampleRate 必须为正" }
            require(rmsThreshold > 0) { "rmsThreshold 必须为正" }
            require(minSpeechMs >= 0 && maxSpeechMs > minSpeechMs) { "语音段时长区间无效" }
            require(trailingSilenceMs >= 0 && preRollMs >= 0 && tailKeepMs >= 0) { "静音时长不能为负" }
        }

        internal fun bytesForMs(millis: Int): Int =
            (sampleRate.toLong() * 2L * millis.coerceAtLeast(0) / 1000L).toInt()
    }

    /** 结算出来的一段语音。[pcm] 为 16 位小端单声道 PCM。 */
    class Segment(val pcm: ByteArray, val durationMs: Int)

    private val preRoll = ArrayDeque<ByteArray>()
    private val candidate = ArrayDeque<ByteArray>()
    private var preRollBytes = 0
    private var candidateBytes = 0
    private var candidatePreRollBytes = 0
    private var lastVoiceBytes = 0
    private var silenceBytes = 0

    /** 当前是否处于“有人在说话”的候选段中。 */
    var speaking: Boolean = false
        private set

    /** 距上一次响帧已经过了多少毫秒；用于让服务在长静音时降低读取频率。 */
    val idleMs: Int get() = bytesToMs(silenceBytes)

    fun reset() {
        preRoll.clear()
        candidate.clear()
        preRollBytes = 0
        candidateBytes = 0
        candidatePreRollBytes = 0
        lastVoiceBytes = 0
        silenceBytes = 0
        speaking = false
    }

    /** 喂入一帧 PCM，返回本次结算出的语音段（通常 0 个，偶尔 1 个）。 */
    fun feed(frame: ByteArray): List<Segment> {
        val usable = frame.size - frame.size % 2
        if (usable <= 0) return emptyList()
        val bytes = if (usable == frame.size) frame else frame.copyOf(usable)
        val loud = pcmRms(bytes) >= config.rmsThreshold

        if (!speaking) {
            if (!loud) {
                silenceBytes += bytes.size
                pushPreRoll(bytes)
                return emptyList()
            }
            speaking = true
            candidate.clear()
            candidateBytes = 0
            candidatePreRollBytes = 0
            while (preRoll.isNotEmpty()) {
                val head = preRoll.removeFirst()
                candidate.addLast(head)
                candidateBytes += head.size
                candidatePreRollBytes += head.size
            }
            preRollBytes = 0
            silenceBytes = 0
            lastVoiceBytes = candidateBytes
        }

        candidate.addLast(bytes)
        candidateBytes += bytes.size
        if (loud) {
            lastVoiceBytes = candidateBytes
            silenceBytes = 0
        } else {
            silenceBytes += bytes.size
        }

        if (candidateBytes - lastVoiceBytes >= config.bytesForMs(config.trailingSilenceMs)) return settle()
        if (candidateBytes >= config.bytesForMs(config.maxSpeechMs)) return settle()
        return emptyList()
    }

    /** 采集被打断（停止、退避）时结算仍在进行的候选段。 */
    fun flush(): List<Segment> = if (speaking) settle() else emptyList()

    /** 一次性切分整段 PCM，供单测与离线回放使用。 */
    fun segment(pcm: ByteArray): List<Segment> {
        reset()
        val segments = mutableListOf<Segment>()
        val step = config.bytesForMs(100).coerceAtLeast(2)
        var offset = 0
        while (offset < pcm.size) {
            val end = minOf(pcm.size, offset + step)
            segments += feed(pcm.copyOfRange(offset, end))
            offset = end
        }
        segments += flush()
        return segments
    }

    /** 前导缓冲只保留最近 [Config.preRollMs]，按字节裁剪到恰好等于上限。 */
    private fun pushPreRoll(bytes: ByteArray) {
        val cap = config.bytesForMs(config.preRollMs)
        if (cap <= 0) {
            preRoll.clear()
            preRollBytes = 0
            return
        }
        val trimmed = if (bytes.size > cap) bytes.copyOfRange(bytes.size - cap, bytes.size) else bytes
        preRoll.addLast(trimmed)
        preRollBytes += trimmed.size
        while (preRollBytes > cap) {
            val excess = preRollBytes - cap
            val head = preRoll.removeFirst()
            if (head.size <= excess) {
                preRollBytes -= head.size
            } else {
                preRoll.addFirst(head.copyOfRange(excess, head.size))
                preRollBytes = cap
            }
        }
    }

    private fun settle(): List<Segment> {
        val voiceBytes = lastVoiceBytes
        val keepBytes = voiceBytes + minOf(
            candidateBytes - voiceBytes,
            config.bytesForMs(config.tailKeepMs),
        )
        val pcm = ByteArray(keepBytes.coerceAtLeast(0))
        var copied = 0
        for (chunk in candidate) {
            if (copied >= keepBytes) break
            val take = minOf(chunk.size, keepBytes - copied)
            chunk.copyInto(pcm, copied, 0, take)
            copied += take
        }
        // 有效语音时长不含前导静音；前导本身可能小于配置值（刚静下来就开口）。
        val speechBytes = voiceBytes - candidatePreRollBytes
        val segments = if (speechBytes >= config.bytesForMs(config.minSpeechMs) && pcm.isNotEmpty()) {
            listOf(Segment(pcm, bytesToMs(keepBytes)))
        } else {
            emptyList()
        }
        reset()
        return segments
    }

    private fun bytesToMs(bytes: Int): Int =
        (bytes.toLong() * 1000L / (config.sampleRate.toLong() * 2L)).toInt()
}
