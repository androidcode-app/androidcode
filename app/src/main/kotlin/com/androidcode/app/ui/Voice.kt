package com.androidcode.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.androidcode.app.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object VoiceLanguages {
    val all = listOf(
        "en-US", "en-GB", "ar-SA", "ar-EG", "ar-AE", "fr-FR", "es-ES", "es-MX", "de-DE", "it-IT", "pt-BR", "pt-PT", "ru-RU", "tr-TR",
        "fa-IR", "ur-PK", "hi-IN", "bn-IN", "id-ID", "ms-MY", "zh-CN", "zh-TW", "ja-JP", "ko-KR", "nl-NL", "pl-PL", "uk-UA",
        "sv-SE", "no-NO", "da-DK", "fi-FI", "el-GR", "he-IL", "th-TH", "vi-VN", "fil-PH", "ro-RO", "cs-CZ", "hu-HU", "sw-KE",
    )

    fun name(tag: String): String {
        val l = Locale.forLanguageTag(tag)
        val n = l.getDisplayName(Locale.ENGLISH)
        return n.ifBlank { tag }
    }

    fun short(tag: String) = tag.substringBefore('-').uppercase()
}

class Voice(private val context: Context, private val prefs: () -> Prefs) {
    var listening by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set
    var transcribing by mutableStateOf(false)
        private set
    var level by mutableFloatStateOf(0f)
        private set
    var partial by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)

    var onFinal: (String) -> Unit = {}
    var scope: CoroutineScope? = null

    val busy get() = listening || recording || transcribing

    private var recognizer: SpeechRecognizer? = null
    private var onDevice = true
    private var wanted = false
    private var language = "en-US"
    private var retries = 0
    private val checked = mutableMapOf<String, Boolean>()
    private val main = Handler(Looper.getMainLooper())

    private fun intent(lang: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
        putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
        if (Build.VERSION.SDK_INT >= 33) {
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
            putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
        }
    }

    private fun create(): SpeechRecognizer? {
        recognizer?.destroy()
        val r = if (onDevice && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else if (SpeechRecognizer.isRecognitionAvailable(context)) {
            onDevice = false
            SpeechRecognizer.createSpeechRecognizer(context)
        } else null
        r?.setRecognitionListener(listener)
        recognizer = r
        return r
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { listening = true; retries = 0 }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { level = 0f }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) partial = text
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() } ?: partial
            partial = ""
            if (text.isNotBlank()) onFinal(text.trim())
            if (wanted) recognizer?.startListening(intent(language)) else finish()
        }

        override fun onError(code: Int) {
            val heard = partial
            partial = ""
            if (heard.isNotBlank()) onFinal(heard.trim())
            if (!wanted) { finish(); return }
            when (code) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    recognizer?.startListening(intent(language))
                SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> {
                    if (++retries > 4) fail("Voice typing could not keep listening. Tap the mic to start again")
                    else main.postDelayed({ if (wanted) (create() ?: return@postDelayed fail("Voice typing is not available on this phone")).startListening(intent(language)) }, 350L * retries)
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_SERVER ->
                    if (onDevice && wanted) {
                        onDevice = false
                        checked[language] = false
                        create()?.startListening(intent(language)) ?: fail("Voice typing is not available on this phone")
                    } else fail(when (code) {
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "${VoiceLanguages.name(language)} is not available for voice typing on this phone"
                        else -> "Voice typing stopped (error $code)"
                    })
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail("AndroidCode needs the microphone permission")
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    fail("${VoiceLanguages.name(language)} needs the internet on this phone, or download it for offline use")
                else -> recognizer?.startListening(intent(language))
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun fail(message: String) {
        error = message
        finish()
    }

    private fun finish() {
        wanted = false
        listening = false
        level = 0f
    }

    private fun begin() {
        if (!wanted) return
        onDevice = checked[language] != false
        val r = create()
        if (r == null) { fail("No voice typing engine is installed"); return }
        listening = true
        r.startListening(intent(language))
    }

    fun startStandard(lang: String) {
        if (wanted) return
        error = null
        retries = 0
        language = lang
        wanted = true
        listening = true
        if (checked.containsKey(lang) || Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            begin()
            return
        }
        val probe = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
        if (probe == null) { checked[lang] = false; begin(); return }
        var done = false
        fun settle(support: android.speech.RecognitionSupport?) {
            if (done) return
            done = true
            val base = lang.substringBefore('-').lowercase()
            fun match(list: List<String>?) = list.orEmpty().any { it.equals(lang, true) || it.substringBefore('-').lowercase() == base }
            val installed = match(support?.installedOnDeviceLanguages)
            checked[lang] = installed
            if (!installed && (match(support?.supportedOnDeviceLanguages) || match(support?.pendingOnDeviceLanguages))) {
                runCatching { probe.triggerModelDownload(intent(lang)) }
                error = "Downloading ${VoiceLanguages.name(lang)} for offline voice typing. Until it finishes, the online engine is used."
            }
            main.postDelayed({ runCatching { probe.destroy() } }, 3000)
            begin()
        }
        runCatching {
            probe.checkRecognitionSupport(intent(lang), context.mainExecutor, object : android.speech.RecognitionSupportCallback {
                override fun onSupportResult(recognitionSupport: android.speech.RecognitionSupport) { settle(recognitionSupport) }
                override fun onError(error: Int) { settle(null) }
            })
        }.onFailure { settle(null) }
        main.postDelayed({ settle(null) }, 2500)
    }

    fun stopStandard() {
        wanted = false
        recognizer?.stopListening()
        if (partial.isBlank()) finish()
    }

    private var recorder: MediaRecorder? = null
    private var audio: File? = null
    private var meter: Job? = null
    private var job: Job? = null

    private fun ramblerFormat(): Triple<Int, Int, String> =
        if (prefs().ramblerProvider == "groq") Triple(MediaRecorder.OutputFormat.MPEG_4, MediaRecorder.AudioEncoder.AAC, "m4a")
        else Triple(MediaRecorder.OutputFormat.AAC_ADTS, MediaRecorder.AudioEncoder.AAC, "aac")

    fun startRambler() {
        if (busy) return
        error = null
        val p = prefs()
        val key = if (p.ramblerProvider == "groq") p.groqKey else p.geminiKey
        if (key.isBlank()) {
            error = "Rambler needs your free ${if (p.ramblerProvider == "groq") "Groq" else "Google AI Studio"} API key. Add it in Settings > Voice typing"
            return
        }
        val (format, encoder, ext) = ramblerFormat()
        val file = File(context.cacheDir, "voice/rambler-${System.currentTimeMillis()}.$ext").apply { parentFile?.mkdirs() }
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            r.setOutputFormat(format)
            r.setAudioEncoder(encoder)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(16_000)
            r.setAudioEncodingBitRate(48_000)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            runCatching { r.release() }
            error = "Could not start the microphone: ${e.message}"
            return
        }
        recorder = r
        audio = file
        recording = true
        meter = scope?.launch {
            while (recording) {
                level = (runCatching { r.maxAmplitude }.getOrDefault(0) / 12000f).coerceIn(0f, 1f)
                delay(80)
            }
        }
    }

    fun stopRambler() {
        val r = recorder ?: return
        val file = audio
        recorder = null
        recording = false
        level = 0f
        meter?.cancel()
        val ok = runCatching { r.stop() }.isSuccess
        runCatching { r.release() }
        if (!ok || file == null || file.length() < 1200) {
            file?.delete()
            error = "Nothing was recorded. Hold on a moment longer and try again"
            return
        }
        transcribing = true
        job = scope?.launch {
            try {
                val text = withContext(Dispatchers.IO) { transcribe(file) }
                if (text.isNotBlank()) onFinal(text.trim()) else error = "No speech was found in the recording"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                transcribing = false
                file.delete()
            }
        }
    }

    fun cancel() {
        job?.cancel()
        transcribing = false
        if (recording) {
            recorder?.let { runCatching { it.stop() }; runCatching { it.release() } }
            recorder = null
            recording = false
            audio?.delete()
        }
        if (listening) stopStandard()
    }

    private fun transcribe(file: File): String {
        val p = prefs()
        var last: Exception? = null
        repeat(3) { attempt ->
            try {
                return if (p.ramblerProvider == "groq") groq(file, p) else gemini(file, p)
            } catch (e: Exception) {
                last = e
                if (e.message?.contains("API key", true) == true || e.message?.contains("401") == true || e.message?.contains("403") == true) throw e
                Thread.sleep(800L * (attempt + 1))
            }
        }
        throw last ?: IllegalStateException("Transcription failed")
    }

    private fun gemini(file: File, p: Prefs): String {
        val model = p.geminiModel.ifBlank { DEFAULT_GEMINI }
        val prompt = "Transcribe the speech in this audio. Write it in the language or languages actually spoken, in their own script, " +
            "mixing languages exactly where the speaker mixes them. Remove filler sounds like um and uh, keep only the final version " +
            "when the speaker corrects themself, and add natural punctuation. Do not translate, summarize, answer or add anything. " +
            "Output only the transcript."
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/aac")
                    .put("data", android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)))))))
            .put("generationConfig", JSONObject().put("temperature", 0))
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 90_000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", p.geminiKey.trim())
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text.take(300))
                error(if (code == 400 && msg.contains("API key", true)) "Google rejected the API key. Check it in Settings > Voice typing" else "Gemini: $msg ($code)")
            }
            val parts = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                ?: return ""
            return (0 until parts.length()).joinToString("") { parts.optJSONObject(it)?.optString("text").orEmpty() }
        } finally {
            c.disconnect()
        }
    }

    private fun groq(file: File, p: Prefs): String {
        val boundary = "----AndroidCode${System.currentTimeMillis()}"
        val c = URL("https://api.groq.com/openai/v1/audio/transcriptions").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 90_000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Authorization", "Bearer ${p.groqKey.trim()}")
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        try {
            DataOutputStream(c.outputStream).use { out ->
                fun field(name: String, value: String) {
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n")
                    out.write(value.toByteArray())
                    out.writeBytes("\r\n")
                }
                field("model", p.groqModel.ifBlank { DEFAULT_GROQ })
                field("response_format", "text")
                field("temperature", "0")
                out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\nContent-Type: audio/mp4\r\n\r\n")
                out.write(file.readBytes())
                out.writeBytes("\r\n--$boundary--\r\n")
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text.take(300))
                error(if (code == 401) "Groq rejected the API key. Check it in Settings > Voice typing" else "Groq: $msg ($code)")
            }
            return text
        } finally {
            c.disconnect()
        }
    }

    fun release() {
        cancel()
        recognizer?.destroy()
        recognizer = null
        finish()
    }

    companion object {
        const val DEFAULT_GEMINI = "gemini-2.5-flash"
        const val DEFAULT_GROQ = "whisper-large-v3"
        fun granted(context: Context) = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}

