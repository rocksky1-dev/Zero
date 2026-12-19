package com.zero.agent.terminal

import android.content.Context
import com.zero.agent.termux.TermuxResult
import com.zero.agent.termux.ZeroTermuxBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Runs commands directly inside Zero's own standalone filesDir/usr shell
 * via native ProcessBuilder — zero external Termux app needed.
 * Streams output live into ZeroTermuxBridge.terminalState so the collapsible
 * mini terminal works seamlessly.
 */
object ZeroLocalShell {

    private val mutex = Mutex()
    private var lastCmd: String = ""
    private var lastCmdTimeMs: Long = 0L

    suspend fun runCommand(
        context: Context,
        command: String,
        timeoutMs: Long = 180_000L,
        onLiveLine: (String) -> Unit = {}
    ): TermuxResult = withContext(Dispatchers.IO) {
        runCatching {
            val readlineLib = File(ZeroLocalEnv.getPrefixDir(context), "lib/libreadline.so.8")
            if (readlineLib.exists() && readlineLib.length() in 1..256L) {
                ZeroLocalEnv.repairBrokenSymlinks(context)
            }
        }
        val shell = ZeroLocalEnv.getShellBinary(context)
        if (!shell.exists() || !shell.canExecute()) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -1,
                errMsg = "Zero's built-in Linux shell is not installed yet. Tap the Terminal icon in Zero's top bar to install it."
            )
        }

        val normalized = command.trim()
        val now = System.currentTimeMillis()
        if (normalized == lastCmd && (now - lastCmdTimeMs) < 8_000L) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -2,
                errMsg = "Skipped duplicate command (already just ran)."
            )
        }
        if (!mutex.tryLock()) {
            return@withContext TermuxResult(
                ok = false,
                stdout = "",
                stderr = "",
                exitCode = -3,
                errMsg = "Another built-in shell command is still running. Wait for it to finish."
            )
        }

        lastCmd = normalized
        lastCmdTimeMs = now
        ZeroTermuxBridge.publishTerminalStart(normalized)

        val outBuf = StringBuilder()
        var proc: Process? = null
        try {
            val pb = ProcessBuilder(shell.absolutePath, "-c", normalized)
                .directory(ZeroLocalEnv.getHomeDir(context))
                .redirectErrorStream(true)
            pb.environment().putAll(ZeroLocalEnv.buildEnv(context))
            proc = pb.start()

            val finished = withTimeoutOrNull(timeoutMs) {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val safe = line.orEmpty()
                        if (outBuf.length < 16_000) {
                            outBuf.appendLine(safe)
                        }
                        ZeroTermuxBridge.publishTerminalLine(safe)
                        onLiveLine(safe)
                    }
                }
                proc.waitFor()
            }

            if (finished == null) {
                runCatching { proc.destroyForcibly() }
                ZeroTermuxBridge.publishTerminalEnd(-1)
                return@withContext TermuxResult(
                    ok = false,
                    stdout = outBuf.toString().trim(),
                    stderr = "",
                    exitCode = -1,
                    errMsg = "Command timed out after ${timeoutMs / 1000}s."
                )
            }

            ZeroTermuxBridge.publishTerminalEnd(finished)
            TermuxResult(
                ok = (finished == 0),
                stdout = outBuf.toString().trim(),
                stderr = "",
                exitCode = finished
            )
        } catch (e: Exception) {
            runCatching { proc?.destroyForcibly() }
            ZeroTermuxBridge.publishTerminalEnd(-1)
            TermuxResult(
                ok = false,
                stdout = outBuf.toString().trim(),
                stderr = "",
                exitCode = -1,
                errMsg = e.message ?: "Built-in shell execution failed."
            )
        } finally {
            runCatching { proc?.waitFor(100, TimeUnit.MILLISECONDS) }
            if (mutex.isLocked) mutex.unlock()
        }
    }
}
