package com.zero.agent.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import com.zero.agent.termux.ZeroTermuxBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Real offline Piper TTS runner via Termux, with automatic fallback to
 * Android's native TextToSpeech when Termux/Piper is not installed yet.
 */
object ZeroPiperTts {

    const val PREF_PIPER_MODEL = "piper_model_path"
    const val DEFAULT_MODEL_PATH = "~/.local/share/piper/en_US-lessac-medium.onnx"
    private const val PREFS_NAME = "zero_prefs"

    @Volatile
    private var androidTts: TextToSpeech? = null

    @Volatile
    private var androidTtsReady: Boolean = false

    fun speak(
        context: Context,
        rawText: String,
        usePiperIfAvailable: Boolean = true,
        onStatus: (String) -> Unit = {}
    ) {
        val cleanText = cleanForSpeech(rawText)
        if (cleanText.isBlank()) return

        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val modelPath = prefs.getString(PREF_PIPER_MODEL, DEFAULT_MODEL_PATH)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL_PATH

        if (usePiperIfAvailable &&
            !ZeroTermuxBridge.externalAppsBlocked &&
            ZeroTermuxBridge.isTermuxInstalled(appCtx) &&
            ZeroTermuxBridge.hasRunCommandPermission(appCtx)
        ) {
            CoroutineScope(Dispatchers.IO).launch {
                val safeText = cleanText.replace("'", "'\"'\"'")
                val outWav = "\$HOME/.zero_tts.wav"
                val cmd = """
                    if command -v piper >/dev/null 2>&1 && [ -f $modelPath ]; then
                      printf '%s\n' '$safeText' | piper --model $modelPath --output_file "$outWav" >/dev/null 2>&1 && \
                      if command -v termux-media-player >/dev/null 2>&1; then
                        termux-media-player play "$outWav" >/dev/null 2>&1
                      elif command -v mpv >/dev/null 2>&1; then
                        mpv --no-video "$outWav" >/dev/null 2>&1
                      elif command -v play >/dev/null 2>&1; then
                        play -q "$outWav" >/dev/null 2>&1
                      else
                        exit 2
                      fi
                    else
                      exit 127
                    fi
                """.trimIndent()

                val res = ZeroTermuxBridge.runCommand(
                    context = appCtx,
                    command = cmd,
                    timeoutMs = 30_000L
                )
                if (res.ok) {
                    onStatus("Speaking (Piper TTS)")
                } else {
                    // Honest fallback to native Android TTS if Piper binary/model/player isn't installed yet.
                    onStatus("Speaking (Android TTS fallback)")
                    speakWithAndroidTts(appCtx, cleanText)
                }
            }
        } else {
            onStatus("Speaking (Android TTS)")
            speakWithAndroidTts(appCtx, cleanText)
        }
    }

    private fun speakWithAndroidTts(context: Context, text: String) {
        val current = androidTts
        if (current != null && androidTtsReady) {
            current.speak(text, TextToSpeech.QUEUE_FLUSH, null, "zero_tts_${System.currentTimeMillis()}")
            return
        }
        androidTts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                androidTtsReady = true
                androidTts?.language = Locale.getDefault()
                androidTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "zero_tts_${System.currentTimeMillis()}")
            }
        }
    }

    fun stop(context: Context) {
        runCatching { androidTts?.stop() }
        val appCtx = context.applicationContext
        if (ZeroTermuxBridge.isTermuxInstalled(appCtx) &&
            ZeroTermuxBridge.hasRunCommandPermission(appCtx)
        ) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    ZeroTermuxBridge.runCommand(
                        context = appCtx,
                        command = "command -v termux-media-player >/dev/null 2>&1 && termux-media-player stop >/dev/null 2>&1 || true",
                        timeoutMs = 5_000L
                    )
                }
            }
        }
    }

    private fun cleanForSpeech(text: String): String {
        return text
            .replace(Regex("```[\\s\\S]*?```"), " code block ")
            .replace(Regex("[*_`#>\\[\\]]"), " ")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(800)
    }

    /**
     * Real one-shot Termux installer command for Piper TTS + English Lessac medium voice.
     * Downloads the official voice model from Hugging Face into ~/.local/share/piper/.
     * Note: Runs in background via ZeroTermuxBridge with live progress updates.
     */
    fun buildInstallCommand(
        modelPath: String = DEFAULT_MODEL_PATH,
        modelUrl: String = "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx",
        configUrl: String = "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx.json"
    ): String {
        val dir = modelPath.substringBeforeLast("/", "~/.local/share/piper")
        return """
            set -e
            echo "Updating Termux packages..."
            pkg update -y && pkg install -y curl python mpv
            echo "Installing piper-tts via pip..."
            python3 -m pip install --upgrade pip || true
            python3 -m pip install --no-cache-dir piper-tts || true
            mkdir -p $dir
            echo "Downloading Piper voice model (~63 MB)..."
            curl -fL "$modelUrl" -o $modelPath
            curl -fL "$configUrl" -o $modelPath.json
            echo "Verifying Piper install..."
            if command -v piper >/dev/null 2>&1; then
              echo "Piper ready: $(command -v piper)"
            else
              echo "WARN: piper binary not found on PATH (check bionic/proot compatibility if pip wheel failed)."
              exit 2
            fi
        """.trimIndent()
    }
}
