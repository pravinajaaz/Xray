package com.xray.wamcp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/** sample.crypt15 was made from sample.db by wa-crypt-tools' waencrypt with sample.key. */
class BackupDecryptorTest {
    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()

    @Test fun decryptsReferenceBackup() {
        val key = BackupDecryptor.parseKey(String(res("sample.key")))
        val out = ByteArrayOutputStream()
        val r = BackupDecryptor.decrypt(res("sample.crypt15").inputStream(), key, out)
        assertTrue(r.tagVerified)
        assertArrayEquals(res("sample.db"), out.toByteArray())
    }

    @Test fun keyWithSpacesAndUppercase() {
        val hex = String(res("sample.key")).trim()
        val spaced = hex.uppercase().chunked(4).joinToString(" ")
        assertArrayEquals(BackupDecryptor.parseKey(hex), BackupDecryptor.parseKey(spaced))
    }

    @Test fun wrongKeyIsReported() {
        val key = ByteArray(32) { 7 }
        try {
            BackupDecryptor.decrypt(res("sample.crypt15").inputStream(), key, ByteArrayOutputStream())
            fail("expected an error")
        } catch (e: BackupDecryptor.BackupException) {
            assertTrue(e.message!!.startsWith("Wrong key"))
        }
    }
}
