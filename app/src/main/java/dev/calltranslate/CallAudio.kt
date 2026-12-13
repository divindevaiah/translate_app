package dev.calltranslate

import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// Must match helper/src/dev/calltranslate/helper/Helper.java.
const val HELPER_PORT = 47123

/** Written by start-helper.sh (via run-as) each time the helper starts. */
fun helperKeyFile(filesDir: File) = File(filesDir, "helper_key")

/**
 * Connects to the helper and answers its challenge with HMAC-SHA256(key, nonce), so the key never
 * goes over the socket. After that the socket delivers the caller's voice as 16 kHz mono 16-bit PCM.
 */
fun openCallAudio(key: ByteArray): Socket {
    val socket = Socket()
    try {
        socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), HELPER_PORT), 2000)
        socket.soTimeout = 5000
        val nonce = ByteArray(32)
        DataInputStream(socket.getInputStream()).readFully(nonce)
        socket.getOutputStream().write(hmac(key, nonce))
        socket.soTimeout = 0
        return socket
    } catch (e: Exception) {
        socket.close()
        throw e
    }
}

fun hmac(key: ByteArray, message: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(message)

fun hexToBytes(hex: String): ByteArray {
    require(hex.length % 2 == 0 && hex.all { it in "0123456789abcdefABCDEF" }) { "not a hex string" }
    return ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
