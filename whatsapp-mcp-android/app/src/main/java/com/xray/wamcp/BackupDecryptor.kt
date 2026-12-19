package com.xray.wamcp

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.InflaterOutputStream
import java.util.zip.ZipException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Decrypts a WhatsApp end-to-end encrypted backup (msgstore.db.crypt15) made
 * with a 64-digit key, streaming, so large backups don't need to fit in memory.
 *
 * File layout (as documented by the open-source wa-crypt-tools project):
 *   [1 byte: header length][optional 0x01 feature flag][protobuf header with the 16-byte IV]
 *   [AES-256-GCM ciphertext of the zlib-compressed SQLite database]
 *   [16-byte GCM tag][16-byte MD5 of everything before it]
 * Key: HMAC-SHA256-based derivation of the 32-byte root key with the label "backup encryption".
 */
object BackupDecryptor {
    class BackupException(message: String) : Exception(message)

    data class Result(val bytesWritten: Long, val tagVerified: Boolean)

    /** Accepts the key as WhatsApp shows it: 64 hex digits, spaces allowed. */
    fun parseKey(text: String): ByteArray {
        val hex = text.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
        if (hex.length != 64) {
            throw BackupException("The key must have 64 characters (0-9, a-f); this one has ${hex.length}.")
        }
        return ByteArray(32) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun deriveKey(root: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = mac.doFinal(root)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update("backup encryption".toByteArray(Charsets.US_ASCII))
        mac.update(1.toByte())
        return mac.doFinal()
    }

    fun decrypt(input: InputStream, rootKey: ByteArray, output: OutputStream, onProgress: (Long) -> Unit = {}): Result {
        val inp = BufferedInputStream(input, 1 shl 16)
        val md5 = MessageDigest.getInstance("MD5")

        val headerLen = inp.read()
        if (headerLen < 0) throw BackupException("The file is empty.")
        md5.update(headerLen.toByte())
        inp.mark(1)
        if (inp.read() == 1) md5.update(1.toByte()) else inp.reset()
        val header = readFully(inp, headerLen)
        md5.update(header)
        val iv = findIv(header)

        val gcm = GCMBlockCipher.newInstance(AESEngine.newInstance())
        gcm.init(false, AEADParameters(KeyParameter(deriveKey(rootKey)), 128, iv))
        val counting = CountingOutputStream(output)
        val inflate = InflaterOutputStream(counting)

        fun feed(buf: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            val out = ByteArray(gcm.getUpdateOutputSize(len))
            val n = gcm.processBytes(buf, off, len, out, 0)
            writePlain(inflate, out, n)
        }

        // Stream everything but the last 32 bytes, which are the tag and checksum.
        val buf = ByteArray(1 shl 16)
        var pending = ByteArray(0)
        var read = 0L
        while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            read += n
            val combined = pending + buf.copyOf(n)
            val emit = combined.size - 32
            if (emit > 0) {
                md5.update(combined, 0, emit)
                feed(combined, 0, emit)
                pending = combined.copyOfRange(emit, combined.size)
            } else {
                pending = combined
            }
            onProgress(read)
        }
        if (pending.size < 32) throw BackupException("The backup file is cut short.")

        md5.update(pending, 0, 16)
        val hasChecksum = md5.digest().contentEquals(pending.copyOfRange(16, 32))
        // With a checksum: pending = tag + md5. Without (multi-file backups): last 16 bytes are the tag.
        feed(pending, 0, if (hasChecksum) 16 else 32)

        var verified = true
        try {
            val out = ByteArray(gcm.getOutputSize(0))
            val n = gcm.doFinal(out, 0)
            writePlain(inflate, out, n)
        } catch (e: InvalidCipherTextException) {
            verified = false
        }
        try {
            inflate.finish()
        } catch (e: ZipException) {
            throw wrongKey()
        }
        inflate.flush()
        if (counting.count == 0L) throw wrongKey()
        return Result(counting.count, verified)
    }

    private fun writePlain(inflate: InflaterOutputStream, b: ByteArray, n: Int) {
        if (n <= 0) return
        try {
            inflate.write(b, 0, n)
        } catch (e: ZipException) {
            // Garbage after decryption: the key doesn't belong to this backup.
            throw wrongKey()
        }
    }

    private fun wrongKey() = BackupException(
        "Wrong key for this backup. Use the 64-digit key from WhatsApp → Chats → Chat backup → " +
            "End-to-end encrypted backup, and the msgstore.db.crypt15 made after that key was set."
    )

    /** Pulls the IV out of the protobuf header: field 3 (C15_IV) → field 1 (16 bytes). */
    internal fun findIv(p: ByteArray): ByteArray {
        var i = 0
        fun varint(): Long {
            var r = 0L; var shift = 0
            while (true) {
                if (i >= p.size) throw BackupException("This doesn't look like a WhatsApp backup file.")
                val b = p[i++].toInt() and 0xff
                r = r or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return r
                shift += 7
            }
        }
        while (i < p.size) {
            val tag = varint()
            val field = (tag ushr 3).toInt()
            when ((tag and 7).toInt()) {
                0 -> varint()
                1 -> i += 8
                5 -> i += 4
                2 -> {
                    val len = varint().toInt()
                    if (len < 0 || i + len > p.size) break
                    if (field == 2) throw BackupException(
                        "This backup isn't encrypted with a 64-digit key (it's an older crypt14 backup). " +
                            "Turn on end-to-end encrypted backup with a 64-digit key, then back up again."
                    )
                    if (field == 3) {
                        val inner = p.copyOfRange(i, i + len)
                        if (inner.size >= 18 && inner[0] == 0x0a.toByte() && inner[1] == 16.toByte()) {
                            return inner.copyOfRange(2, 18)
                        }
                    }
                    i += len
                }
                else -> break
            }
        }
        throw BackupException("This doesn't look like a crypt15 WhatsApp backup (no IV in its header).")
    }

    private fun readFully(inp: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var o = 0
        while (o < n) {
            val r = inp.read(b, o, n - o)
            if (r < 0) throw EOFException("Backup header is cut short")
            o += r
        }
        return b
    }

    private class CountingOutputStream(private val out: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun flush() = out.flush()
    }
}