class VoiceControl(val voice: Voice, val tap: () -> Unit, val startIn: (String) -> Unit)

@Composable
fun rememberVoice(prefs: () -> Prefs, setLanguage: (String) -> Unit, onFinal: (String) -> Unit): VoiceControl {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onFinal)
    val scope = rememberCoroutineScope()
    val voice = remember { Voice(context.applicationContext, prefs) }
    voice.onFinal = { latest(it) }
    voice.scope = scope
    DisposableEffect(Unit) { onDispose { voice.release() } }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pending?.invoke() else voice.error = "AndroidCode needs the microphone permission for voice typing"
        pending = null
    }
    fun withMic(block: () -> Unit) {
        if (Voice.granted(context)) block() else { pending = block; ask.launch(Manifest.permission.RECORD_AUDIO) }
    }
    val startIn: (String) -> Unit = { lang ->
        setLanguage(lang)
        if (voice.listening) voice.stopStandard()
    }
    val tap: () -> Unit = {
        val p = prefs()
        when {
            voice.transcribing -> voice.cancel()
            p.voiceMode == "rambler" -> if (voice.recording) voice.stopRambler() else withMic { voice.startRambler() }
            voice.listening -> voice.stopStandard()
            else -> withMic { voice.startStandard(p.voiceLanguage.ifBlank { p.voiceLangs.firstOrNull() ?: "en-US" }) }
        }
    }
    return VoiceControl(voice, tap, startIn)
}
