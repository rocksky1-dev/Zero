package com.zero.agent.termux

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TermuxTerminalState(
    val isVisible: Boolean = false,
    val isRunning: Boolean = false,
    val command: String = "",
    val lines: List<String> = emptyList(),
    val lastExitCode: Int? = null
)

data class TermuxResult(
    val ok: Boolean,
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val errCode: Int = 0,
    val errMsg: String = ""
) {
    fun toJson(commandSummary: String? = null, liveLines: List<String> = emptyList()): JSONObject {
        return JSONObject().apply {
            put("ok", ok)
            put("runner", "termux_background")
            if (!commandSummary.isNullOrBlank()) put("command", commandSummary)
            put("exit_code", exitCode)
            if (stdout.isNotBlank()) put("stdout", stdout.take(12_000))
            if (stderr.isNotBlank()) put("stderr", stderr.take(6_000))
            if (errCode != 0) put("termux_err_code", errCode)
            if (errMsg.isNotBlank()) put("error", errMsg)
            if (liveLines.isNotEmpty()) put("live_tail", liveLines.takeLast(20).joinToString("\n"))
        }
    }
}

object ZeroTermuxBridge {

    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val TERMUX_RUN_COMMAND_ACTION = "com.termux.RUN_COMMAND"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    const val TERMUX_HOME = "/data/data/com.termux/files/home"
    const val EXTRA_REQUEST_ID = "zero_termux_request_id"

    private const val SETUP_HINT =
        "In Termux, enable external apps once: mkdir -p ~/.termux && echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings"

    private val pending = ConcurrentHashMap<String, CompletableDeferred<TermuxResult>>()
    @Volatile var externalAppsBlocked: Boolean = false
    private val commandMutex = Mutex()
    private var lastCommandText: String = ""
    private var lastCommandTimeMs: Long = 0L

    private val _terminalState = MutableStateFlow(TermuxTerminalState())
    val terminalState = _terminalState.asStateFlow()


    fun publishTerminalStart(cmd: String) {
        _terminalState.value = TermuxTerminalState(
            isVisible = true,
            isRunning = true,
            command = cmd.take(180),
            lines = listOf("$ ${cmd.take(140)}"),
            lastExitCode = null
        )
    }

    fun publishTerminalLine(line: String) {
        appendTerminalLine(line)
    }

    fun publishTerminalEnd(exitCode: Int) {
        _terminalState.value = _terminalState.value.copy(isRunning = false, lastExitCode = exitCode)
    }

    fun hideTerminal() {
        _terminalState.value = _terminalState.value.copy(isVisible = false)
    }

    fun clearTerminal() {
        _terminalState.value = TermuxTerminalState(isVisible = false)
    }

    private fun appendTerminalLine(line: String) {
        val cur = _terminalState.value
        val updated = (cur.lines + line).takeLast(120)
        _terminalState.value = cur.copy(isVisible = true, lines = updated)
    }

