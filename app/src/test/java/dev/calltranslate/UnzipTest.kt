package dev.calltranslate

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UnzipTest {
    private fun zip(vararg entries: Pair<String, String>): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            for ((name, body) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray())
            }
        }
        return ByteArrayInputStream(bytes.toByteArray())
    }

    @Test
    fun extractsNestedFiles() {
        val dest = Files.createTempDirectory("unzip").toFile()
        unzip(zip("model/" to "", "model/conf/a.txt" to "hello"), dest)
        assertEquals("hello", File(dest, "model/conf/a.txt").readText())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZipSlip() {
        val dest = Files.createTempDirectory("unzip").toFile()
        try {
            unzip(zip("../evil.txt" to "x"), dest)
        } finally {
            assertFalse(File(dest.parentFile, "evil.txt").exists())
        }
    }
}
