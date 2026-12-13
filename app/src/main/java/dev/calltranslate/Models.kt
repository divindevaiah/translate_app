package dev.calltranslate

import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.io.InputStream
import java.net.URL
import java.util.zip.ZipInputStream

// shortcut: big "telephony" model without its rescoring parts (~0.8 GB on disk); back to vosk-model-small-de-0.15 if it still runs out of memory.
const val VOSK_MODEL = "vosk-model-de-0.21"
const val VOSK_URL = "https://alphacephei.com/vosk/models/$VOSK_MODEL.zip"

fun voskModelDir(filesDir: File) = File(filesDir, VOSK_MODEL)

fun newTranslator(): Translator = Translation.getClient(
    TranslatorOptions.Builder()
        .setSourceLanguage(TranslateLanguage.GERMAN)
        .setTargetLanguage(TranslateLanguage.ENGLISH)
        .build()
)

/** Downloads and extracts the Vosk model. Extracts to a temp dir first, so a broken download never looks complete. */
fun downloadVoskModel(filesDir: File) {
    val tmp = File(filesDir, "tmp").apply { deleteRecursively(); mkdirs() }
    URL(VOSK_URL).openStream().use { unzip(it, tmp) }
    // Optional rescoring parts need >3 GB RAM; the phone's low-memory killer stops the app while loading them.
    File(tmp, "$VOSK_MODEL/rescore").deleteRecursively()
    File(tmp, "$VOSK_MODEL/rnnlm").deleteRecursively()
    check(File(tmp, VOSK_MODEL).renameTo(voskModelDir(filesDir))) { "Model folder missing in zip" }
    tmp.deleteRecursively()
}

/** Extracts a zip into [dest]. Rejects entries that point outside [dest] (zip slip). */
fun unzip(input: InputStream, dest: File) {
    val root = dest.canonicalFile
    ZipInputStream(input.buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val out = File(root, entry.name).canonicalFile
            require(out.path.startsWith(root.path + File.separator)) { "Bad zip entry: ${entry.name}" }
            if (entry.isDirectory) {
                out.mkdirs()
            } else {
                out.parentFile!!.mkdirs()
                out.outputStream().use { zip.copyTo(it) }
            }
        }
    }
}
