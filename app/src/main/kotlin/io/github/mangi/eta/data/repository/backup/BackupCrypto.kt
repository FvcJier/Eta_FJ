package io.github.mangi.eta.data.repository.backup

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 备份加密层：口令派生 AES-GCM。
 *
 * 不用 AndroidKeyStore——Keystore 密钥不可导出，备份就只能在同一台设备上恢复。
 * 这里用 PBKDF2WithHmacSHA256 从口令派生 256 位密钥，备份因此可以跨设备恢复。
 *
 * 文件格式（全部大端）：
 * ```
 * 偏移  长度  内容
 * 0     8     魔数 "ETAFJBK1"
 * 8     4     格式版本（当前 1）
 * 12    16    PBKDF2 盐
 * 28    12    GCM IV
 * 40    8     口令校验值 = SHA-256(派生密钥 ‖ 域分隔符) 前 8 字节
 * 48    …     AES-GCM 密文（含 128 位认证标签）
 * ```
 * 整个 48 字节头同时作为 GCM 的附加认证数据（AAD），头被篡改时标签校验必然失败。
 *
 * 口令校验值只用来把「口令错误」和「文件损坏」区分开：它不泄漏派生密钥（SHA-256 原像抗性），
 * 攻击者本来就能用盐加密文离线猜口令，这个值不降低任何强度。
 *
 * 密钥与口令只在内存里：口令转成 CharArray 用完即清，派生密钥不做缓存、不写盘、不进日志。
 */
internal object BackupCrypto {
    /** 加密备份的魔数；明文 JSON 备份不会以它开头。 */
    val MAGIC: ByteArray = "ETAFJBK1".toByteArray(Charsets.US_ASCII)

    const val VERSION = 1
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val GCM_TAG_BITS = 128
    const val KEY_BITS = 256
    const val PBKDF2_ITERATIONS = 210_000
    const val CHECK_BYTES = 8

    /** 魔数 + 版本 + 盐 + IV + 口令校验值。 */
    const val HEADER_BYTES = 8 + 4 + SALT_BYTES + IV_BYTES + CHECK_BYTES

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_ALGORITHM = "AES"
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val DIGEST_ALGORITHM = "SHA-256"
    private const val CHECK_DOMAIN = "eta-backup-passphrase-check-v1"
    private const val STREAM_CHUNK_BYTES = 64 * 1024

    private val random = SecureRandom()

    /** UI 需要区分的失败原因；message 只是兜底文案，判断一律用 code。 */
    enum class ErrorCode {
        /** 备份已加密但没有给出口令。 */
        PassphraseRequired,

        /** 口令不对（口令校验值不匹配）。 */
        WrongPassphrase,

        /** 头完整且口令正确，但密文无法通过 GCM 认证，或文件被截断。 */
        Corrupted,

        /** 魔数对但格式版本不认识。 */
        UnsupportedVersion,
    }

    class BackupCryptoException(
        val code: ErrorCode,
        message: String,
        cause: Throwable? = null,
    ) : IllegalArgumentException(message, cause)

    /**
     * 只读前 8 字节（不足则返回已读部分），供调用方判断格式。
     *
     * 流支持 mark/reset 时原地回退，**不消费**调用方的流；不支持时（socket 等）会消费掉这 8 字节，
     * 所以探测未知流请单独开一条流，探测完就关，不要指望原流还能继续读。
     */
    fun peekHead(input: InputStream): ByteArray {
        val head = ByteArray(MAGIC.size)
        if (!input.markSupported()) {
            val read = readFully(input, head)
            return if (read == MAGIC.size) head else head.copyOf(maxOf(read, 0))
        }
        input.mark(MAGIC.size)
        val read = readFully(input, head)
        input.reset()
        return if (read == MAGIC.size) head else head.copyOf(maxOf(read, 0))
    }

