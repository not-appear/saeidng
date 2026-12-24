package com.v2ray.ang.util

import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * SaeidNG: password encryption for backup archives.
 *
 * The plain backup zip contains subscription links, so an unencrypted copy on
 * a WebDAV server exposes them to anyone who gains access to that account or
 * server. When a backup password is set, the archive is encrypted on-device
 * before it is written out (local export, share, WebDAV upload) and decrypted
 * after download, before restore.
 *
 * File format (self-describing, all integers big-endian):
 *   magic        8 bytes  "SNGENC01"
 *   kdfId        1 byte   1 = PBKDF2-HMAC-SHA256
 *   iterations   4 bytes  PBKDF2 iteration count used for this file
 *   saltLength   1 byte
 *   salt         saltLength bytes (16)
 *   nonceLength  1 byte
 *   nonce        nonceLength bytes (12, AES-GCM IV)
 *   ciphertext   rest of file: AES-256-GCM(plain zip), 128-bit tag appended
 *
 * The header (magic through nonce) is fed to GCM as additional authenticated
 * data, so tampering with any header field fails authentication. A wrong
 * password likewise fails the GCM tag check; decryption writes to a separate
 * file and the caller must only use it when [decryptFile] returns normally,
 * so a wrong password or tampered file can never cause a partial restore.
 *
 * Files without the magic header are plain (legacy) backups and restore as
 * before; see [isEncrypted].
 */
object BackupCrypto {

    private val MAGIC = "SNGENC01".toByteArray(Charsets.US_ASCII)
    private const val KDF_PBKDF2_SHA256: Byte = 1

    /** OWASP-recommended PBKDF2-HMAC-SHA256 work factor for new backups. */
    const val DEFAULT_ITERATIONS = 600_000

    private const val SALT_LENGTH = 16
    private const val NONCE_LENGTH = 12
    private const val KEY_LENGTH_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val HEADER_FIXED_LENGTH = 8 + 1 + 4 + 1 // magic, kdfId, iterations, saltLength

    class WrongPasswordException : IOException("Wrong backup password or corrupted encrypted backup")

    fun isEncrypted(file: File): Boolean {
        if (!file.isFile || file.length() < MAGIC.size) return false
        val head = ByteArray(MAGIC.size)
        file.inputStream().use { input ->
            var read = 0
            while (read < head.size) {
                val n = input.read(head, read, head.size - read)
                if (n < 0) return false
                read += n
            }
        }
        return head.contentEquals(MAGIC)
    }

    /** Encrypts [plain] into [dest] (overwritten). [plain] is left untouched. */
    fun encryptFile(plain: File, dest: File, password: CharArray, iterations: Int = DEFAULT_ITERATIONS) {
        require(password.isNotEmpty()) { "Backup password must not be empty" }
        val random = SecureRandom()
        val salt = ByteArray(SALT_LENGTH).also { random.nextBytes(it) }
        val nonce = ByteArray(NONCE_LENGTH).also { random.nextBytes(it) }
        val header = buildHeader(iterations, salt, nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(password, salt, iterations),
            GCMParameterSpec(GCM_TAG_BITS, nonce)
        )
        cipher.updateAAD(header)
        dest.outputStream().buffered().use { out ->
            out.write(header)
            plain.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    cipher.update(buffer, 0, read)?.let { out.write(it) }
                }
                out.write(cipher.doFinal())
            }
        }
    }

    /**
     * Decrypts [encrypted] into [dest] (overwritten).
     *
     * @throws WrongPasswordException on wrong password or any tampering; in
     * that case [dest] is deleted so no partial plaintext can be restored.
     */
    fun decryptFile(encrypted: File, dest: File, password: CharArray) {
        try {
            encrypted.inputStream().buffered().use { input ->
                val header = readHeader(input)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    deriveKey(password, header.salt, header.iterations),
                    GCMParameterSpec(GCM_TAG_BITS, header.nonce)
                )
                cipher.updateAAD(header.bytes)
                // Manual update/doFinal, not CipherInputStream: the latter
                // can swallow the GCM tag failure and yield truncated
                // plaintext instead of throwing on a wrong password.
                dest.outputStream().buffered().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        cipher.update(buffer, 0, read)?.let { out.write(it) }
                    }
                    out.write(cipher.doFinal())
                }
            }
        } catch (e: Exception) {
            dest.delete()
            if (e is WrongPasswordException) throw e
            // AEADBadTagException (wrong password / tampering) and malformed
            // headers all surface as the same clean failure to the caller.
            throw WrongPasswordException()
        }
    }

    private class Header(val bytes: ByteArray, val iterations: Int, val salt: ByteArray, val nonce: ByteArray)

    private fun buildHeader(iterations: Int, salt: ByteArray, nonce: ByteArray): ByteArray {
        val header = ByteArray(HEADER_FIXED_LENGTH + salt.size + 1 + nonce.size)
        var pos = 0
        MAGIC.copyInto(header, pos); pos += MAGIC.size
        header[pos++] = KDF_PBKDF2_SHA256
        header[pos++] = (iterations ushr 24).toByte()
        header[pos++] = (iterations ushr 16).toByte()
        header[pos++] = (iterations ushr 8).toByte()
        header[pos++] = iterations.toByte()
        header[pos++] = salt.size.toByte()
        salt.copyInto(header, pos); pos += salt.size
        header[pos++] = nonce.size.toByte()
        nonce.copyInto(header, pos)
        return header
    }

    private fun readHeader(input: java.io.InputStream): Header {
        val fixed = readFully(input, HEADER_FIXED_LENGTH)
        if (!fixed.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw WrongPasswordException()
        if (fixed[MAGIC.size] != KDF_PBKDF2_SHA256) throw WrongPasswordException()
        val iterations = ((fixed[9].toInt() and 0xFF) shl 24) or
            ((fixed[10].toInt() and 0xFF) shl 16) or
            ((fixed[11].toInt() and 0xFF) shl 8) or
            (fixed[12].toInt() and 0xFF)
        // Bound the work factor so a crafted header cannot hang restore.
        if (iterations !in 1..5_000_000) throw WrongPasswordException()
        val saltLength = fixed[13].toInt() and 0xFF
        if (saltLength !in 8..64) throw WrongPasswordException()
        val salt = readFully(input, saltLength)
        val nonceLength = input.read()
        if (nonceLength !in 8..32) throw WrongPasswordException()
        val nonce = readFully(input, nonceLength)
        val bytes = fixed + salt + byteArrayOf(nonceLength.toByte()) + nonce
        return Header(bytes, iterations, salt, nonce)
    }

    private fun readFully(input: java.io.InputStream, length: Int): ByteArray {
        val buffer = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) throw WrongPasswordException()
            read += n
        }
        return buffer
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_LENGTH_BITS)
        try {
            val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            return SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
