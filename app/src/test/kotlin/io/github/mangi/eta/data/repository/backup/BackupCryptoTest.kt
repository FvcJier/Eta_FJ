package io.github.mangi.eta.data.repository.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupCryptoTest {

    private fun encrypt(plain: ByteArray, passphrase: String): ByteArray {
        val target = ByteArrayOutputStream()
        val stream = BackupCrypto.encryptingStream(target, passphrase)
        stream.write(plain)
        stream.finish()
        return target.toByteArray()
    }

    private fun decrypt(encrypted: ByteArray, passphrase: String): ByteArray =
        BackupCrypto.openForImport(ByteArrayInputStream(encrypted), passphrase).use { it.readBytes() }

    private fun failureOf(block: () -> Unit): BackupCrypto.BackupCryptoException {
        try {
            block()
        } catch (failure: BackupCrypto.BackupCryptoException) {
            return failure
        }
        fail("expected BackupCryptoException")
        throw AssertionError("unreachable")
    }

    @Test
    fun roundTripsPlaintextIncludingLargeAndBinaryPayloads() {
        val payloads = listOf(
            ByteArray(0),
            "你好，Eta 😀".toByteArray(Charsets.UTF_8),
            ByteArray(300_000) { (it % 251).toByte() },
        )
        payloads.forEach { plain ->
            val encrypted = encrypt(plain, "correct horse battery staple")
            assertArrayEquals(plain, decrypt(encrypted, "correct horse battery staple"))
        }
    }

    @Test
    fun encryptedFileStartsWithMagicVersionSaltIvAndCheck() {
        val encrypted = encrypt("payload".toByteArray(), "passphrase-1234")

        assertEquals(BackupCrypto.HEADER_BYTES + "payload".toByteArray().size + 16, encrypted.size)
        assertArrayEquals(BackupCrypto.MAGIC, encrypted.copyOfRange(0, BackupCrypto.MAGIC.size))
        assertEquals(
            BackupCrypto.VERSION,
            ((encrypted[8].toInt() and 0xFF) shl 24) or
                ((encrypted[9].toInt() and 0xFF) shl 16) or
                ((encrypted[10].toInt() and 0xFF) shl 8) or
                (encrypted[11].toInt() and 0xFF),
        )
        // 密文里绝不能出现明文。
        assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains("payload"))
    }

    @Test
    fun everyEncryptionUsesFreshSaltAndIv() {
        val first = encrypt("same".toByteArray(), "passphrase-1234")
        val second = encrypt("same".toByteArray(), "passphrase-1234")

        val saltStart = BackupCrypto.MAGIC.size + 4
        val ivStart = saltStart + BackupCrypto.SALT_BYTES
        assertFalse(
            first.copyOfRange(saltStart, ivStart).contentEquals(second.copyOfRange(saltStart, ivStart)),
        )
        assertFalse(
            first.copyOfRange(ivStart, ivStart + BackupCrypto.IV_BYTES)
                .contentEquals(second.copyOfRange(ivStart, ivStart + BackupCrypto.IV_BYTES)),
        )
        assertNotEquals(first.toList(), second.toList())
    }

    @Test
    fun wrongPassphraseIsReportedAsWrongPassphraseNotCorruption() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")

        val failure = failureOf { decrypt(encrypted, "passphrase-9999") }

        assertEquals(BackupCrypto.ErrorCode.WrongPassphrase, failure.code)
    }

    @Test
    fun tamperedCiphertextIsReportedAsCorruptionWithTheCorrectPassphrase() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")
        val tampered = encrypted.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0x01).toByte()

        val failure = failureOf { decrypt(tampered, "passphrase-1234") }

        assertEquals(BackupCrypto.ErrorCode.Corrupted, failure.code)
    }

    @Test
    fun tamperedHeaderIsReportedAsCorruptionBecauseTheHeaderIsAuthenticated() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")
        val tampered = encrypted.copyOf()
        // IV 不参与密钥派生，口令校验值仍然匹配，但 AAD 变了，GCM 标签必然失败。
        val ivOffset = BackupCrypto.MAGIC.size + 4 + BackupCrypto.SALT_BYTES
        tampered[ivOffset] = (tampered[ivOffset].toInt() xor 0x40).toByte()

        val failure = failureOf { decrypt(tampered, "passphrase-1234") }

        assertEquals(BackupCrypto.ErrorCode.Corrupted, failure.code)
    }

    @Test
    fun tamperedSaltIsReportedAsWrongPassphraseBecauseItChangesTheDerivedKey() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")
        val tampered = encrypted.copyOf()
        val saltOffset = BackupCrypto.MAGIC.size + 4
        tampered[saltOffset] = (tampered[saltOffset].toInt() xor 0x40).toByte()

        val failure = failureOf { decrypt(tampered, "passphrase-1234") }

        assertEquals(BackupCrypto.ErrorCode.WrongPassphrase, failure.code)
    }

    @Test
    fun truncatedFileIsReportedAsCorruption() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")

        val failure = failureOf { decrypt(encrypted.copyOf(encrypted.size - 4), "passphrase-1234") }

        assertEquals(BackupCrypto.ErrorCode.Corrupted, failure.code)
    }

    @Test
    fun unknownFormatVersionIsReportedSeparately() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")
        val bumped = encrypted.copyOf()
        bumped[11] = (BackupCrypto.VERSION + 1).toByte()

        val failure = failureOf { decrypt(bumped, "passphrase-1234") }

        assertEquals(BackupCrypto.ErrorCode.UnsupportedVersion, failure.code)
    }

    @Test
    fun encryptedBackupWithoutPassphraseAsksForOne() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")

        val failure = failureOf {
            BackupCrypto.openForImport(ByteArrayInputStream(encrypted), null)
        }

        assertEquals(BackupCrypto.ErrorCode.PassphraseRequired, failure.code)
    }

    @Test
    fun plaintextBackupPassesThroughUnchangedAndIgnoresThePassphrase() {
        val plain = """{"format":"eta-backup","schemaVersion":4,"exportedAt":0}""".toByteArray()

        assertFalse(BackupCrypto.isEncrypted(BackupCrypto.peekHead(ByteArrayInputStream(plain))))
        assertArrayEquals(
            plain,
            BackupCrypto.openForImport(ByteArrayInputStream(plain), "irrelevant-passphrase").use { it.readBytes() },
        )
        assertArrayEquals(
            plain,
            BackupCrypto.openForImport(ByteArrayInputStream(plain), null).use { it.readBytes() },
        )
    }

    @Test
    fun formatDetectionOnlyReadsTheMagicAndLeavesShortFilesIntact() {
        val short = "ab".toByteArray()

        assertFalse(BackupCrypto.isEncrypted(BackupCrypto.peekHead(ByteArrayInputStream(short))))
        assertArrayEquals(
            short,
            BackupCrypto.openForImport(ByteArrayInputStream(short), null).use { it.readBytes() },
        )
    }

    @Test
    fun encryptedInputIsDetectedWithoutConsumingTheCallerStream() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")
        val stream = ByteArrayInputStream(encrypted)
        assertTrue(stream.markSupported())

        assertTrue(BackupCrypto.isEncrypted(BackupCrypto.peekHead(stream)))
        // 探测只回退不消费：原流仍然完整，后续解密照常进行。
        assertArrayEquals(encrypted, stream.readBytes())
        assertArrayEquals("secret".toByteArray(), decrypt(encrypted, "passphrase-1234"))
    }

    @Test
    fun peekHeadConsumesOnlyTheMagicOnStreamsWithoutMarkSupport() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")
        val stream = object : ByteArrayInputStream(encrypted) {
            override fun markSupported() = false
        }

        assertTrue(BackupCrypto.isEncrypted(BackupCrypto.peekHead(stream)))
        // 不支持 mark 时退化为消费掉魔数长度，剩余字节仍然原样留在流里。
        assertEquals(encrypted.size - BackupCrypto.MAGIC.size, stream.readBytes().size)
    }

    @Test
    fun openForImportDoesNotCloseTheCallerStream() {
        val encrypted = encrypt("secret".toByteArray(), "passphrase-1234")
        var closed = false
        val source = object : ByteArrayInputStream(encrypted) {
            override fun close() {
                closed = true
                super.close()
            }
        }

        BackupCrypto.openForImport(source, "passphrase-1234").use { it.readBytes() }

        assertFalse(closed)
    }

    @Test
    fun failedEncryptionWritesNoTrailingTag() {
        val complete = encrypt("partial".toByteArray(), "passphrase-1234")
        val target = ByteArrayOutputStream()
        val stream = BackupCrypto.encryptingStream(target, "passphrase-1234")
        stream.write("partial".toByteArray())
        stream.abort()

        // 中止路径不写 16 字节认证标签：输出必然短于同内容的完整输出。
        assertTrue(target.size() < complete.size)
        // 因此这份输出解不开，会被判为损坏而不是口令错误。
        val failure = failureOf { decrypt(target.toByteArray(), "passphrase-1234") }
        assertEquals(BackupCrypto.ErrorCode.Corrupted, failure.code)
    }

    @Test
    fun writesAfterAbortAreRejected() {
        val target = ByteArrayOutputStream()
        val stream = BackupCrypto.encryptingStream(target, "passphrase-1234")
        stream.abort()

        val failure = runCatching { stream.write("late".toByteArray()) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(0, target.size())
    }
}
