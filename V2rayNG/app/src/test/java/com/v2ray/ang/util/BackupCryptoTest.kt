package com.v2ray.ang.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupCryptoTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // Low iteration count keeps the test fast; production uses DEFAULT_ITERATIONS.
    private val testIterations = 1_000

    private fun plainBackup(): File {
        val file = tempFolder.newFile("backup.zip")
        // Zip magic plus payload standing in for subscription links.
        file.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "https://example.invalid/sub?token=secret".toByteArray())
        return file
    }

    @Test
    fun encryptDecryptRoundtrip() {
        val plain = plainBackup()
        val encrypted = File(tempFolder.root, "backup.enc")
        val decrypted = File(tempFolder.root, "backup.out.zip")

        BackupCrypto.encryptFile(plain, encrypted, "correct horse".toCharArray(), testIterations)
        assertTrue(BackupCrypto.isEncrypted(encrypted))
        assertFalse(encrypted.readBytes().toString(Charsets.UTF_8).contains("secret"))

        BackupCrypto.decryptFile(encrypted, decrypted, "correct horse".toCharArray())
        assertArrayEquals(plain.readBytes(), decrypted.readBytes())
    }

    @Test
    fun wrongPasswordRejectedAndNoPartialOutput() {
        val plain = plainBackup()
        val encrypted = File(tempFolder.root, "backup.enc")
        val decrypted = File(tempFolder.root, "backup.out.zip")
        BackupCrypto.encryptFile(plain, encrypted, "right".toCharArray(), testIterations)

        assertThrows(BackupCrypto.WrongPasswordException::class.java) {
            BackupCrypto.decryptFile(encrypted, decrypted, "wrong".toCharArray())
        }
        assertFalse(decrypted.exists())
    }

    @Test
    fun tamperedCiphertextRejected() {
        val plain = plainBackup()
        val encrypted = File(tempFolder.root, "backup.enc")
        val decrypted = File(tempFolder.root, "backup.out.zip")
        BackupCrypto.encryptFile(plain, encrypted, "right".toCharArray(), testIterations)

        val bytes = encrypted.readBytes()
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 1).toByte()
        encrypted.writeBytes(bytes)

        assertThrows(BackupCrypto.WrongPasswordException::class.java) {
            BackupCrypto.decryptFile(encrypted, decrypted, "right".toCharArray())
        }
        assertFalse(decrypted.exists())
    }

    @Test
    fun plainLegacyBackupIsNotDetectedAsEncrypted() {
        assertFalse(BackupCrypto.isEncrypted(plainBackup()))
    }
}
