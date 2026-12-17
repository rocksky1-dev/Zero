package com.zero.agent.studio

import android.media.MediaPlayer
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

private val StudioWarmBg = Color(0xFFF6F6F2)
private val StudioCard = Color(0xFFFFFFFF)
private val StudioCharcoal = Color(0xFF1E1E1C)
private val StudioMuted = Color(0xFF7A7974)
private val StudioOrange = Color(0xFFFF5A36)
private val StudioBorder = Color(0xFFE5E4DE)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoundMotionStudioSheet(
    apiKey: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val aiClient = remember { StudioAiClient() }

    var mode by remember { mutableStateOf(StudioMode.SOUND) }
    var prompt by remember { mutableStateOf("") }
    var isWorking by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }
    var generatedFile by remember { mutableStateOf<File?>(null) }
    var generatedJson by remember { mutableStateOf<String?>(null) }
    var showJson by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    fun releasePlayer() {
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        isPlaying = false
    }

    DisposableEffect(Unit) {
        onDispose {
            activeJob?.cancel()
            releasePlayer()
        }
    }

    fun startGeneration() {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            errorText = if (mode == StudioMode.SOUND) {
                "Enter a prompt like \"magical notification sound\"."
            } else {
                "Enter a prompt like \"5 second logo intro\"."
            }
            return
        }
        releasePlayer()
        errorText = null
        actionFeedback = null
        generatedFile = null
        generatedJson = null
        showJson = false
        isWorking = true
        progress = 0.05f
        statusText = "Preparing…"

        activeJob = scope.launch {
            try {
                val outDir = File(context.cacheDir, "studio").apply { mkdirs() }
                val ts = System.currentTimeMillis()
                if (mode == StudioMode.SOUND) {
                    val specRes = aiClient.generateSoundSpec(apiKey, cleanPrompt) { msg ->
                        statusText = msg
                        progress = 0.25f
                    }
                    val spec = specRes.getOrElse { throw it }
                    generatedJson = spec.rawJson
                    statusText = "Synthesizing native PCM WAV…"
                    val outFile = File(outDir, "zero_sound_$ts.wav")
                    PcmWavRenderer.renderToWavFile(spec, outFile) { p ->
                        progress = 0.30f + p * 0.70f
                    }
                    generatedFile = outFile
                    statusText = "Ready • ${spec.title} (${String.format("%.1f", spec.durationSec)}s)"
                } else {
                    val specRes = aiClient.generateMotionSpec(apiKey, cleanPrompt) { msg ->
                        statusText = msg
                        progress = 0.12f
                    }
                    val spec = specRes.getOrElse { throw it }
                    generatedJson = spec.rawJson
                    val outFile = File(outDir, "zero_motion_$ts.mp4")
                    MotionMp4Renderer.renderToMp4(spec, outFile) { p, msg ->
                        progress = 0.15f + p * 0.85f
                        statusText = msg
                    }
                    generatedFile = outFile
                    statusText = "Ready • ${spec.title} (${spec.width}×${spec.height}, ${spec.fps}fps)"
                }
            } catch (_: CancellationException) {
                statusText = "Cancelled."
            } catch (e: Exception) {
                errorText = e.message ?: "Generation failed."
                statusText = ""
            } finally {
                isWorking = false
                activeJob = null
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            activeJob?.cancel()
            releasePlayer()
            onDismiss()
        },
        containerColor = StudioWarmBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Title
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Sound & Motion Studio",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = StudioCharcoal
                    )
                    Text(
                        text = "On-device PCM WAV & MediaCodec MP4 • JSON specs only",
                        fontSize = 12.sp,
                        color = StudioMuted
                    )
                }
                IconButton(onClick = {
                    activeJob?.cancel()
                    releasePlayer()
                    onDismiss()
                }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = StudioCharcoal)
                }
            }

            // Mode toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(StudioCard)
                    .border(1.dp, StudioBorder, RoundedCornerShape(14.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    StudioMode.SOUND to "Sound (WAV)",
                    StudioMode.MOTION to "Motion (MP4)"
                ).forEach { (m, label) ->
                    val selected = mode == m
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) StudioOrange else Color.Transparent)
                            .clickable(enabled = !isWorking) {
                                if (mode != m) {
                                    releasePlayer()
                                    mode = m
                                    generatedFile = null
                                    generatedJson = null
                                    errorText = null
                                    actionFeedback = null
                                    statusText = ""
                                }
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.White else StudioCharcoal
                        )
                    }
                }
            }

            // Prompt input
            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
                label = {
                    Text(
                        if (mode == StudioMode.SOUND) "Describe the sound"
                        else "Describe the motion intro"
                    )
                },
                placeholder = {
                    Text(
                        if (mode == StudioMode.SOUND) "e.g., magical crystal notification sound"
                        else "e.g., 5 second Zero logo intro with chime"
                    )
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = StudioOrange,
                    unfocusedBorderColor = StudioBorder,
                    focusedContainerColor = StudioCard,
                    unfocusedContainerColor = StudioCard
                )
            )

            // Generate / Cancel row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { startGeneration() },
                    enabled = !isWorking,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = StudioOrange)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (generatedFile == null) "Generate" else "Regenerate")
                }
                if (isWorking) {
                    OutlinedButton(
                        onClick = { activeJob?.cancel() },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel")
                    }
                }
            }

            // Progress bar
            AnimatedVisibility(visible = isWorking || statusText.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(StudioCard)
                        .border(1.dp, StudioBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isWorking) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                            color = StudioOrange,
                            trackColor = Color(0xFFFFEFEA)
                        )
                    }
                    Text(text = statusText, fontSize = 12.sp, color = StudioCharcoal)
                }
            }

            // Error display
            errorText?.let { err ->
                Text(
                    text = err,
                    color = Color(0xFFC0392B),
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFDECEA))
                        .padding(10.dp)
                )
            }

            // Preview Player + Actions
            generatedFile?.let { file ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(StudioCard)
                        .border(1.dp, StudioBorder, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (mode == StudioMode.SOUND) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(StudioOrange)
                                    .clickable {
                                        if (isPlaying) {
                                            releasePlayer()
                                        } else {
                                            releasePlayer()
                                            runCatching {
                                                mediaPlayer = MediaPlayer().apply {
                                                    setDataSource(file.absolutePath)
                                                    setOnCompletionListener { releasePlayer() }
                                                    prepare()
                                                    start()
                                                }
                                                isPlaying = true
                                            }.onFailure {
                                                errorText = "Playback failed: ${it.message}"
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "Stop" else "Play",
                                    tint = Color.White
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(file.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = StudioCharcoal)
                                Text(
                                    text = "${file.length() / 1024} KB • 44.1 kHz 16-bit PCM WAV",
                                    fontSize = 11.sp,
                                    color = StudioMuted
                                )
                            }
                        }
                    } else {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    setVideoPath(file.absolutePath)
                                    setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                                    setOnPreparedListener { mp ->
                                        mp.isLooping = true
                                        start()
                                    }
                                }
                            },
                            update = { vv ->
                                if (vv.tag != file.absolutePath) {
                                    vv.tag = file.absolutePath
                                    vv.setVideoPath(file.absolutePath)
                                    vv.start()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black)
                        )
                    }

                    // Action buttons: Save, Share
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val isVid = mode == StudioMode.MOTION
                                val mime = if (isVid) "video/mp4" else "audio/wav"
                                val res = StudioMediaActions.saveToGallery(context, file, mime, isVid)
                                actionFeedback = res.fold(
                                    onSuccess = { if (isVid) "Saved to Movies/ZeroStudio" else "Saved to Music/ZeroStudio" },
                                    onFailure = { "Save failed: ${it.message}" }
                                )
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Save", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                val mime = if (mode == StudioMode.MOTION) "video/mp4" else "audio/wav"
                                runCatching { StudioMediaActions.shareFile(context, file, mime) }
                                    .onFailure { errorText = "Share failed: ${it.message}" }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Share", fontSize = 12.sp)
                        }
                    }

                    if (mode == StudioMode.SOUND) {
                        Button(
                            onClick = {
                                actionFeedback = StudioMediaActions.setAsNotificationSound(context, file)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = StudioCharcoal)
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Set as notification sound", fontSize = 12.sp)
                        }
                    }

                    actionFeedback?.let { msg ->
                        Text(msg, fontSize = 12.sp, color = Color(0xFF1F7A4D))
                    }
                }
            }

            // Expandable JSON spec viewer
            generatedJson?.let { raw ->
                TextButton(onClick = { showJson = !showJson }) {
                    Text(
                        text = if (showJson) "Hide JSON spec" else "View JSON spec (no runnable code)",
                        color = StudioMuted,
                        fontSize = 12.sp
                    )
                }
                AnimatedVisibility(visible = showJson) {
                    Text(
                        text = raw,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = StudioCharcoal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(StudioCard)
                            .border(1.dp, StudioBorder, RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    )
                }
            }
        }
    }
}
