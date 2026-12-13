package dev.calltranslate

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.security.auth.x500.X500Principal
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/**
 * The app as its own adb client: pairs once with the phone's Wireless debugging over 127.0.0.1,
 * then starts the helper as the shell user without a PC. Approach and the libadb pitfalls
 * (one exec:sh stream, connect() returning false when connected) from JemRec (docs/ADB-NOTES.md).
 */
object AdbSelf {
    private const val TAG = "CallTranslate"
    private const val HOST = "127.0.0.1"
    private const val JAR = "/data/local/tmp/calltranslate-helper.jar"
    private const val LOG = "/data/local/tmp/calltranslate-helper.log"
    private const val WIFI_DEBUG = "adb_wifi_enabled"

    /** Pairs with Wireless debugging. Needs the "Pair device with pairing code" dialog open. */
    fun pair(ctx: Context, code: String) {
        val port = findPort(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 15_000)
            ?: error("Pairing dialog not found. Keep \"Pair device with pairing code\" open while you type the code.")
        Manager(ctx).use { check(it.pair(HOST, port, code)) { "Pairing refused. Wrong code?" } }
        Log.i(TAG, "paired")
    }

    /** Starts the helper if it is not reachable. Blocks for seconds; call off the main thread. */
    @Synchronized
    fun startHelper(ctx: Context): String {
        if (helperReachable()) return "Helper already running."
        val cr = ctx.contentResolver
        var turnedOn = false
        if (Settings.Global.getInt(cr, WIFI_DEBUG, 0) != 1) {
            try {
                Settings.Global.putInt(cr, WIFI_DEBUG, 1)
            } catch (e: SecurityException) {
                error("Turn on Wireless debugging in Developer options (the app may do it itself after pairing and a restart).")
            }
            turnedOn = true
            Thread.sleep(4000) // right after switching on, mDNS still names the old port (JemRec measurement)
        }
        try {
            val port = findPort(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 10_000)
                ?: error("Wireless debugging not found. Is Wi-Fi on?")
            val key = helperKey(ctx)
            val staged = File(ctx.getExternalFilesDir(null), "helper.jar") // the shell user cannot read filesDir
            ctx.assets.open("helper.jar").use { input -> staged.outputStream().use { input.copyTo(it) } }
            Manager(ctx).use { m ->
                connect(m, port)
                // shortcut: reads have no timeout; a connection that dies mid-command blocks this thread (JemRec has a watchdog).
                (m.adbConnection ?: error("adb not connected")).open("exec:sh").use { stream ->
                    val sh = Shell(stream)
                    // Lets the app switch Wireless debugging on by itself later (takes effect from its next process).
                    sh.run("pm grant ${ctx.packageName} android.permission.WRITE_SECURE_SETTINGS")
                    check(sh.run("cp '${staged.path}' $JAR && chmod 600 $JAR && echo staged").contains("staged")) {
                        "Could not copy the helper."
                    }
                    sh.run("pkill -f '[d]ev.calltranslate.helper.Helper'") // [d]: do not match this shell itself
                    // setsid: survives the end of this adb session. Key in the environment, not in the arguments.
                    sh.run("CALLTRANSLATE_KEY=$key CLASSPATH=$JAR setsid nohup app_process / dev.calltranslate.helper.Helper < /dev/null > $LOG 2>&1 &")
                }
            }
            repeat(20) {
                if (helperReachable()) return "Helper started."
                Thread.sleep(250)
            }
            error("Helper did not start. See $LOG on the phone.")
        } finally {
            // Switch Wireless debugging off again only while USB debugging keeps adbd (and so the helper) alive.
            if (turnedOn && Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1) {
                try { Settings.Global.putInt(cr, WIFI_DEBUG, 0) } catch (_: SecurityException) {}
            }
        }
    }

    /** Paired at least once (or tried): the identity exists. Avoids switching Wireless debugging on before setup. */
    fun hasIdentity(ctx: Context) = File(ctx.filesDir, "adb_certificate.der").exists()

    fun helperReachable(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(HOST, HELPER_PORT), 300); true }
    } catch (_: Exception) {
        false
    }

    /** The app's half of the helper key; created once, also overwritten by start-helper.sh. */
    fun helperKey(ctx: Context): String {
        val f = helperKeyFile(ctx.filesDir)
        if (!f.exists()) {
            val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
            f.writeText(b.joinToString("") { "%02x".format(it) })
        }
        return f.readText().trim().also { hexToBytes(it) } // validates: it goes into a shell command line
    }

    private fun connect(m: Manager, port: Int) {
        repeat(3) { attempt ->
            // connect() returns false when already connected (libadb), so isConnected decides.
            if (try { m.connect(HOST, port) } catch (e: Exception) { false } || m.isConnected) return
            if (attempt < 2) Thread.sleep(500)
        }
        error("Could not connect to Wireless debugging. Pair again?")
    }

    private fun findPort(ctx: Context, type: String, timeoutMs: Long): Int? {
        val found = LinkedBlockingQueue<Int>()
        val mdns = AdbMdns(ctx, type) { _, port -> if (port > 0) found.offer(port) }
        mdns.start()
        try {
            return found.poll(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            mdns.stop()
        }
    }

    /** One exec:sh stream for all commands; a stream per command kills the connection after eight (libadb). */
    private class Shell(stream: AdbStream) {
        private val out: OutputStream = stream.openOutputStream()
        private val input: BufferedReader = stream.openInputStream().bufferedReader()

        fun run(cmd: String): String {
            val m = "CT" + System.nanoTime()
            out.write("echo $m-BEGIN; ( $cmd ); echo $m-END\n".toByteArray())
            out.flush()
            // Equality, not contains: the shell may echo the command line, which contains the markers too.
            while (true) if ((input.readLine() ?: error("adb shell closed")) == "$m-BEGIN") break
            val result = StringBuilder()
            while (true) {
                val line = input.readLine() ?: error("adb shell closed")
                if (line == "$m-END") return result.toString()
                result.appendLine(line)
            }
        }
    }

    private class Manager(ctx: Context) : AbsAdbConnectionManager() {
        private val id = identity(ctx)

        init {
            api = Build.VERSION.SDK_INT
            setTimeout(10, TimeUnit.SECONDS) // default is forever, under a lock
        }

        override fun getPrivateKey(): PrivateKey = id.first
        override fun getCertificate(): Certificate = id.second
        override fun getDeviceName() = "CallTranslate"

        // Upstream close() destroys the private key, which throws for Android's RSA keys.
        override fun close() = disconnect()
    }

    /** RSA key + self-signed certificate the phone pairs with; losing them means pairing again (as JemRec's AdbIdentity). */
    @Synchronized
    private fun identity(ctx: Context): Pair<PrivateKey, Certificate> {
        val keyFile = File(ctx.filesDir, "adb_private_key.der")
        val certFile = File(ctx.filesDir, "adb_certificate.der")
        if (keyFile.exists() && certFile.exists()) {
            try {
                val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val cert = CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream())
                return key to cert
            } catch (e: Exception) {
                Log.w(TAG, "adb identity unreadable, making a new one (pair again)", e)
            }
        }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val subject = X500Name(X500Principal("CN=CallTranslate").name)
        val holder = JcaX509v3CertificateBuilder(
            subject, BigInteger(64, SecureRandom()),
            Date(now - 86_400_000L), Date(now + 30L * 365 * 86_400_000L), // one day back: clock skew
            subject, pair.public
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private)) // no BC provider: platform signs
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(holder.encoded))
        keyFile.writeBytes(pair.private.encoded)
        certFile.writeBytes(cert.encoded)
        return pair.private to cert
    }
}
