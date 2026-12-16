package com.zero.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.zero.agent.accessibility.ZeroAccessibilityService
import com.zero.agent.agent.ZeroAgentEngine
import com.zero.agent.model.ActionStep
import com.zero.agent.model.ChatMessage
import kotlinx.coroutines.launch

private val WarmBg = Color(0xFFF6F6F2)
private val CardWhite = Color(0xFFFFFFFF)
private val CharcoalText = Color(0xFF1E1E1C)
private val MutedText = Color(0xFF7A7974)
private val CoralOrange = Color(0xFFFF5A36)
private val BorderLight = Color(0xFFE5E4DE)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        setContent {
            MaterialTheme {
                var showSplash by rememberSaveable { mutableStateOf(true) }
                LaunchedEffect(showSplash) {
                    if (showSplash) {
                        bars.hide(WindowInsetsCompat.Type.systemBars())
                    } else {
                        bars.show(WindowInsetsCompat.Type.systemBars())
                        window.setBackgroundDrawable(ColorDrawable(0xFFF6F6F2.toInt()))
                    }
                }
                Crossfade(targetState = showSplash, animationSpec = tween(350), label = "splash") { splash ->
                    if (splash) SplashScreen(onFinished = { showSplash = false }) else ZeroHomeScreen()
                }
            }
        }
    }
}

@Composable
fun ZeroHomeScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("zero_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val engine = remember { ZeroAgentEngine() }

    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }
    var showSettings by remember { mutableStateOf(false) }
    var inputText by remember { mutableStateOf("") }
    var autoPilot by remember { mutableStateOf(true) }
    var screenVision by remember { mutableStateOf(true) }
    var isListening by remember { mutableStateOf(false) }
    var isThinking by remember { mutableStateOf(false) }
    val accessibilityConnected by ZeroAccessibilityService.isConnected.collectAsState()

    val messages = remember {
        mutableStateListOf(
            ChatMessage(
                text = "Hey! I'm Zero. Tap the cloud icon to toggle Auto-Pilot, or speak/type any command.",
                isUser = false
            )
        )
    }

    fun sendPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || isThinking) return
        messages.add(ChatMessage(text = trimmed, isUser = true))
        inputText = ""
        isThinking = true
        scope.launch {
            val res = engine.handleCommand(trimmed, apiKey, autoPilot, screenVision)
            messages.add(
                ChatMessage(
                    text = res.reply,
                    isUser = false,
                    steps = res.steps.map { ActionStep(it, done = true) },
                    latencyMs = res.latencyMs
                )
            )
            isThinking = false
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startVoiceRecognition(context, onStart = { isListening = true }, onResult = { spoken ->
                isListening = false
                sendPrompt(spoken)
            }, onError = { isListening = false })
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(WarmBg)
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        // Clean Header: Zero Logo + "Zero" + Settings Gear (No Auto-Pilot Toggle at Top)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.zero_logo_orange),
                    contentDescription = "Zero Logo",
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Zero",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = CharcoalText
                )
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(CardWhite)
                    .border(1.dp, BorderLight, CircleShape)
                    .clickable { showSettings = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    tint = CharcoalText,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        HorizontalDivider(color = BorderLight, thickness = 1.dp)

        // Chat Feed
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                ChatBubble(msg)
            }
            if (isThinking) {
                item {
                    Text(
                        text = "Zero is thinking...",
                        color = MutedText,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }

        // Elevated Two-Row Command Dock
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(CardWhite)
                .border(1.dp, BorderLight, RoundedCornerShape(24.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
            ) {
                if (inputText.isEmpty()) {
                    Text(
                        text = if (isListening) "Listening..." else "Ask Zero anything...",
                        color = MutedText,
                        fontSize = 15.sp
                    )
                }
                BasicTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    textStyle = TextStyle(color = CharcoalText, fontSize = 15.sp),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .border(1.dp, BorderLight, CircleShape)
                            .clickable { showSettings = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Options", tint = CharcoalText, modifier = Modifier.size(18.dp))
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (screenVision) Color(0xFFFFEFEA) else WarmBg)
                            .border(1.dp, if (screenVision) CoralOrange else BorderLight, RoundedCornerShape(50))
                            .clickable { screenVision = !screenVision }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tv,
                            contentDescription = "Screen",
                            tint = if (screenVision) CoralOrange else CharcoalText,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Screen",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (screenVision) CoralOrange else CharcoalText
                        )
                    }
                }

                // Right Controls: Large Transparent Zero Cloud Logo (Auto-Pilot) + Dynamic Voice/Send Button
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.zero_logo_transparent),
                        contentDescription = "Auto-Pilot Toggle",
                        modifier = Modifier
                            .size(40.dp)
                            .alpha(if (autoPilot) 1f else 0.35f)
                            .clickable { autoPilot = !autoPilot }
                    )

                    val hasText = inputText.isNotBlank()
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(CoralOrange)
                            .clickable {
                                if (hasText) {
                                    sendPrompt(inputText)
                                } else {
                                    val perm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                                    if (perm == PackageManager.PERMISSION_GRANTED) {
                                        startVoiceRecognition(context, onStart = { isListening = true }, onResult = { spoken ->
                                            isListening = false
                                            sendPrompt(spoken)
                                        }, onError = { isListening = false })
                                    } else {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (hasText) Icons.Rounded.ArrowUpward else Icons.Rounded.GraphicEq,
                            contentDescription = if (hasText) "Send" else "Voice",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Zero Settings", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("Google AI Studio API Key (Free)") },
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CoralOrange),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (accessibilityConnected) "Accessibility Connected" else "Enable Accessibility Control"
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prefs.edit().putString("gemini_api_key", apiKey.trim()).apply()
                    showSettings = false
                }) {
                    Text("Save", color = CoralOrange, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun ChatBubble(msg: ChatMessage) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (msg.isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            color = CardWhite,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .widthIn(max = 310.dp)
                .border(1.dp, BorderLight, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                if (!msg.isUser) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(WarmBg)
                            .border(1.dp, BorderLight, RoundedCornerShape(50))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(CoralOrange)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Zero • AI Assistant", fontSize = 11.sp, color = MutedText)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
                Text(text = msg.text, fontSize = 14.5.sp, color = CharcoalText)

                if (msg.steps.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(WarmBg)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        msg.steps.forEach { step ->
                            Text("✓ ${step.label}", fontSize = 12.5.sp, color = CharcoalText)
                        }
                        msg.latencyMs?.let {
                            Text("${it}ms", fontSize = 11.sp, color = CoralOrange, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

private fun startVoiceRecognition(
    context: Context,
    onStart: () -> Unit,
    onResult: (String) -> Unit,
    onError: () -> Unit
) {
    val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    }
    recognizer.setRecognitionListener(object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { onStart() }
        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = matches?.firstOrNull().orEmpty()
            recognizer.destroy()
            if (text.isNotEmpty()) onResult(text) else onError()
        }
        override fun onError(error: Int) {
            recognizer.destroy()
            onError()
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    })
    recognizer.startListening(intent)
}
