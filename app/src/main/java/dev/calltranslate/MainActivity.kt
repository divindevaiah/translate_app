package dev.calltranslate

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 16f; setPadding(0, 32, 0, 0) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(button("1. Download models (~2 GB, use Wi-Fi)") { download() })
            addView(button("2. Enable accessibility service") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
            addView(button("3. Pair with this phone (one time, on Wi-Fi)") { pair() })
            addView(button("4. Start helper now") { startHelper() })
            addView(status)
        })
        if (checkSelfPermission(POST_NOTIFICATIONS) != PERMISSION_GRANTED) requestPermissions(arrayOf(POST_NOTIFICATIONS), 1)
        status.text = if (voskModelDir(filesDir).isDirectory) "Speech model ready." else "Speech model not downloaded yet."
    }

    private fun button(label: String, onClick: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { onClick() } }

    private fun pair() {
        PairingService.showCodeInput(this)
        status.text = "In Developer options: turn on Wireless debugging, tap it, then \"Pair device with pairing code\". " +
            "Pull down the notifications and type the 6-digit code into Call Translate's notification."
        startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
    }

    private fun startHelper() {
        status.text = "Starting helper…"
        Thread {
            val msg = try { AdbSelf.startHelper(this) } catch (e: Exception) { "Helper start failed: ${e.message}" }
            runOnUiThread { status.text = msg }
        }.start()
    }

    private fun download() {
        status.text = "Downloading speech model…"
        Thread {
            val msg = try {
                if (!voskModelDir(filesDir).isDirectory) downloadVoskModel(filesDir)
                "Speech model ready."
            } catch (e: Exception) {
                "Speech model download failed: ${e.message}"
            }
            runOnUiThread { status.text = msg }
        }.start()

        val translator = newTranslator()
        translator.downloadModelIfNeeded()
            .addOnSuccessListener { status.append("\nTranslation model ready.") }
            .addOnFailureListener { status.append("\nTranslation model download failed: ${it.message}") }
            .addOnCompleteListener { translator.close() }
    }
}