    fun isTermuxInstalled(context: Context): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    TERMUX_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)
    }

    fun hasRunCommandPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, PERMISSION_RUN_COMMAND) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun completeRequest(requestId: String, result: TermuxResult) {
        pending.remove(requestId)?.complete(result)
    }

    suspend fun runCommand(
        context: Context,
        command: String,
        workdir: String = TERMUX_HOME,
        timeoutMs: Long = 300_000L,
        onLiveLine: (String) -> Unit = {}
    ): TermuxResult = withContext(Dispatchers.IO) {
        if (!isTermuxInstalled(context)) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -1,
                errMsg = "Termux is not installed on this device. Install Termux (F-Droid or GitHub release) to run native Python, FFmpeg, sound, coding, and bash tasks in the background."
            )
        }
        if (!hasRunCommandPermission(context)) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -1,
                errMsg = "Termux RUN_COMMAND permission is not granted yet. Open Android Settings > Apps > Zero > Permissions and allow 'Run commands in Termux environment'."
            )
        }

        val normalizedCmd = command.trim()
        val nowMs = System.currentTimeMillis()
        if (normalizedCmd == lastCommandText && (nowMs - lastCommandTimeMs) < 12_000L) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -2,
                errMsg = "Skipped duplicate command (already just executed/running). Wait a moment before retrying."
            )
        }
        if (!commandMutex.tryLock()) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -3,
                errMsg = "Another Termux command is already running in the background. Wait for it to finish (prevents dpkg lock)."
            )
        }
        lastCommandText = normalizedCmd
        lastCommandTimeMs = nowMs
        _terminalState.value = TermuxTerminalState(
            isVisible = true,
            isRunning = true,
            command = normalizedCmd.take(180),
            lines = listOf("$ ${normalizedCmd.take(140)}"),
            lastExitCode = null
        )

        val requestId = UUID.randomUUID().toString()
        val token = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<TermuxResult>()
        pending[requestId] = deferred

        val liveLines = mutableListOf<String>()
        var serverSocket: ServerSocket? = null
        var serverJob: Job? = null

        try {
            // One-shot localhost loopback stream receiver for live stdout/stderr updates.
            serverSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
            val port = serverSocket.localPort
            serverJob = CoroutineScope(Dispatchers.IO).launch {
                val sock = serverSocket ?: return@launch
                while (!sock.isClosed) {
                    val client = try {
                        sock.accept()
                    } catch (_: SocketException) {
                        break
                    } catch (_: Exception) {
                        break
                    }
                    runCatching {
                        client.soTimeout = 2000
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        val requestLine = reader.readLine() ?: ""
                        var contentLength = 0
                        var line: String?
                        while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                            if (line!!.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line!!.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (requestLine.contains("token=$token") && contentLength in 1..16_384) {
                            val buf = CharArray(contentLength)
                            val read = reader.read(buf, 0, contentLength)
                            if (read > 0) {
                                val text = String(buf, 0, read).trim()
                                if (text.isNotEmpty()) {
                                    synchronized(liveLines) {
                                        if (liveLines.size >= 200) liveLines.removeAt(0)
                                        liveLines.add(text)
                                    }
                                    appendTerminalLine(text)
                                    onLiveLine(text)
                                }
                            }
                        }
                        client.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".toByteArray()
                        )
                        client.getOutputStream().flush()
                        client.close()
                    }
                }
            }

            // Wrap user command to tee live line-by-line progress back to Zero's localhost port.
            val wrappedScript = buildStreamingScript(command, port, token)

            val resultIntent = Intent(context, ZeroTermuxResultReceiver::class.java).apply {
                putExtra(EXTRA_REQUEST_ID, requestId)
            }
            val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val resultPendingIntent = PendingIntent.getBroadcast(
                context,
                requestId.hashCode(),
                resultIntent,
                pendingFlags
            )

            val termuxIntent = Intent().apply {
                setClassName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
                action = TERMUX_RUN_COMMAND_ACTION
                putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", wrappedScript))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", workdir)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", resultPendingIntent)
            }

            onLiveLine("Starting in Termux…")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(termuxIntent)
            } else {
                context.startService(termuxIntent)
            }

            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: TermuxResult(
                    ok = false,
                    stdout = synchronized(liveLines) { liveLines.joinToString("\n") },
                    stderr = "",
                    exitCode = -1,
                    errMsg = "Termux command timed out after ${timeoutMs / 1000}s. Check if allow-external-apps is enabled: $SETUP_HINT"
                )

            _terminalState.value = _terminalState.value.copy(isRunning = false, lastExitCode = result.exitCode)
            if (result.ok) {
                externalAppsBlocked = false
            } else if (result.errCode == 2 || result.errMsg.contains("allow-external-apps", ignoreCase = true)) {
                externalAppsBlocked = true
                return@withContext result.copy(errMsg = "${result.errMsg}\n$SETUP_HINT")
            }
            return@withContext result
        } catch (e: Exception) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -1,
                errMsg = "Failed to launch Termux command: ${e.message}. $SETUP_HINT"
            )
        } finally {
            pending.remove(requestId)
            serverJob?.cancel()
            runCatching { serverSocket?.close() }
            val cur = _terminalState.value
            _terminalState.value = cur.copy(isRunning = false)
            if (commandMutex.isLocked) commandMutex.unlock()
        }
    }

    /**
     * Runs [rawCommand] inside Termux and streams each stdout/stderr line live
     * to Zero's localhost loopback port while preserving the original exit code.
     */
    private fun buildStreamingScript(rawCommand: String, port: Int, token: String): String {
        val url = "http://127.0.0.1:$port/log?token=$token"
        val escapedCmd = rawCommand.replace("'", "'\"'\"'")
        return """
            _zero_send() {
              if command -v curl >/dev/null 2>&1; then
                curl -sS -m 1 -X POST --data-binary "${'$'}1" "$url" >/dev/null 2>&1 || true
              fi
            }
            ( eval '$escapedCmd' ) 2>&1 | while IFS= read -r _zero_line || [ -n "${'$'}_zero_line" ]; do
              printf '%s\n' "${'$'}_zero_line"
              _zero_send "${'$'}_zero_line"
            done
            exit ${'$'}{PIPESTATUS[0]}
        """.trimIndent()
    }
}
