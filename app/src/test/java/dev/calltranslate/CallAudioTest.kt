package dev.calltranslate

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CallAudioTest {
    @Test
    fun hmacMatchesRfc4231TestCase2() {
        val mac = hmac("Jefe".toByteArray(), "what do ya want for nothing?".toByteArray())
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            mac.joinToString("") { "%02x".format(it) }
        )
    }

    @Test
    fun parsesHex() {
        assertArrayEquals(byteArrayOf(0x00, 0x7f, 0x80.toByte(), 0xff.toByte()), hexToBytes("007F80ff"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBadHex() {
        hexToBytes("zz")
    }
}
