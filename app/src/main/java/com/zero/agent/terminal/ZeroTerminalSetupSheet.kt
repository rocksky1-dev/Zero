package com.zero.agent.terminal

import android.app.Activity
import android.view.WindowManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// AntiGem-inspired dark surface palette accented with Zero Coral-Orange
private val AgDarkBg = Color(0xFF111116)
private val AgCardBg = Color(0xFF191920)
private val AgBorder = Color(0xFF282832)
private val AgTextPrimary = Color(0xFFF5F5F7)
private val AgTextMuted = Color(0xFF8E8E98)
private val ZeroOrange = Color(0xFFFF5A36)
private val ZeroOrangeGlow = Color(0x33FF5A36)
private val ZeroGreen = Color(0xFF2ECC71)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZeroTerminalSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val envState by ZeroLocalEnv.state.collectAsState()

    var commandInput by remember { mutableStateOf("uname -a && ls -la") }
    var outputLog by remember { mutableStateOf("") }
    var runningCmd by remember { mutableStateOf(false) }
    var showInstaller by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    val installLogScroll = rememberScrollState()

    // Keep screen awake while installing (just like AntiGem)
    DisposableEffect(envState.isInstalling) {
        val window = (context as? Activity)?.window
        if (envState.isInstalling) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(Unit) {
        ZeroLocalEnv.refreshState(context)
    }

    LaunchedEffect(envState.logs.size) {
        installLogScroll.animateScrollTo(installLogScroll.maxValue)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = AgDarkBg,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF3A3A46))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "LINUX ENVIRONMENT",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.2.sp,
                    color = AgTextMuted
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = AgTextMuted)
                }
            }

            if (!envState.isInstalled || envState.isInstalling || showInstaller) {
                // Glowing circular terminal emblem with orange arc
                val inf = rememberInfiniteTransition(label = "ring")
                val spin by inf.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
                    label = "spin"
                )

                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(92.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(listOf(ZeroOrangeGlow, Color.Transparent))
                        )
                        drawCircle(
                            color = AgBorder,
                            style = Stroke(width = 3.dp.toPx())
                        )
                        if (envState.isInstalling) {
                            drawArc(
                                color = ZeroOrange,
                                startAngle = spin,
                                sweepAngle = 85f,
                                useCenter = false,
                                style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
                            )
                        } else if (envState.isInstalled && envState.isFullRootfs) {
                            drawCircle(
                                color = ZeroGreen,
                                style = Stroke(width = 3.dp.toPx())
                            )
                        } else {
                            drawArc(
                                color = ZeroOrange,
                                startAngle = -90f,
                                sweepAngle = 110f,
                                useCenter = false,
                                style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF231815))
                            .border(1.dp, ZeroOrange.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Terminal,
                            contentDescription = null,
                            tint = ZeroOrange,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (envState.isInstalling) "Installing" else "Zero-Terminal",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = AgTextPrimary
                    )
                    Text(
                        text = if (envState.isInstalling) {
                            "This takes a few minutes. Keep Zero open: the screen stays on until it's done."
                        } else {
                            "Download the full standalone Linux environment (~380 MB) with bash, git, and build tools."
                        },
                        fontSize = 13.sp,
                        color = AgTextMuted,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }

                // 4-step vertical timeline card (AntiGem style, Orange accent)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(AgCardBg)
                        .border(1.dp, AgBorder, RoundedCornerShape(18.dp))
                        .padding(horizontal = 16.dp, vertical = 18.dp)
                ) {
                    val step = envState.activeStep
                    TimelineStepRow(
                        number = 1,
                        title = "Download",
                        isActive = step == InstallStep.DOWNLOAD,
                        isDone = step.index > InstallStep.DOWNLOAD.index,
                        showLine = true
                    ) {
                        if (step == InstallStep.DOWNLOAD || (step.index > InstallStep.DOWNLOAD.index && envState.sizeText.isNotBlank())) {
                            val pct = (envState.downloadProgress * 100f).toInt().coerceIn(0, 100)
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LinearProgressIndicator(
                                    progress = { envState.downloadProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(6.dp)
                                        .clip(CircleShape),
                                    color = ZeroOrange,
                                    trackColor = Color(0xFF2B2B35)
                                )
                                Text(
                                    text = "$pct%",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ZeroOrange
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(envState.sizeText.ifBlank { " " }, fontSize = 12.sp, color = AgTextMuted)
                                Text(envState.speedText.ifBlank { " " }, fontSize = 12.sp, color = AgTextMuted)
                            }
                        }
                    }

                    TimelineStepRow(
                        number = 2,
                        title = "Unpack files",
                        isActive = step == InstallStep.UNPACK,
                        isDone = step.index > InstallStep.UNPACK.index,
                        showLine = true
                    ) {
                        if (step == InstallStep.UNPACK) {
                            val upct = (envState.unpackProgress * 100f).toInt().coerceIn(0, 100)
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LinearProgressIndicator(
                                    progress = { envState.unpackProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(5.dp)
                                        .clip(CircleShape),
                                    color = ZeroOrange,
                                    trackColor = Color(0xFF2B2B35)
                                )
                                Text("$upct%", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = ZeroOrange)
                            }
                            if (envState.unpackText.isNotBlank()) {
                                Spacer(Modifier.height(5.dp))
                                Text(envState.unpackText, fontSize = 11.5.sp, color = AgTextMuted, maxLines = 1)
                            }
                        }
                    }

                    TimelineStepRow(
                        number = 3,
                        title = "Configure shell",
                        isActive = step == InstallStep.CONFIGURE,
                        isDone = step.index > InstallStep.CONFIGURE.index,
                        showLine = true
                    ) {
                        if (step == InstallStep.CONFIGURE) {
                            val cpct = (envState.configProgress * 100f).toInt().coerceIn(0, 100)
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LinearProgressIndicator(
                                    progress = { envState.configProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(5.dp)
                                        .clip(CircleShape),
                                    color = ZeroOrange,
                                    trackColor = Color(0xFF2B2B35)
                                )
                                Text("$cpct%", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = ZeroOrange)
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = envState.configText.ifBlank { "Adapting shell paths & permissions…" },
                                fontSize = 11.5.sp,
                                color = AgTextMuted,
                                maxLines = 1
                            )
                        }
                    }

                    TimelineStepRow(
                        number = 4,
                        title = "Verify",
                        isActive = step == InstallStep.VERIFY,
                        isDone = step == InstallStep.DONE,
                        showLine = false
                    ) {
                        if (step == InstallStep.VERIFY) {
                            Spacer(Modifier.height(4.dp))
                            Text("Testing real shell execution…", fontSize = 11.5.sp, color = AgTextMuted)
                        }
                    }
                }

                envState.errorText?.let { err ->
                    Text(
                        text = err,
                        fontSize = 12.sp,
                        color = Color(0xFFFF6B6B),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (!envState.isInstalling) {
                    Button(
                        onClick = {
                            scope.launch {
                                val res = ZeroLocalEnv.installFullRootfs(context)
                                if (res.isSuccess) showInstaller = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ZeroOrange)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (envState.errorText != null) "Retry Download Zero-Terminal" else "Download Zero-Terminal",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                    }
                }

                if (envState.logs.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Start
                    ) {
                        TextButton(onClick = { showDetails = !showDetails }) {
                            Text(
                                text = if (showDetails) "Hide details ▲" else "Show details ▼",
                                color = AgTextMuted,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                    if (showDetails) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 190.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF0B0B0E))
                                .border(1.dp, AgBorder, RoundedCornerShape(12.dp))
                                .verticalScroll(installLogScroll)
                                .padding(10.dp)
                        ) {
                            Text(
                                text = envState.logs.joinToString("\n"),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                lineHeight = 13.5.sp,
                                color = Color(0xFFC8CDD0)
                            )
                        }
                    }
                }
            } else {
                // Ready shell view
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AgCardBg)
                        .border(1.dp, AgBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(if (envState.isFullRootfs) ZeroGreen else ZeroOrange))
                        Text(
                            text = if (envState.isFullRootfs) "Zero-Terminal Ready" else "Upgrade Available",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AgTextPrimary
                        )
                    }
                    TextButton(onClick = { showInstaller = true }) {
                        Text(if (envState.isFullRootfs) "Reinstall" else "Upgrade", color = ZeroOrange, fontSize = 12.sp)
                    }
                }

                OutlinedTextField(
                    value = commandInput,
                    onValueChange = { commandInput = it },
                    label = { Text("Run command", color = AgTextMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ZeroOrange,
                        unfocusedBorderColor = AgBorder,
                        focusedTextColor = AgTextPrimary,
                        unfocusedTextColor = AgTextPrimary,
                        cursorColor = ZeroOrange
                    ),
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
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ZeroOrange)
                ) {
                    Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (runningCmd) "Running…" else "Execute", color = Color.White, fontWeight = FontWeight.SemiBold)
                }

                if (outputLog.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 300.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0B0B0E))
                            .border(1.dp, AgBorder, RoundedCornerShape(12.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Text(
                            text = outputLog.trimEnd(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            color = Color(0xFFE6E5DF)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineStepRow(
    number: Int,
    title: String,
    isActive: Boolean,
    isDone: Boolean,
    showLine: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        verticalAlignment = Alignment.Top
    ) {
        // Left timeline circle + vertical connector
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(34.dp).fillMaxHeight()
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isDone -> ZeroGreen
                            isActive -> ZeroOrange
                            else -> Color(0xFF262630)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    isDone -> Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Done",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    isActive -> CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.2.dp,
                        modifier = Modifier.size(15.dp)
                    )
                    else -> Text(
                        text = "$number",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AgTextMuted
                    )
                }
            }
            if (showLine) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .weight(1f, fill = true)
                        .padding(vertical = 4.dp)
                        .background(if (isDone) ZeroGreen else Color(0xFF2A2A35))
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 3.dp, bottom = if (showLine) 20.dp else 2.dp)
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = if (isActive || isDone) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive || isDone) AgTextPrimary else AgTextMuted
            )
            content()
        }
    }
}
