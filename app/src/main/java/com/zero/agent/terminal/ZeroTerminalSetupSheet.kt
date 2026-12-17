package com.zero.agent.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val TermWarmBg = Color(0xFFF6F6F2)
private val TermCard = Color(0xFFFFFFFF)
private val TermCharcoal = Color(0xFF1E1E1C)
private val TermMuted = Color(0xFF7A7974)
private val TermOrange = Color(0xFFFF5A36)
private val TermBorder = Color(0xFFE5E4DE)
private val TermGreen = Color(0xFF28B463)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZeroTerminalSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val envState by ZeroLocalEnv.state.collectAsState()

    var bootstrapUrl by remember { mutableStateOf(ZeroLocalEnv.DEFAULT_BOOTSTRAP_URL) }
    var commandInput by remember { mutableStateOf("uname -a && ls -la") }
    var outputLog by remember { mutableStateOf("") }
    var runningCmd by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        ZeroLocalEnv.refreshState(context)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = TermWarmBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Zero Native Terminal", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TermCharcoal)
                    Text(
                        text = if (envState.isInstalled) "Standalone shell ready (no Termux needed)" else "Install one-time ARM64 Linux bootstrap",
                        fontSize = 12.sp,
                        color = if (envState.isInstalled) TermGreen else TermMuted
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = TermCharcoal)
                }
            }

            if (!envState.isInstalled || envState.isInstalling) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(TermCard)
                        .border(1.dp, TermBorder, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = bootstrapUrl,
                        onValueChange = { bootstrapUrl = it },
                        label = { Text("Bootstrap ZIP URL (HTTPS)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (envState.isInstalling) {
                        LinearProgressIndicator(
                            progress = { envState.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                            color = TermOrange,
                            trackColor = Color(0xFFFFEFEA)
                        )
                        Text(envState.statusText, fontSize = 12.sp, color = TermCharcoal)
                    }
                    envState.errorText?.let { err ->
                        Text(err, fontSize = 12.sp, color = Color(0xFFC0392B))
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                ZeroLocalEnv.installFromUrl(context, bootstrapUrl)
                            }
                        },
                        enabled = !envState.isInstalling,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = TermOrange)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (envState.isInstalling) "Installing…" else "Install Standalone Terminal")
                    }
                }
            } else {
                OutlinedTextField(
                    value = commandInput,
                    onValueChange = { commandInput = it },
                    label = { Text("Run command natively") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val cmd = commandInput.trim()
                        if (cmd.isEmpty() || runningCmd) return@Button
                        runningCmd = true
                        outputLog = "$ $cmd\n"
                        scope.launch {
                            val res = ZeroLocalShell.runCommand(context, cmd) { line ->
                                outputLog += "$line\n"
                            }
                            if (!res.ok && res.errMsg.isNotBlank()) {
                                outputLog += "ERR: ${res.errMsg}\n"
                            }
                            outputLog += "[exit ${res.exitCode}]\n"
                            runningCmd = false
                        }
                    },
                    enabled = !runningCmd,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = TermCharcoal)
                ) {
                    Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (runningCmd) "Running…" else "Execute")
                }

                if (outputLog.isNotBlank()) {
                    Text(
                        text = outputLog.trimEnd(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color(0xFFE6E5DF),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 100.dp, max = 260.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF141412))
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }
            }
        }
    }
}
