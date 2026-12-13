package dev.calltranslate

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Socket
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

/**
 * Shows the English subtitles. The caller's voice comes straight from the call through the
 * helper (helper/, started by start-helper.sh), not from the microphone. An accessibility
 * service, because it may draw over the dialer and WhatsApp without extra permissions.
 */
class CallTranslateService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val translator = newTranslator()
    private val lines = ArrayDeque<String>()
    private var partial = ""
    private var model: Model? = null
    private var loading = false
    @Volatile private var worker: Thread? = null
    @Volatile private var socket: Socket? = null
    private lateinit var audio: AudioManager
    private lateinit var overlay: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var text: TextView
    private val modeListener = AudioManager.OnModeChangedListener { onMode(it) }

    override fun onServiceConnected() {
        audio = getSystemService(AudioManager::class.java)
        val density = resources.displayMetrics.density
        val maxTextHeight = resources.displayMetrics.heightPixels / 4 // scrolls beyond 25 % of the screen
        val closeSize = (48 * density).toInt() // 48 dp: minimum touch target
        text = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
        }
        scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxTextHeight, MeasureSpec.AT_MOST))
        }.apply {
            addView(text)
            setPadding(0, 0, closeSize, 0) // keep text clear of the close button
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            contentDescription = "Close subtitles"
            setOnClickListener { this@CallTranslateService.overlay.visibility = View.GONE } // plain `overlay` is View.getOverlay() here
        }
        overlay = FrameLayout(this).apply {
            setBackgroundColor(0xCC000000.toInt())
            setPadding(32, 96, 16, 32)
            visibility = View.GONE
            addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            addView(close, FrameLayout.LayoutParams(closeSize, closeSize, Gravity.TOP or Gravity.END))
        }
        getSystemService(WindowManager::class.java).addView(
            overlay,
            LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                // Touchable for the close button and scrolling; touches outside the bar still reach the app below.
                LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP }
        )
        audio.addOnModeChangedListener(mainExecutor, modeListener)
        onMode(audio.mode)
        // After a reboot the helper is gone; start it now so the first call does not wait for it.
        if (AdbSelf.hasIdentity(this)) Thread {
            try { Log.i("CallTranslate", AdbSelf.startHelper(this)) } catch (e: Exception) { Log.w("CallTranslate", "helper start: ${e.message}") }
        }.start()
    }

    // MODE_IN_CALL = phone call, MODE_IN_COMMUNICATION = internet call (WhatsApp and similar apps).
    private fun inCall(mode: Int) = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION

    private fun onMode(mode: Int) = if (inCall(mode)) start() else stop()

    private fun start() {
        if (worker != null || loading) return
        overlay.visibility = View.VISIBLE
        val m = model ?: return loadModelThenStart()
        val key = try { hexToBytes(AdbSelf.helperKey(this)) } catch (e: IllegalArgumentException) {
            helperKeyFile(filesDir).delete() // a new one is made, and the helper restarted with it
            return show("Helper key was broken and is replaced. Hang up and call again.")
        }
        lines.clear()
        partial = ""
        show("Connecting to the call audio…")
        val rec = Recognizer(m, 16000f)
        worker = Thread { listen(rec, key) }.apply { start() }
    }

    /** Worker thread: helper socket -> Vosk. Results go to the main thread. Owns and closes [rec]. */
    private fun listen(rec: Recognizer, key: ByteArray) {
        val me = Thread.currentThread()
        try {
            val conn = try {
                openCallAudio(key)
            } catch (e: java.net.ConnectException) {
                if (!AdbSelf.hasIdentity(this)) throw IllegalStateException("Helper not running. Pair the phone in Call Translate (step 3) or run start-helper.sh on the PC.")
                main.post { if (worker === me) show("Starting the helper…") }
                AdbSelf.startHelper(this)
                openCallAudio(key)
            }
            conn.use { s ->
                socket = s
                if (worker !== me) return // stop() ran while connecting
                main.post { if (worker === me) show("Listening…") }
                Log.i("CallTranslate", "listening started")
                val buf = ByteArray(3200) // 0.1 s of 16 kHz 16-bit mono
                val input = s.getInputStream()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (rec.acceptWaveForm(buf, n)) post(me, rec.result, final = true)
                    else post(me, rec.partialResult, final = false)
                }
                post(me, rec.finalResult, final = true)
            }
        } catch (e: Exception) {
            // stop() closes the socket to end this thread; only report failures while still wanted.
            main.post { if (worker === me) show("No call audio: ${e.message}") }
        } finally {
            rec.close()
            // The helper ended the stream by itself (call over, or call type changed): allow a new start.
            main.post { if (worker === me) worker = null }
        }
    }

    private fun post(from: Thread, json: String, final: Boolean) =
        main.post { if (worker === from) if (final) onResult(json) else onPartialResult(json) }

    // Loaded on the first call, not at service start: the user may enable the service before the download ends.
    private fun loadModelThenStart() {
        val dir = voskModelDir(filesDir)
        if (!dir.isDirectory) return show("Speech model missing. Open Call Translate and download it.")
        loading = true
        show("Loading speech model…")
        Thread {
            val loaded = try { Model(dir.path) } catch (e: Exception) { null } // slow: seconds for the big model
            main.post {
                loading = false
                when {
                    loaded == null -> show("Speech model is broken. Clear app data and download again.")
                    inCall(audio.mode) -> { model = loaded; start() }
                    else -> loaded.close() // call ended while loading
                }
            }
        }.start()
    }

    private fun stop() {
        worker = null // from here on, results still queued from the worker are ignored
        socket?.close() // ends the worker's blocking read; the worker then closes its recognizer
        socket = null
        model?.close() // free ~1 GB between calls (Vosk keeps it alive until the worker's recognizer is closed)
        model = null
        if (!::overlay.isInitialized) return
        // Called on every window event outside calls too, so it only redraws and never re-opens a closed bar.
        partial = ""
        if (lines.isEmpty()) overlay.visibility = View.GONE else render() // keep the translation after the call
    }

    private fun show(message: String) {
        // Follow new text only if the user is at the bottom, not while they scroll back to read.
        val atBottom = !scroll.canScrollVertically(1)
        text.text = message
        if (atBottom) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun render() {
        val live = if (partial.isBlank()) emptyList() else listOf("… $partial")
        show((lines + live).joinToString("\n"))
    }

    private fun addLine(line: String) {
        lines.addLast(line)
        while (lines.size > 500) lines.removeFirst() // shortcut: caps memory for very long calls; older lines are dropped
        render()
    }

    private fun onPartialResult(hypothesis: String) {
        partial = JSONObject(hypothesis).optString("partial")
        render()
    }

    private fun onResult(hypothesis: String) {
        val german = JSONObject(hypothesis).optString("text")
        Log.i("CallTranslate", "result: '$german'")
        partial = ""
        if (german.isBlank()) return render()
        translator.translate(german)
            .addOnSuccessListener { addLine(it) }
            .addOnFailureListener { addLine("[not translated] $german") }
    }

    // Samsung freezes the idle app, and a frozen app misses the audio-mode callback. An accessibility
    // event (the dialer or WhatsApp opening its call screen) unfreezes it, so check the mode here too.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (::audio.isInitialized) onMode(audio.mode)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (::audio.isInitialized) audio.removeOnModeChangedListener(modeListener)
        stop()
        translator.close()
        if (::overlay.isInitialized) getSystemService(WindowManager::class.java).removeView(overlay)
        super.onDestroy()
    }
}