    fun isEncrypted(head: ByteArray): Boolean =
        head.size >= MAGIC.size && head.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    /** 包一层输出流：首次写入时才落头部，[finish] 写认证标签；[abort] 保证不写尾部。 */
    fun encryptingStream(target: OutputStream, passphrase: String): EncryptingOutputStream {
        require(passphrase.isNotEmpty()) { "Encrypted backups require a non-empty passphrase" }
        return EncryptingOutputStream(target, passphrase)
    }

    /**
     * 按输入是否加密决定怎么读：
     * - 明文：原样返回，口令被忽略（v4.0.1 的备份必须继续能导入）。
     * - 加密且有口令：返回解密流。
     * - 加密但没口令：抛 [ErrorCode.PassphraseRequired]。
     *
     * 探测只读前 8 字节并全部吐回去；返回的流不关闭调用方的底层流。
     */
    fun openForImport(input: InputStream, passphrase: String?): InputStream {
        val pushback = PeekableInputStream(input, MAGIC.size)
        val head = ByteArray(MAGIC.size)
        val read = readFully(pushback, head)
        // 无论读到多少都吐回去：短文件也要让下游看到完整内容。
        if (read > 0) pushback.unread(head, 0, read)
        if (read != MAGIC.size || !head.contentEquals(MAGIC)) return pushback
        val secret = passphrase?.takeIf { it.isNotEmpty() } ?: throw BackupCryptoException(
            ErrorCode.PassphraseRequired,
            AppStrings.get(R.string.backup_err_passphrase_required, "该备份已加密，请输入口令"),
        )
        return DecryptingInputStream(pushback, secret)
    }

    /** 只为格式探测加的吐回缓冲；关闭时不关闭调用方的底层流。 */
    private class PeekableInputStream(
        source: InputStream,
        size: Int,
    ) : java.io.PushbackInputStream(source, size) {
        override fun close() = Unit
    }

    class EncryptingOutputStream(
        private val target: OutputStream,
        passphrase: String,
    ) : OutputStream() {
        private val cipher: Cipher
        private val header: ByteArray
        private var headerWritten = false
        private var closed = false

        init {
            val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
            val iv = ByteArray(IV_BYTES).also(random::nextBytes)
            val keyBytes = deriveKey(passphrase.toCharArray(), salt)
            val check = passphraseCheck(keyBytes)
            header = buildHeader(salt, iv, check)
            cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, KEY_ALGORITHM), GCMParameterSpec(GCM_TAG_BITS, iv))
                updateAAD(header)
            }
            keyBytes.fill(0)
        }

        override fun write(value: Int) {
            write(byteArrayOf(value.toByte()), 0, 1)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            check(!closed) { "Encrypted backup stream already finished" }
            ensureHeader()
            val chunk = cipher.update(buffer, offset, length) ?: return
            target.write(chunk)
        }

        override fun flush() {
            target.flush()
        }

        /** 写认证标签并刷出；之后不能再写。 */
        fun finish() {
            if (closed) return
            ensureHeader()
            closed = true
            target.write(cipher.doFinal())
            target.flush()
        }

        /** 失败路径：什么都不写，调用方看到的就是一份不完整的输出。 */
        fun abort() {
            closed = true
        }

        /** 不关闭调用方的流，只把本层标记为结束。 */
        override fun close() = abort()

        private fun ensureHeader() {
            if (headerWritten) return
            headerWritten = true
            target.write(header)
        }
    }

    private class DecryptingInputStream(
        private val source: InputStream,
        passphrase: String,
    ) : InputStream() {
        private val cipher: Cipher
        private var pending = ByteArray(0)
        private var pendingOffset = 0
        private var finished = false
        private var closed = false

        init {
            val header = ByteArray(HEADER_BYTES)
            if (readFully(source, header) != HEADER_BYTES) {
                throw corrupted(null)
            }
            if (!header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
                throw corrupted(null)
            }
            val version = readInt(header, MAGIC.size)
            if (version != VERSION) {
                throw BackupCryptoException(
                    ErrorCode.UnsupportedVersion,
                    AppStrings.get(
                        R.string.backup_err_unsupported_crypto_version,
                        "不支持的加密备份版本：%1\$d",
                        version,
                    ),
                )
            }
            val salt = header.copyOfRange(MAGIC.size + 4, MAGIC.size + 4 + SALT_BYTES)
            val iv = header.copyOfRange(
                MAGIC.size + 4 + SALT_BYTES,
                MAGIC.size + 4 + SALT_BYTES + IV_BYTES,
            )
            val expectedCheck = header.copyOfRange(HEADER_BYTES - CHECK_BYTES, HEADER_BYTES)
            val keyBytes = deriveKey(passphrase.toCharArray(), salt)
            val matches = MessageDigest.isEqual(passphraseCheck(keyBytes), expectedCheck)
            if (!matches) {
                keyBytes.fill(0)
                throw BackupCryptoException(
                    ErrorCode.WrongPassphrase,
                    AppStrings.get(R.string.backup_err_wrong_passphrase, "口令错误，无法解密该备份"),
                )
            }
            cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, KEY_ALGORITHM), GCMParameterSpec(GCM_TAG_BITS, iv))
                updateAAD(header)
            }
            keyBytes.fill(0)
        }

        override fun read(): Int {
            val single = ByteArray(1)
            val count = read(single, 0, 1)
            return if (count < 0) -1 else single[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (pendingOffset >= pending.size) {
                if (finished) return -1
                fill()
            }
            val count = minOf(length, pending.size - pendingOffset)
            System.arraycopy(pending, pendingOffset, buffer, offset, count)
            pendingOffset += count
            return count
        }

        override fun available(): Int = pending.size - pendingOffset

        /** 不关闭调用方的流：暂存读取结束不提前关闭调用方资源。 */
        override fun close() {
            closed = true
        }

        private fun fill() {
            val chunk = ByteArray(STREAM_CHUNK_BYTES)
            var count = source.read(chunk)
            while (count == 0) count = source.read(chunk)
            pending = if (count < 0) {
                finished = true
                try {
                    cipher.doFinal()
                } catch (tag: AEADBadTagException) {
                    throw corrupted(tag)
                } catch (failure: GeneralSecurityException) {
                    throw corrupted(failure)
                }
            } else {
                cipher.update(chunk, 0, count) ?: ByteArray(0)
            }
            pendingOffset = 0
        }

        private fun corrupted(cause: Throwable?): BackupCryptoException = BackupCryptoException(
            ErrorCode.Corrupted,
            AppStrings.get(R.string.backup_err_corrupted, "备份文件已损坏，无法解密"),
            cause,
        )
    }

    private fun buildHeader(salt: ByteArray, iv: ByteArray, check: ByteArray): ByteArray {
        val header = ByteArray(HEADER_BYTES)
        MAGIC.copyInto(header, 0)
        writeInt(header, MAGIC.size, VERSION)
        salt.copyInto(header, MAGIC.size + 4)
        iv.copyInto(header, MAGIC.size + 4 + SALT_BYTES)
        check.copyInto(header, HEADER_BYTES - CHECK_BYTES)
        return header
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            passphrase.fill('\u0000')
        }
    }

    private fun passphraseCheck(keyBytes: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance(DIGEST_ALGORITHM)
        digest.update(keyBytes)
        digest.update(CHECK_DOMAIN.toByteArray(Charsets.US_ASCII))
        return digest.digest().copyOf(CHECK_BYTES)
    }

    private fun writeInt(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }

    private fun readInt(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xFF) shl 24) or
            ((source[offset + 1].toInt() and 0xFF) shl 16) or
            ((source[offset + 2].toInt() and 0xFF) shl 8) or
            (source[offset + 3].toInt() and 0xFF)

    /** 读满 [target]；EOF 或底层 IO 失败时返回已读字节数。 */
    private fun readFully(source: InputStream, target: ByteArray): Int {
        var total = 0
        while (total < target.size) {
            val count = try {
                source.read(target, total, target.size - total)
            } catch (failure: IOException) {
                return total
            }
            if (count < 0) break
            total += count
        }
        return total
    }
}
