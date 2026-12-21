package com.zero.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import androidx.core.view.WindowCompat
import androidx.compose.foundation.verticalScroll
import android.graphics.Matrix
import android.media.MediaPlayer
import android.os.Looper
import android.os.Handler
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Surface
import android.view.TextureView
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.zero.agent.accessibility.ZeroAccessibilityService
import com.zero.agent.agent.ZeroAgentEngine
import com.zero.agent.model.ActionPill
import androidx.core.content.FileProvider
import com.zero.agent.model.ChatAttachment
import com.zero.agent.model.ChatMessage
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import com.caverock.androidsvg.SVG
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.widget.MediaController
import android.widget.Toast
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Close
import com.zero.agent.model.TerminalRunLog
import com.zero.agent.storage.ChatSession
import com.zero.agent.storage.ZeroChatHistoryStore
import com.zero.agent.model.ThinkingState
import com.zero.agent.notifications.ZeroNotificationHelper
import com.zero.agent.overlay.ZeroFloatingService
import com.zero.agent.overlay.ZeroOverlayState
import com.zero.agent.studio.SoundMotionStudioSheet
import com.zero.agent.tv.TvLiveStatus
import com.zero.agent.tv.ZeroTvClient
import com.zero.agent.tv.ZeroTvConfig
import com.zero.agent.tv.ZeroTvNodeServer
import com.zero.agent.tv.ZeroTvNodeService
import com.zero.agent.termux.TermuxTerminalState
import com.zero.agent.termux.ZeroTermuxBridge
import com.zero.agent.voice.ZeroVoiceController
import com.zero.agent.updater.UpdateInfo
import com.zero.agent.updater.VerifyResult
import com.zero.agent.updater.ZeroUpdater
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private val WarmBg = Color(0xFFF6F6F2)
private val CardWhite = Color(0xFFFFFFFF)
private val CharcoalText = Color(0xFF1E1E1C)
private val MutedText = Color(0xFF7A7974)
private val CoralOrange = Color(0xFFFF5A36)
private val CoralSoft = Color(0xFFFFB199)
private val BorderLight = Color(0xFFE5E4DE)
private val SyncGreen = Color(0xFF28B463)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        setContent {
            MaterialTheme {
                var showSplash by remember { mutableStateOf(true) }
                val ctx = LocalContext.current
                var deviceRole by remember { mutableStateOf(ZeroTvConfig.getRole(ctx)) }
                Box(modifier = Modifier.fillMaxSize()) {
                    when (deviceRole) {
                        "tv" -> ZeroTvNodeDashboard(
                            onSwitchToMobile = {
                                ZeroTvNodeService.stop(ctx)
                                ZeroTvConfig.setRole(ctx, "mobile")
                                deviceRole = "mobile"
                            }
                        )
                        "mobile" -> ZeroHomeScreen(
                            onSwitchToTv = {
                                ZeroTvConfig.setRole(ctx, "tv")
                                deviceRole = "tv"
                            }
                        )
                        else -> Box(modifier = Modifier.fillMaxSize().background(WarmBg))
                    }
                    if (deviceRole.isBlank() && !showSplash) {
                        DeviceRolePickerDialog(
                            onPickMobile = {
                                ZeroTvConfig.setRole(ctx, "mobile")
                                deviceRole = "mobile"
                            },
                            onPickTv = {
                                ZeroTvConfig.setRole(ctx, "tv")
                                deviceRole = "tv"
                            }
                        )
                    }
                    if (showSplash) {
                        ZeroVideoSplashOverlay(onFinish = { showSplash = false })
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ZeroNotificationHelper.isAppInForeground = true
    }

    override fun onStop() {
        ZeroNotificationHelper.isAppInForeground = false
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZeroHomeScreen(onSwitchToTv: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("zero_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val engine = remember { ZeroAgentEngine(context.applicationContext) }
    val updater = remember { ZeroUpdater() }
    val listState = rememberLazyListState()

    var aiProvider by remember { mutableStateOf(prefs.getString("ai_provider", "nvidia") ?: "nvidia") }
    var nvidiaApiKey by remember { mutableStateOf(prefs.getString("nvidia_api_key", "") ?: "") }
    var nvidiaModel by remember { mutableStateOf(prefs.getString("nvidia_model", "nvidia/nemotron-3.5-super-vl-120b-a12b") ?: "nvidia/nemotron-3.5-super-vl-120b-a12b") }
    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }
    var updateRepo by remember { mutableStateOf(prefs.getString("update_repo", ZeroUpdater.DEFAULT_REPO_SLUG)?.ifBlank { ZeroUpdater.DEFAULT_REPO_SLUG } ?: ZeroUpdater.DEFAULT_REPO_SLUG) }
    var autoSyncEnabled by remember { mutableStateOf(prefs.getBoolean("auto_sync", true)) }
    var overlayEnabled by remember { mutableStateOf(prefs.getBoolean("overlay_enabled", false)) }
    var showSettings by remember { mutableStateOf(false) }
    var showStudio by remember { mutableStateOf(false) }
    var showTvDialog by remember { mutableStateOf(false) }
    var tvLiveStatus by remember { mutableStateOf(TvLiveStatus()) }
    var pairedTvIp by remember { mutableStateOf(ZeroTvConfig.getPairedTvIp(context)) }

    LaunchedEffect(pairedTvIp) {
        while (true) {
            if (pairedTvIp.isNotBlank()) {
                tvLiveStatus = ZeroTvClient.pingTv(context)
            } else {
                tvLiveStatus = TvLiveStatus()
            }
            delay(3000L)
        }
    }

    var permTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permTick++
                val hasMicNow = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (hasMicNow && Settings.canDrawOverlays(context) && prefs.getBoolean("overlay_enabled", false)) {
                    ZeroFloatingService.refreshForegroundType(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val coreRuntimePerms = remember {
        buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.READ_CALENDAR)
            add(Manifest.permission.WRITE_CALENDAR)
        }.toTypedArray()
    }

    fun checkMissingRuntime(): List<String> = coreRuntimePerms.filter {
        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
    }

    fun isBatteryUnrestricted(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isAllFilesAccessGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }.onFailure {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        }
    }

    fun isNotifListenerEnabled(): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }

    var showPermissionsPopup by remember { mutableStateOf(false) }

    val allRuntimePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permTick++
        if (results[Manifest.permission.RECORD_AUDIO] == true && Settings.canDrawOverlays(context)) {
            ZeroFloatingService.refreshForegroundType(context)
        }
    }

    fun isNotifPermissionGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    LaunchedEffect(Unit) {
        ZeroNotificationHelper.ensureChannel(context)
        val needsMobilePerm = !isNotifPermissionGranted() || !isBatteryUnrestricted()
        if (needsMobilePerm) {
            showPermissionsPopup = true
        }
    }

    // Auto-start persistent Dynamic Island notch service if permission already granted
    LaunchedEffect(overlayEnabled) {
        if (overlayEnabled && Settings.canDrawOverlays(context)) {
            ZeroFloatingService.start(context)
        } else if (!overlayEnabled) {
            ZeroFloatingService.stop(context)
        }
    }

    var inputText by remember { mutableStateOf("") }
    var autoPilot by remember { mutableStateOf(false) }
    var screenVision by remember { mutableStateOf(true) }
    var isListening by remember { mutableStateOf(false) }

    val thinkingState by engine.thinkingState.collectAsState()
    val accessibilityConnected by ZeroAccessibilityService.isConnected.collectAsState()
    val terminalState by ZeroTermuxBridge.terminalState.collectAsState()

    // Confirmation & Ask-User dialogs enforced in Kotlin
    var confirmRequest by remember { mutableStateOf<Pair<String, CompletableDeferred<Boolean>>?>(null) }
    var askUserRequest by remember { mutableStateOf<Pair<String, CompletableDeferred<String>>?>(null) }
    var askUserInput by remember { mutableStateOf("") }

    // Audited Auto-Updater state
    var pendingUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var downloadProgress by remember { mutableStateOf<Float?>(null) }
    var downloadedText by remember { mutableStateOf("") }
    var verifiedApk by remember { mutableStateOf<File?>(null) }
    var updateStatusMsg by remember { mutableStateOf<String?>(null) }
    var showInstallConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(autoSyncEnabled, updateRepo) {
        if (autoSyncEnabled && updateRepo.isNotBlank()) {
            val info = updater.checkForUpdate(updateRepo)
            if (info != null) pendingUpdate = info
        }
    }

    val historyStore = remember { ZeroChatHistoryStore(context) }
    val chatSessions = remember { mutableStateListOf<ChatSession>().apply { addAll(historyStore.loadSessions()) } }
    var activeSessionId by remember { mutableStateOf(java.util.UUID.randomUUID().toString()) }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    val welcomeMessage = remember {
        ChatMessage(
            text = "Hey! I'm Zero. Type a command in chat or tap Voice—I can control your phone, run Python, create/send files (mp4, mp3, wav, zip, txt, png), and inspect apps natively.",
            isUser = false
        )
    }

    val messages = remember {
        mutableStateListOf(welcomeMessage)
    }

    fun persistCurrentChat() {
        historyStore.saveSession(
            ChatSession(
                id = activeSessionId,
                messages = messages.toList()
            )
        )
        chatSessions.clear()
        chatSessions.addAll(historyStore.loadSessions())
    }

    fun startNewChat() {
        engine.clearHistory()
        activeSessionId = java.util.UUID.randomUUID().toString()
        messages.clear()
        messages.add(
            ChatMessage(
                id = System.currentTimeMillis(),
                text = "New chat started. Ask me anything—Python, motion graphics, files, camera, Gemini, ChatGPT, YouTube, Instagram, CapCut, or phone diagnostics.",
                isUser = false
            )
        )
    }

    fun loadChatSession(session: ChatSession) {
        engine.clearHistory()
        activeSessionId = session.id
        messages.clear()
        messages.addAll(session.messages)
    }

    LaunchedEffect(messages.size, thinkingState.isActive) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    fun sendPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || thinkingState.isActive) return
        messages.add(ChatMessage(text = trimmed, isUser = true))
        inputText = ""
        scope.launch {
            val res = engine.handleCommand(
                prompt = trimmed,
                apiKey = apiKey,
                autoPilot = autoPilot,
                includeScreen = screenVision,
                provider = aiProvider,
                nvidiaApiKey = nvidiaApiKey,
                nvidiaModel = nvidiaModel,
                onConfirmRequired = { summary ->
                    val def = CompletableDeferred<Boolean>()
                    confirmRequest = summary to def
                    def.await()
                },
                onAskUserRequired = { question ->
                    val def = CompletableDeferred<String>()
                    askUserInput = ""
                    askUserRequest = question to def
                    def.await()
                }
            )
            messages.add(
                ChatMessage(
                    id = System.currentTimeMillis(),
                    text = res.reply,
                    isUser = false,
                    actionPills = res.pills,
                    attachments = res.attachments,
                    terminalLogs = res.terminalLogs,
                    latencyMs = res.latencyMs,
                    animateTyping = !res.stoppedByUser
                )
            )
            persistCurrentChat()
        }
    }

    var pendingAutoPilotLaunch by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        ZeroOverlayState.spokenCommands.collect { spoken ->
            isListening = false
            sendPrompt(spoken)
        }
    }

    LaunchedEffect(Unit) {
        ZeroOverlayState.autoPilotOff.collect {
            autoPilot = false
            overlayEnabled = false
            isListening = false
            prefs.edit().putBoolean("overlay_enabled", false).apply()
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permTick++
        if (granted) {
            if (pendingAutoPilotLaunch && Settings.canDrawOverlays(context)) {
                pendingAutoPilotLaunch = false
                ZeroFloatingService.startAndListen(context)
                val home = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(home)
            } else {
                pendingAutoPilotLaunch = false
                startVoiceRecognition(context, onStart = { isListening = true; ZeroOverlayState.setListening() }, onResult = { spoken ->
                    isListening = false; ZeroOverlayState.setIdle()
                    sendPrompt(spoken)
                }, onError = { isListening = false; ZeroOverlayState.setIdle() })
            }
        } else {
            pendingAutoPilotLaunch = false
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = WarmBg,
                modifier = Modifier.width(300.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.systemBars)
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Chats",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = CharcoalText
                        )
                        Button(
                            onClick = {
                                startNewChat()
                                scope.launch { drawerState.close() }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = CoralOrange),
                            shape = RoundedCornerShape(50),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("New", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = BorderLight, thickness = 1.dp)
                    Spacer(modifier = Modifier.height(10.dp))

                    if (chatSessions.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No saved chats yet.\nYour history stays on this phone.",
                                color = MutedText,
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(chatSessions, key = { it.id }) { session ->
                                val isSelected = session.id == activeSessionId
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (isSelected) Color(0xFFFFEFEA) else CardWhite)
                                        .border(
                                            1.dp,
                                            if (isSelected) CoralOrange else BorderLight,
                                            RoundedCornerShape(14.dp)
                                        )
                                        .clickable {
                                            loadChatSession(session)
                                            scope.launch { drawerState.close() }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ChatBubbleOutline,
                                        contentDescription = null,
                                        tint = if (isSelected) CoralOrange else MutedText,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = session.title,
                                            color = CharcoalText,
                                            fontSize = 13.5.sp,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "${session.messages.size} msgs",
                                            color = MutedText,
                                            fontSize = 11.sp
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            val updated = historyStore.deleteSession(session.id)
                                            chatSessions.clear()
                                            chatSessions.addAll(updated)
                                            if (session.id == activeSessionId) {
                                                startNewChat()
                                            }
                                        },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete chat",
                                            tint = MutedText,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (chatSessions.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = BorderLight, thickness = 1.dp)
                        TextButton(
                            onClick = {
                                historyStore.clearAll()
                                chatSessions.clear()
                                startNewChat()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Clear all history", color = Color(0xFFD93025), fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(WarmBg)
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        // Header: Zero Logo + "Zero" + Settings Gear
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(CardWhite)
                        .border(1.dp, BorderLight, CircleShape)
                        .clickable { scope.launch { drawerState.open() } },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = "Chat History",
                        tint = CharcoalText,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val tvOnline = tvLiveStatus.reachable && tvLiveStatus.tvOn
                val tvHasPair = pairedTvIp.isNotBlank()
                Row(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            when {
                                tvOnline -> Color(0xFFEAF7EF)
                                tvHasPair -> Color(0xFFFFEFEA)
                                else -> CardWhite
                            }
                        )
                        .border(
                            1.dp,
                            when {
                                tvOnline -> SyncGreen
                                tvHasPair -> CoralOrange
                                else -> BorderLight
                            },
                            RoundedCornerShape(50)
                        )
                        .clickable { showTvDialog = true }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    tvOnline -> SyncGreen
                                    tvHasPair -> Color(0xFFD93025)
                                    else -> MutedText
                                }
                            )
                    )
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = "Zero Home TV",
                        tint = CharcoalText,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = when {
                            tvOnline -> "ON"
                            tvHasPair -> "OFF"
                            else -> "TV"
                        },
                        fontSize = 11.5.sp,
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
                        .clickable { showStudio = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Sound & Motion Studio",
                        tint = CoralOrange,
                        modifier = Modifier.size(20.dp)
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
        }

        HorizontalDivider(color = BorderLight, thickness = 1.dp)

        // Chat Feed + Live Thinking & Acting Card
        LazyColumn(
            state = listState,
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
            if (thinkingState.isActive) {
                item(key = "thinking_card") {
                    ThinkingActingCard(
                        state = thinkingState,
                        onStopClick = { engine.stop() }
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

                // Right Controls: Large Transparent Zero Cloud Logo (Auto-Pilot) + Dynamic Stop / Send / Voice Button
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
                            .clickable {
                                val next = !autoPilot
                                autoPilot = next
                                overlayEnabled = next
                                prefs.edit().putBoolean("overlay_enabled", next).apply()
                                if (next) {
                                    if (!Settings.canDrawOverlays(context)) {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    } else {
                                        val micOk = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (!micOk) {
                                            // Keep app visible so user can Allow mic; callback will start & listen automatically!
                                            pendingAutoPilotLaunch = true
                                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        } else {
                                            ZeroFloatingService.startAndListen(context)
                                            val home = Intent(Intent.ACTION_MAIN).apply {
                                                addCategory(Intent.CATEGORY_HOME)
                                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                            }
                                            context.startActivity(home)
                                        }
                                    }
                                } else {
                                    ZeroFloatingService.stopAutoPilot(context)
                                    ZeroOverlayState.setIdle()
                                    ZeroFloatingService.stop(context)
                                }
                            }
                    )

                    val hasText = inputText.isNotBlank()
                    val isRunning = thinkingState.isActive
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (isRunning) CharcoalText else CoralOrange)
                            .clickable {
                                when {
                                    isRunning -> engine.stop()
                                    hasText -> sendPrompt(inputText)
                                    else -> {
                                        val perm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                                        if (perm == PackageManager.PERMISSION_GRANTED) {
                                            startVoiceRecognition(context, onStart = { isListening = true; ZeroOverlayState.setListening() }, onResult = { spoken ->
                                                isListening = false; ZeroOverlayState.setIdle()
                                                sendPrompt(spoken)
                                            }, onError = { isListening = false; ZeroOverlayState.setIdle() })
                                        } else {
                                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when {
                                isRunning -> Icons.Rounded.Stop
                                hasText -> Icons.Rounded.ArrowUpward
                                else -> Icons.Rounded.GraphicEq
                            },
                            contentDescription = when {
                                isRunning -> "Stop"
                                hasText -> "Send"
                                else -> "Voice"
                            },
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }

    // Kotlin-Enforced Safety Confirmation Dialog
    confirmRequest?.let { (summary, deferred) ->
        AlertDialog(
            onDismissRequest = {
                deferred.complete(false)
                confirmRequest = null
            },
            title = { Text("Confirm Action", fontWeight = FontWeight.Bold) },
            text = { Text(summary, fontSize = 14.5.sp, color = CharcoalText) },
            confirmButton = {
                Button(
                    onClick = {
                        deferred.complete(true)
                        confirmRequest = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralOrange)
                ) {
                    Text("Confirm", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    deferred.complete(false)
                    confirmRequest = null
                }) {
                    Text("Cancel", color = MutedText)
                }
            }
        )
    }

    // Ask-User Clarification Dialog
    askUserRequest?.let { (question, deferred) ->
        AlertDialog(
            onDismissRequest = {
                deferred.complete("Cancelled by user")
                askUserRequest = null
            },
            title = { Text("Zero Needs Input", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(question, fontSize = 14.sp)
                    OutlinedTextField(
                        value = askUserInput,
                        onValueChange = { askUserInput = it },
                        label = { Text("Your reply") },
                        singleLine = false
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deferred.complete(askUserInput.ifBlank { "OK" })
                    askUserRequest = null
                }) {
                    Text("Send", color = CoralOrange, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // In-App Auto-Update Bottom Sheet (HTTPS + Checksum + Signature Verified + Ask Before Install)
    pendingUpdate?.let { info ->
        ModalBottomSheet(
            onDismissRequest = { pendingUpdate = null },
            containerColor = CardWhite,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .padding(bottom = 24.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(id = R.drawable.zero_logo_orange),
                            contentDescription = "Zero",
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Update Available", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = CharcoalText)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(WarmBg)
                            .border(1.dp, BorderLight, RoundedCornerShape(50))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "v${info.currentVersion} → v${info.latestVersion}",
                            fontSize = 12.sp,
                            color = CharcoalText,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(WarmBg)
                        .border(1.dp, BorderLight, RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(SyncGreen))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Auto-Sync • Active", fontSize = 12.sp, color = CharcoalText)
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = BorderLight, thickness = 1.dp)
                Spacer(modifier = Modifier.height(14.dp))

                Text("What's New", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = CharcoalText)
                Spacer(modifier = Modifier.height(8.dp))
                info.changelog.forEach { line ->
                    Text("•  $line", fontSize = 13.5.sp, color = CharcoalText, modifier = Modifier.padding(vertical = 2.dp))
                }

                downloadProgress?.let { prog ->
                    Spacer(modifier = Modifier.height(16.dp))
                    LinearProgressIndicator(
                        progress = { prog },
                        color = CoralOrange,
                        trackColor = BorderLight,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Downloading ${(prog * 100).toInt()}% • $downloadedText", fontSize = 12.sp, color = MutedText)
                }

                updateStatusMsg?.let { status ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(status, fontSize = 12.5.sp, color = CharcoalText)
                }

                Spacer(modifier = Modifier.height(18.dp))

                Button(
                    onClick = {
                        val readyFile = verifiedApk
                        if (readyFile != null && readyFile.exists()) {
                            showInstallConfirm = true
                        } else if (downloadProgress == null) {
                            downloadProgress = 0f
                            updateStatusMsg = "Downloading over HTTPS..."
                            scope.launch {
                                val file = updater.downloadSmartUpdate(context, info) { pct, mb ->
                                    downloadProgress = pct
                                    downloadedText = mb
                                }
                                if (file != null) {
                                    when (val verify = updater.verifyDownloadedApk(context, file, info.expectedSha256)) {
                                        is VerifyResult.Verified -> {
                                            verifiedApk = file
                                            downloadProgress = 1f
                                            updateStatusMsg = "Signature & SHA-256 verified (${verify.sha256.take(12)}...). Ready to install."
                                        }
                                        is VerifyResult.Failed -> {
                                            file.delete()
                                            downloadProgress = null
                                            updateStatusMsg = "Blocked: ${verify.reason}"
                                        }
                                    }
                                } else {
                                    downloadProgress = null
                                    updateStatusMsg = "Download failed. Please check your HTTPS connection."
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CharcoalText),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(50.dp)
                ) {
                    Text(
                        text = if (verifiedApk != null) "Install Update" else if (downloadProgress != null) "Downloading..." else "Download Update",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                }

                TextButton(
                    onClick = { pendingUpdate = null },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                ) {
                    Text("Later", color = MutedText, fontSize = 14.sp)
                }
            }
        }
    }

    if (showInstallConfirm && verifiedApk != null) {
        AlertDialog(
            onDismissRequest = { showInstallConfirm = false },
            title = { Text("Install Zero Update?", fontWeight = FontWeight.Bold) },
            text = { Text("The APK signature and SHA-256 checksum are verified. Proceed to system installer?") },
            confirmButton = {
                Button(
                    onClick = {
                        showInstallConfirm = false
                        verifiedApk?.let { updater.installApk(context, it) }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralOrange)
                ) {
                    Text("Install", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallConfirm = false }) {
                    Text("Cancel", color = MutedText)
                }
            }
        )
    }

    if (showTvDialog) {
        TvPairDialog(
            currentIp = pairedTvIp,
            liveStatus = tvLiveStatus,
            onDismiss = { showTvDialog = false },
            onPaired = { newIp ->
                pairedTvIp = newIp
                showTvDialog = false
            },
            onDisconnect = {
                ZeroTvConfig.clearPairedTv(context)
                pairedTvIp = ""
                tvLiveStatus = TvLiveStatus()
            },
            onSwitchDeviceToTv = {
                showTvDialog = false
                onSwitchToTv()
            }
        )
    }

    if (showStudio) {
        SoundMotionStudioSheet(apiKey = apiKey, onDismiss = { showStudio = false })
    }

    if (showPermissionsPopup) {
        val _refresh = permTick
        val notifOk = isNotifPermissionGranted()
        val batteryOk = isBatteryUnrestricted()
        val allMobileDone = notifOk && batteryOk

        LaunchedEffect(allMobileDone, _refresh) {
            if (allMobileDone) {
                showPermissionsPopup = false
            }
        }

        AlertDialog(
            onDismissRequest = { showPermissionsPopup = false },
            containerColor = CardWhite,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text("Quick Mobile Setup", fontWeight = FontWeight.Bold, color = CharcoalText, fontSize = 17.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(
                        "Mobile mode only needs Notifications and Unrestricted Battery to stay connected with your TV.",
                        color = MutedText,
                        fontSize = 12.sp
                    )
                    PermissionRow(
                        title = "Notifications",
                        granted = notifOk,
                        onAllow = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                allRuntimePermLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                            }
                        }
                    )
                    PermissionRow(
                        title = "Battery Unrestricted",
                        granted = batteryOk,
                        onAllow = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        }
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (!notifOk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            allRuntimePermLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                        } else if (!batteryOk) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        } else {
                            showPermissionsPopup = false
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CoralOrange)
                ) {
                    Text(if (allMobileDone) "Done" else "Allow", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPermissionsPopup = false }) {
                    Text("Later", color = MutedText)
                }
            }
        )
    }

    if (showSettings) {
        Dialog(onDismissRequest = { showSettings = false }) {
            Surface(
                color = CardWhite,
                shape = RoundedCornerShape(22.dp),
                tonalElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 360.dp)
                    .border(1.dp, BorderLight, RoundedCornerShape(22.dp))
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Compact Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.zero_logo_orange),
                            contentDescription = "Zero",
                            modifier = Modifier.size(26.dp).clip(RoundedCornerShape(8.dp))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Settings",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = CharcoalText,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { showSettings = false },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close", tint = MutedText, modifier = Modifier.size(18.dp))
                        }
                    }

                    // Provider Segmented Pill
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(WarmBg)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("nvidia" to "NVIDIA NIM", "gemini" to "Gemini").forEach { (id, label) ->
                            val sel = aiProvider == id
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (sel) CoralOrange else Color.Transparent)
                                    .clickable { aiProvider = id }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (sel) Color.White else CharcoalText
                                )
                            }
                        }
                    }

                    // Active Provider Fields Only (keeps dialog small & clean)
                    if (aiProvider == "nvidia") {
                        OutlinedTextField(
                            value = nvidiaApiKey,
                            onValueChange = { nvidiaApiKey = it },
                            label = { Text("NVIDIA API Key", fontSize = 11.5.sp) },
                            placeholder = { Text("nvapi-...", fontSize = 11.5.sp) },
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = nvidiaModel,
                            onValueChange = { nvidiaModel = it },
                            label = { Text("Model ID", fontSize = 11.5.sp) },
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("Gemini API Key", fontSize = 11.5.sp) },
                            placeholder = { Text("AIza...", fontSize = 11.5.sp) },
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Compact Options Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WarmBg)
                            .border(1.dp, BorderLight, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Auto Updates", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = CharcoalText)
                            Switch(
                                checked = autoSyncEnabled,
                                onCheckedChange = { autoSyncEnabled = it },
                                colors = SwitchDefaults.colors(checkedTrackColor = CoralOrange)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Notch Pill Overlay", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = CharcoalText)
                            Switch(
                                checked = overlayEnabled,
                                onCheckedChange = { checked ->
                                    overlayEnabled = checked
                                    prefs.edit().putBoolean("overlay_enabled", checked).apply()
                                    if (checked && !Settings.canDrawOverlays(context)) {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    } else if (checked) {
                                        ZeroFloatingService.start(context)
                                    } else {
                                        ZeroFloatingService.stop(context)
                                    }
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = CoralOrange)
                            )
                        }
                    }

                    // Quick Actions Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                showSettings = false
                                showPermissionsPopup = true
                            },
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) {
                            Text("Permissions", fontSize = 11.5.sp, color = CharcoalText, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                showSettings = false
                                onSwitchToTv()
                            },
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) {
                            Text("TV Mode", fontSize = 11.5.sp, color = CharcoalText, maxLines = 1)
                        }
                    }

                    // Save Button
                    Button(
                        onClick = {
                            prefs.edit()
                                .putString("ai_provider", aiProvider)
                                .putString("nvidia_api_key", nvidiaApiKey.trim())
                                .putString("nvidia_model", nvidiaModel.trim().ifBlank { "nvidia/nemotron-3.5-super-vl-120b-a12b" })
                                .putString("gemini_api_key", apiKey.trim())
                                .putString("update_repo", updateRepo.trim())
                                .putBoolean("auto_sync", autoSyncEnabled)
                                .apply()
                            showSettings = false
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CoralOrange),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) {
                        Text("Save", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ThinkingActingCard(
    state: ThinkingState,
    onStopClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "line_flow")
    val flowOffset by infiniteTransition.animateFloat(
        initialValue = -120f,
        targetValue = 260f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "gradient_y"
    )

    val flowingBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFFFFEFEA), CoralSoft, CoralOrange, CoralSoft, Color(0xFFFFEFEA)),
        startY = flowOffset,
        endY = flowOffset + 150f
    )

    Surface(
        color = CardWhite,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderLight, RoundedCornerShape(18.dp))
            .animateContentSize()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    LoopingThinkingLogo(modifier = Modifier.size(30.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    AnimatedContent(
                        targetState = state.headline,
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInVertically { it / 3 }).togetherWith(fadeOut(tween(150)))
                        },
                        label = "headline"
                    ) { title ->
                        Text(
                            text = title,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CharcoalText
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFFFEFEA))
                        .border(1.dp, CoralOrange, RoundedCornerShape(50))
                        .clickable { onStopClick() }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("Stop", fontSize = 12.sp, color = CoralOrange, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(start = 13.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(flowingBrush)
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = state.detail,
                        transitionSpec = { fadeIn(tween(220)).togetherWith(fadeOut(tween(150))) },
                        label = "detail"
                    ) { detailText ->
                        Text(
                            text = detailText,
                            fontSize = 13.5.sp,
                            color = MutedText,
                            lineHeight = 19.sp
                        )
                    }

                    if (state.pills.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            state.pills.forEach { pill ->
                                ActionPillChip(pill)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoopingThinkingLogo(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val mediaPlayer = remember { MediaPlayer() }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                if (mediaPlayer.isPlaying) mediaPlayer.stop()
                mediaPlayer.release()
            }
        }
    }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        runCatching {
                            val uri = Uri.parse("android.resource://${context.packageName}/${R.raw.zero_thinking_anim}")
                            mediaPlayer.reset()
                            mediaPlayer.setDataSource(context, uri)
                            mediaPlayer.setSurface(Surface(st))
                            mediaPlayer.isLooping = true
                            mediaPlayer.setOnPreparedListener { it.start() }
                            mediaPlayer.prepareAsync()
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        },
        modifier = modifier.clip(CircleShape)
    )
}

@Composable
private fun ActionPillChip(pill: ActionPill) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(CardWhite)
            .border(1.dp, BorderLight, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (pill.type == "app") Icons.Rounded.Apps else Icons.Rounded.TouchApp,
            contentDescription = null,
            tint = CoralOrange,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = pill.label,
            fontSize = 12.sp,
            color = CharcoalText,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun ChatBubble(msg: ChatMessage) {
    var visibleText by remember(msg.id) {
        mutableStateOf(if (msg.animateTyping && !msg.isUser) "" else msg.text)
    }

    LaunchedEffect(msg.id) {
        if (msg.animateTyping && !msg.isUser) {
            val words = msg.text.split(" ")
            val sb = StringBuilder()
            for (i in words.indices) {
                if (i > 0) sb.append(" ")
                sb.append(words[i])
                visibleText = sb.toString()
                delay(28L)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (msg.isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            color = CardWhite,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .widthIn(max = 315.dp)
                .border(1.dp, BorderLight, RoundedCornerShape(18.dp))
                .animateContentSize()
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
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(CoralOrange))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Zero • AI Assistant", fontSize = 11.sp, color = MutedText)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (msg.terminalLogs.isNotEmpty() && !msg.isUser) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                        msg.terminalLogs.forEach { log ->
                            CollapsibleTerminalCard(log)
                        }
                    }
                }

                Text(text = visibleText, fontSize = 14.5.sp, color = CharcoalText, lineHeight = 20.sp)

                if (msg.actionPills.isNotEmpty() && visibleText == msg.text) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        msg.actionPills.forEach { pill ->
                            ActionPillChip(pill)
                        }
                    }
                }

                if (msg.attachments.isNotEmpty() && visibleText == msg.text) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        msg.attachments.forEach { att ->
                            ChatAttachmentCard(att)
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
    ZeroVoiceController.startSilentListening(
        context = context,
        onStart = onStart,
        onResult = onResult,
        onError = onError
    )
}

@Composable
private fun ZeroVideoSplashOverlay(onFinish: () -> Unit) {
    var finished by remember { mutableStateOf(false) }

    fun dismiss() {
        if (!finished) {
            finished = true
            onFinish()
        }
    }

    // Safety net in case an OEM ROM skips MediaPlayer completion callback.
    LaunchedEffect(Unit) {
        delay(3800L)
        dismiss()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF1642B))
            .clickable { dismiss() }
    ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    var player: MediaPlayer? = null

                    fun applyCenterCrop(vw: Int, vh: Int, videoW: Int, videoH: Int) {
                        if (vw <= 0 || vh <= 0 || videoW <= 0 || videoH <= 0) return
                        // True non-stretching 9:16 fit: preserve exact original aspect ratio inside TextureView.
                        val viewRatio = vw.toFloat() / vh.toFloat()
                        val videoRatio = videoW.toFloat() / videoH.toFloat()
                        val scaleX: Float
                        val scaleY: Float
                        if (videoRatio > viewRatio) {
                            // Video wider than view: keep full width, scale height proportionally
                            scaleX = 1f
                            scaleY = viewRatio / videoRatio
                        } else {
                            // Video shorter/wider ratio mismatch (tall 20:9 phone vs 9:16 video): keep full height? No, fit width cleanly with zero distortion
                            scaleX = videoRatio / viewRatio
                            scaleY = 1f
                        }
                        val matrix = Matrix()
                        matrix.setScale(scaleX, scaleY, vw * 0.5f, vh * 0.5f)
                        setTransform(matrix)
                    }

                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            runCatching {
                                val mp = MediaPlayer()
                                player = mp
                                val uri = Uri.parse("android.resource://${ctx.packageName}/${R.raw.zero_splash}")
                                mp.setDataSource(ctx, uri)
                                mp.setSurface(Surface(st))
                                mp.isLooping = false
                                mp.setOnPreparedListener { ready ->
                                    applyCenterCrop(w, h, ready.videoWidth, ready.videoHeight)
                                    ready.start()
                                }
                                mp.setOnVideoSizeChangedListener { _, vw, vh ->
                                    applyCenterCrop(width, height, vw, vh)
                                }
                                mp.setOnCompletionListener {
                                    runCatching { it.release() }
                                    player = null
                                    dismiss()
                                }
                                mp.setOnErrorListener { failed, _, _ ->
                                    runCatching { failed.release() }
                                    player = null
                                    dismiss()
                                    true
                                }
                                mp.prepareAsync()
                            }.onFailure {
                                dismiss()
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                            player?.let { applyCenterCrop(w, h, it.videoWidth, it.videoHeight) }
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            runCatching { player?.release() }
                            player = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}


@Composable
private fun TermuxMiniTerminalCard(
    state: TermuxTerminalState,
    onHide: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val latestLine = state.lines.lastOrNull() ?: "Waiting for output…"
    val statusColor = when {
        state.isRunning -> CoralOrange
        state.lastExitCode == 0 -> Color(0xFF28B463)
        state.lastExitCode != null -> Color(0xFFE74C3C)
        else -> MutedText
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF161614))
            .border(1.dp, Color(0xFF2C2C28), RoundedCornerShape(14.dp))
            .animateContentSize()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Text(
                text = if (state.isRunning) "Terminal • Running" else "Terminal • Exit ${state.lastExitCode ?: "-"}",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = latestLine,
                color = Color(0xFFB5B4AE),
                fontSize = 11.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = Color(0xFFB5B4AE),
                modifier = Modifier.size(18.dp)
            )
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Hide terminal",
                tint = Color(0xFFB5B4AE),
                modifier = Modifier
                    .size(16.dp)
                    .clickable { onHide() }
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 90.dp, max = 180.dp)
                    .background(Color(0xFF0E0E0C))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                state.lines.forEach { line ->
                    Text(
                        text = line,
                        color = Color(0xFFE6E5DF),
                        fontSize = 11.sp,
                        lineHeight = 14.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    onAllow: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(WarmBg)
            .border(1.dp, BorderLight, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = CharcoalText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Allowed",
                tint = Color(0xFF1F9D55),
                modifier = Modifier.size(20.dp)
            )
        } else {
            Text(
                text = "Allow",
                color = CoralOrange,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onAllow() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}


@Composable
private fun CollapsibleTerminalCard(log: TerminalRunLog) {
    var expanded by remember(log.command) { mutableStateOf(false) }
    val ok = log.exitCode == 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF17171A))
            .border(1.dp, Color(0xFF2D2D32), RoundedCornerShape(10.dp))
            .animateContentSize()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Terminal,
                contentDescription = null,
                tint = Color(0xFFFF8A65),
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = log.command.replace("\n", " "),
                color = Color(0xFFEAEAF0),
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (ok) Color(0xFF1E3A2B) else Color(0xFF421E1E))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (ok) "✓ 0" else "✕ ${log.exitCode}",
                    color = if (ok) Color(0xFF4ADE80) else Color(0xFFF87171),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = "Toggle output",
                tint = Color(0xFF9A9AA5),
                modifier = Modifier.size(16.dp)
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF101013))
                    .padding(10.dp)
            ) {
                Text(
                    text = "$ ${log.command}",
                    color = Color(0xFFFFB199),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = log.output,
                    color = Color(0xFFD4D4DC),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 14.sp
                )
            }
        }
    }
}

private fun saveFileToDevice(context: Context, att: ChatAttachment) {
    val src = File(att.path)
    if (!src.exists()) {
        Toast.makeText(context, "File not found", Toast.LENGTH_SHORT).show()
        return
    }
    val ext = src.extension.lowercase()
    val isSvg = ext == "svg"
    val outName = if (isSvg) src.nameWithoutExtension + ".png" else att.name
    val outMime = if (isSvg) "image/png" else att.mimeType.ifBlank { "*/*" }
    val folderLabel = when {
        isSvg || ext in setOf("png", "jpg", "jpeg", "webp", "gif") -> "Pictures/Zero"
        ext in setOf("mp4", "mkv", "webm", "mov") -> "Movies/Zero"
        ext in setOf("mp3", "wav", "ogg", "m4a", "aac") -> "Music/Zero"
        else -> "Download/Zero"
    }
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when {
                isSvg || ext in setOf("png", "jpg", "jpeg", "webp", "gif") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                ext in setOf("mp4", "mkv", "webm", "mov") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ext in setOf("mp3", "wav", "ogg", "m4a", "aac") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, outName)
                put(MediaStore.MediaColumns.MIME_TYPE, outMime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folderLabel)
            }
            val uri = context.contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create MediaStore entry")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                if (isSvg) {
                    val bmp = renderSvgToBitmap(src) ?: throw IllegalStateException("SVG render failed")
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    bmp.recycle()
                } else {
                    src.inputStream().use { it.copyTo(out) }
                }
            }
        } else {
            val pubDir = File(Environment.getExternalStorageDirectory(), folderLabel).apply { mkdirs() }
            val dst = File(pubDir, outName)
            if (isSvg) {
                val bmp = renderSvgToBitmap(src) ?: throw IllegalStateException("SVG render failed")
                dst.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            } else {
                src.copyTo(dst, overwrite = true)
            }
        }
        Toast.makeText(context, "Saved to $folderLabel/$outName", Toast.LENGTH_SHORT).show()
    }.onFailure {
        Toast.makeText(context, "Save failed: ${it.message}", Toast.LENGTH_SHORT).show()
    }
}


private fun renderSvgToBitmap(file: File, targetWidth: Int = 1024): Bitmap? {
    return runCatching {
        file.inputStream().use { input ->
            val svg = SVG.getFromInputStream(input)
            val docW = svg.documentWidth
            val docH = svg.documentHeight
            val aspect = if (docW > 0f && docH > 0f) (docH / docW) else 1f
            val w = targetWidth.coerceIn(256, 2048)
            val h = (w * aspect).toInt().coerceIn(256, 2048)
            svg.setDocumentWidth(w.toFloat())
            svg.setDocumentHeight(h.toFloat())
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            svg.renderToCanvas(canvas)
            bmp
        }
    }.getOrNull()
}

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun ChatAttachmentCard(att: ChatAttachment) {
    val context = LocalContext.current
    val ext = att.name.substringAfterLast('.', "").lowercase()
    val isSvg = ext == "svg"
    val isImage = ext in setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "bmp") || att.mimeType.lowercase().startsWith("image/")
    val isVideo = ext in setOf("mp4", "mkv", "webm", "mov")
    val isAudio = ext in setOf("mp3", "wav", "ogg", "m4a", "aac")

    fun launchFile(share: Boolean) {
        runCatching {
            val f = File(att.path)
            if (!f.exists()) return@runCatching
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            val intent = if (share) {
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = att.mimeType.ifBlank { "*/*" }
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Share ${att.name}"
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            } else {
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, att.mimeType.ifBlank { "*/*" })
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }
    }

    var showImageViewer by remember(att.path) { mutableStateOf(false) }
    var showVideoPlayer by remember(att.path) { mutableStateOf(false) }

    when {
        isImage -> {
            val bitmap by produceState<Bitmap?>(initialValue = null, att.path) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val file = File(att.path)
                    if (!file.exists()) return@withContext null
                    if (isSvg) {
                        renderSvgToBitmap(file)
                    } else {
                        runCatching {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(file.absolutePath, bounds)
                            var sample = 1
                            val maxDim = 1600
                            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                                sample *= 2
                            }
                            BitmapFactory.decodeFile(
                                file.absolutePath,
                                BitmapFactory.Options().apply { inSampleSize = sample }
                            )
                        }.getOrNull()
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(WarmBg)
                    .border(1.dp, BorderLight, RoundedCornerShape(14.dp))
            ) {
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = att.name,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 340.dp)
                            .clickable { showImageViewer = true }
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = { saveFileToDevice(context, att) },
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color(0xB3000000))
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = "Save image", tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            onClick = { launchFile(share = true) },
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color(0xB3000000))
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share image", tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(att.name, color = MutedText, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
                        Text(formatFileSize(att.sizeBytes), color = MutedText, fontSize = 11.sp)
                    }
                }
            }
            val viewerBmp = bitmap
            if (showImageViewer && viewerBmp != null) {
                Dialog(
                    onDismissRequest = { showImageViewer = false },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                        Image(
                            bitmap = viewerBmp.asImageBitmap(),
                            contentDescription = att.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().clickable { showImageViewer = false }
                        )
                        Row(
                            modifier = Modifier.align(Alignment.TopEnd).padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(
                                onClick = { saveFileToDevice(context, att) },
                                modifier = Modifier.clip(CircleShape).background(Color(0x99000000))
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = "Save", tint = Color.White)
                            }
                            IconButton(
                                onClick = { showImageViewer = false },
                                modifier = Modifier.clip(CircleShape).background(Color(0x99000000))
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }

        isVideo -> {
            val thumb = remember(att.path) {
                runCatching {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(att.path)
                    val frame = mmr.getFrameAtTime(0)
                    mmr.release()
                    frame
                }.getOrNull()
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(WarmBg)
                    .border(1.dp, BorderLight, RoundedCornerShape(14.dp))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .background(Color(0xFF141416))
                        .clickable { showVideoPlayer = true },
                    contentAlignment = Alignment.Center
                ) {
                    if (thumb != null) {
                        Image(
                            bitmap = thumb.asImageBitmap(),
                            contentDescription = att.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC000000))
                            .border(1.5.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play video",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(att.name, color = CharcoalText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text("VIDEO • ${formatFileSize(att.sizeBytes)}", color = MutedText, fontSize = 10.5.sp)
                    }
                    IconButton(onClick = { saveFileToDevice(context, att) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Download, contentDescription = "Save video", tint = CoralOrange, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { launchFile(share = true) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share video", tint = CharcoalText, modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (showVideoPlayer) {
                Dialog(
                    onDismissRequest = { showVideoPlayer = false },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    val mc = MediaController(ctx)
                                    mc.setAnchorView(this)
                                    setMediaController(mc)
                                    setVideoURI(Uri.fromFile(File(att.path)))
                                    setOnPreparedListener { start() }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.align(Alignment.TopEnd).padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(
                                onClick = { saveFileToDevice(context, att) },
                                modifier = Modifier.clip(CircleShape).background(Color(0x99000000))
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = "Save", tint = Color.White)
                            }
                            IconButton(
                                onClick = { showVideoPlayer = false },
                                modifier = Modifier.clip(CircleShape).background(Color(0x99000000))
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }

        isAudio -> {
            var isPlaying by remember(att.path) { mutableStateOf(false) }
            var progress by remember(att.path) { mutableStateOf(0f) }
            val mediaPlayer = remember(att.path) { MediaPlayer() }
            var prepared by remember(att.path) { mutableStateOf(false) }

            DisposableEffect(att.path) {
                onDispose {
                    runCatching { mediaPlayer.release() }
                }
            }
            LaunchedEffect(isPlaying) {
                while (isPlaying) {
                    val dur = mediaPlayer.duration.coerceAtLeast(1)
                    progress = (mediaPlayer.currentPosition.toFloat() / dur).coerceIn(0f, 1f)
                    if (!mediaPlayer.isPlaying) {
                        isPlaying = false
                        progress = 0f
                    }
                    delay(150L)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(WarmBg)
                    .border(1.dp, BorderLight, RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(CoralOrange)
                        .clickable {
                            runCatching {
                                if (!prepared) {
                                    mediaPlayer.setDataSource(att.path)
                                    mediaPlayer.prepare()
                                    mediaPlayer.setOnCompletionListener {
                                        isPlaying = false
                                        progress = 0f
                                    }
                                    prepared = true
                                }
                                if (mediaPlayer.isPlaying) {
                                    mediaPlayer.pause()
                                    isPlaying = false
                                } else {
                                    mediaPlayer.start()
                                    isPlaying = true
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "Play/Pause audio",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(att.name, color = CharcoalText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Spacer(modifier = Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        color = CoralOrange,
                        trackColor = BorderLight,
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text("${ext.uppercase()} • ${formatFileSize(att.sizeBytes)}", color = MutedText, fontSize = 10.sp)
                }
                IconButton(onClick = { saveFileToDevice(context, att) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Download, contentDescription = "Save audio", tint = CoralOrange, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = { launchFile(share = true) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share audio", tint = CharcoalText, modifier = Modifier.size(15.dp))
                }
            }
        }

        else -> {
            val badge = ext.uppercase().ifBlank { "FILE" }.take(5)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(WarmBg)
                    .border(1.dp, BorderLight, RoundedCornerShape(12.dp))
                    .clickable { launchFile(share = false) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFFFFEFEA))
                        .border(1.dp, CoralSoft, RoundedCornerShape(8.dp))
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(badge, color = CoralOrange, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(att.name, color = CharcoalText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(formatFileSize(att.sizeBytes), color = MutedText, fontSize = 11.sp)
                }
                IconButton(onClick = { saveFileToDevice(context, att) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Download, contentDescription = "Save file", tint = CoralOrange, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = { launchFile(share = false) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.OpenInNew, contentDescription = "Open file", tint = CharcoalText, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { launchFile(share = true) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share file", tint = CoralOrange, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}


@Composable
private fun DeviceRolePickerDialog(
    onPickMobile: () -> Unit,
    onPickTv: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {},
        containerColor = CardWhite,
        title = {
            Text("Choose Device Mode", fontWeight = FontWeight.Bold, color = CharcoalText, fontSize = 19.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Install Zero on both your phone and Android TV. Pick this device's role:",
                    color = MutedText,
                    fontSize = 13.sp
                )
                Button(
                    onClick = onPickMobile,
                    colors = ButtonDefaults.buttonColors(containerColor = CoralOrange),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    Text("Mobile • AI Controller", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                }
                OutlinedButton(
                    onClick = onPickTv,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    Icon(Icons.Rounded.Tv, contentDescription = null, tint = CharcoalText, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Android TV • Home Node", color = CharcoalText, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                }
            }
        },
        confirmButton = {}
    )
}

@Composable
private fun TvPairDialog(
    currentIp: String,
    liveStatus: TvLiveStatus,
    onDismiss: () -> Unit,
    onPaired: (String) -> Unit,
    onDisconnect: () -> Unit,
    onSwitchDeviceToTv: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ipInput by remember { mutableStateOf(currentIp) }
    var codeInput by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf("") }
    var pairing by remember { mutableStateOf(false) }
    var gtvPaired by remember { mutableStateOf(com.zero.agent.tv.GoogleTvRemoteClient.isPaired(context)) }
    var gtvCode by remember { mutableStateOf("") }
    var gtvMsg by remember { mutableStateOf("") }
    var gtvBusy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardWhite,
        title = {
            Text("Zero Home • Android TV", fontWeight = FontWeight.Bold, color = CharcoalText, fontSize = 18.sp)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (currentIp.isNotBlank()) {
                    val isOnline = liveStatus.reachable && liveStatus.tvOn
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isOnline) Color(0xFFEAF7EF) else Color(0xFFFFEFEA))
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (isOnline) SyncGreen else Color(0xFFD93025))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isOnline) "TV ON • ${liveStatus.model}" else "TV OFF / Unreachable",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = CharcoalText
                            )
                            Text(
                                text = if (isOnline) "${currentIp} • ${liveStatus.latencyMs}ms" else currentIp,
                                fontSize = 11.sp,
                                color = MutedText
                            )
                        }
                        TextButton(onClick = onDisconnect) {
                            Text("Unpair", color = Color(0xFFD93025), fontSize = 12.sp)
                        }
                    }
                }
                Text(
                    "Open Zero in TV Mode on your Android TV and enter the IP + 6-digit code shown there:",
                    color = MutedText,
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = ipInput,
                    onValueChange = { ipInput = it },
                    label = { Text("TV IP Address (e.g. 192.168.1.5)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = codeInput,
                    onValueChange = { if (it.length <= 6) codeInput = it.filter { ch -> ch.isDigit() } },
                    label = { Text("6-Digit Pairing Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (currentIp.isNotBlank()) {
                    fun sendKey(k: String) {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            ZeroTvClient.executeSync(context, "tv_press_key", org.json.JSONObject().put("key", k))
                        }
                    }
                    Surface(
                        color = WarmBg,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, BorderLight, RoundedCornerShape(16.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (gtvPaired) "Google TV Native Remote ✓" else "Acer TV Remote (Pair Google TV)",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (gtvPaired) SyncGreen else MutedText
                                )
                                if (gtvPaired) {
                                    TextButton(
                                        onClick = {
                                            com.zero.agent.tv.GoogleTvRemoteClient.clearPairing(context)
                                            gtvPaired = false
                                            gtvMsg = "Google TV remote unpaired."
                                        },
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                    ) {
                                        Text("Reset", fontSize = 10.sp, color = MutedText)
                                    }
                                }
                            }
                            if (!gtvPaired) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            if (gtvBusy) return@OutlinedButton
                                            gtvBusy = true
                                            gtvMsg = "Sending pairing request to TV…"
                                            scope.launch {
                                                val (_, m) = com.zero.agent.tv.GoogleTvRemoteClient.startPairing(currentIp)
                                                gtvBusy = false
                                                gtvMsg = m
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Text("1. Get TV Code", fontSize = 10.sp, color = CoralOrange)
                                    }
                                    OutlinedTextField(
                                        value = gtvCode,
                                        onValueChange = { if (it.length <= 6) gtvCode = it.uppercase() },
                                        placeholder = { Text("6-char", fontSize = 10.sp) },
                                        singleLine = true,
                                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp),
                                        modifier = Modifier.weight(1f).height(46.dp)
                                    )
                                    Button(
                                        onClick = {
                                            if (gtvBusy) return@Button
                                            gtvBusy = true
                                            scope.launch {
                                                val (ok, m) = com.zero.agent.tv.GoogleTvRemoteClient.finishPairing(context, currentIp, gtvCode)
                                                gtvBusy = false
                                                gtvPaired = ok
                                                gtvMsg = m
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = CoralOrange),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Text("2. Pair", fontSize = 10.sp, color = Color.White)
                                    }
                                }
                                if (gtvMsg.isNotBlank()) {
                                    Text(gtvMsg, fontSize = 10.5.sp, color = CoralOrange)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { sendKey("source") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Source", fontSize = 10.5.sp, color = CharcoalText) }
                                OutlinedButton(onClick = { sendKey("settings") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Settings", fontSize = 10.5.sp, color = CharcoalText) }
                                OutlinedButton(onClick = { sendKey("power") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Power", fontSize = 10.5.sp, color = Color(0xFFD93025)) }
                            }
                            // D-Pad
                            OutlinedButton(onClick = { sendKey("up") }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(40.dp)) { Text("▲", fontSize = 12.sp, color = CharcoalText) }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { sendKey("left") }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(40.dp)) { Text("◀", fontSize = 12.sp, color = CharcoalText) }
                                Button(onClick = { sendKey("ok") }, colors = ButtonDefaults.buttonColors(containerColor = CoralOrange), shape = CircleShape, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(46.dp)) { Text("OK", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                                OutlinedButton(onClick = { sendKey("right") }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(40.dp)) { Text("▶", fontSize = 12.sp, color = CharcoalText) }
                            }
                            OutlinedButton(onClick = { sendKey("down") }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(40.dp)) { Text("▼", fontSize = 12.sp, color = CharcoalText) }
                            // Nav row
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { sendKey("back") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Back", fontSize = 10.5.sp, color = CharcoalText) }
                                OutlinedButton(onClick = { sendKey("home") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Home", fontSize = 10.5.sp, color = CharcoalText) }
                                OutlinedButton(onClick = { sendKey("menu") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Menu", fontSize = 10.5.sp, color = CharcoalText) }
                            }
                            // Volume + Media row
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { sendKey("volume_down") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Vol-", fontSize = 10.5.sp, color = CharcoalText) }
                                OutlinedButton(onClick = { sendKey("mute") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Mute", fontSize = 10.5.sp, color = CharcoalText) }
                                OutlinedButton(onClick = { sendKey("volume_up") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Vol+", fontSize = 10.5.sp, color = CharcoalText) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { sendKey("prev") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Prev", fontSize = 10.5.sp, color = CharcoalText) }
                                OutlinedButton(onClick = { sendKey("play_pause") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Play/Pause", fontSize = 10.5.sp, color = CoralOrange) }
                                OutlinedButton(onClick = { sendKey("next") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp), modifier = Modifier.height(32.dp)) { Text("Next", fontSize = 10.5.sp, color = CharcoalText) }
                            }
                        }
                    }
                }
                if (statusMsg.isNotBlank()) {
                    Text(statusMsg, fontSize = 12.sp, color = CoralOrange, fontWeight = FontWeight.Medium)
                }
                TextButton(onClick = onSwitchDeviceToTv, modifier = Modifier.fillMaxWidth()) {
                    Text("Switch THIS device to TV Mode", color = MutedText, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (pairing) return@Button
                    pairing = true
                    statusMsg = "Connecting…"
                    scope.launch {
                        val (ok, msg) = ZeroTvClient.pairTv(context, ipInput, ZeroTvConfig.DEFAULT_PORT, codeInput)
                        pairing = false
                        statusMsg = msg
                        if (ok) onPaired(ipInput.trim())
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = CoralOrange)
            ) {
                Text(if (pairing) "Pairing…" else "Login to TV", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = MutedText)
            }
        }
    )
}

@Composable
private fun ZeroTvNodeDashboard(onSwitchToMobile: () -> Unit) {
    val context = LocalContext.current
    val serverState by ZeroTvNodeServer.state.collectAsState()
    var pairCode by remember { mutableStateOf(ZeroTvConfig.getOrCreatePairCode(context)) }
    val localIp = remember { ZeroTvConfig.getLocalIpAddress() }
    val accOk by ZeroAccessibilityService.isConnected.collectAsState()

    val tvPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }
    var showTvPermsPopup by remember { mutableStateOf(false) }

    fun isTvNotifOk(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true

    fun isTvBatteryOk(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    LaunchedEffect(Unit) {
        ZeroTvNodeService.start(context)
        val missingAny = !Settings.canDrawOverlays(context) || !accOk || !isTvNotifOk() || !isTvBatteryOk()
        if (missingAny) {
            showTvPermsPopup = true
        }
    }

    if (showTvPermsPopup) {
        val overlayOk = Settings.canDrawOverlays(context)
        val notifOk = isTvNotifOk()
        val batteryOk = isTvBatteryOk()
        AlertDialog(
            onDismissRequest = { showTvPermsPopup = false },
            containerColor = CardWhite,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text("TV Node Permissions", fontWeight = FontWeight.Bold, color = CharcoalText, fontSize = 18.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(
                        "Allow these on your Android TV so Mobile can control, click, read screen, and show the top notch during tasks.",
                        color = MutedText,
                        fontSize = 12.sp
                    )
                    PermissionRow(
                        title = "Display Over Other Apps",
                        granted = overlayOk,
                        onAllow = {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                            )
                        }
                    )
                    PermissionRow(
                        title = "1. Allow Restricted (App Info)",
                        granted = accOk,
                        onAllow = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        }
                    )
                    PermissionRow(
                        title = "2. Accessibility Control",
                        granted = accOk,
                        onAllow = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        }
                    )
                    PermissionRow(
                        title = "Notifications",
                        granted = notifOk,
                        onAllow = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                tvPermLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                            }
                        }
                    )
                    PermissionRow(
                        title = "Battery Unrestricted",
                        granted = batteryOk,
                        onAllow = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                                )
                            }
                        }
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { showTvPermsPopup = false },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CoralOrange)
                ) {
                    Text("Done", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(WarmBg)
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.zero_logo_orange),
            contentDescription = "Zero TV",
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(18.dp))
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text("Zero Home • TV Node", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = CharcoalText)
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (serverState.running) Color(0xFFEAF7EF) else Color(0xFFFFEFEA))
                .border(1.dp, if (serverState.running) SyncGreen else CoralOrange, RoundedCornerShape(50))
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (serverState.pairedConnected) "MOBILE CONNECTED • ${serverState.lastActivity}"
                else if (serverState.running) "ONLINE • Waiting for Mobile"
                else "STARTING…",
                color = CharcoalText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(22.dp))
        Surface(
            color = CardWhite,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().border(1.dp, BorderLight, RoundedCornerShape(22.dp))
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Enter on your Mobile Zero app", color = MutedText, fontSize = 13.sp)
                Text("IP Address:  $localIp", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = CharcoalText)
                Text(
                    text = pairCode,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = CoralOrange,
                    letterSpacing = 6.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { pairCode = ZeroTvConfig.regeneratePairCode(context) }) {
                        Text("New Code", color = CharcoalText)
                    }
                    Button(
                        onClick = {
                            if (serverState.running) ZeroTvNodeService.stop(context)
                            else ZeroTvNodeService.start(context)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (serverState.running) Color(0xFF2A211F) else CoralOrange)
                    ) {
                        Text(if (serverState.running) "Stop Node" else "Start Node", color = Color.White)
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            ) {
                Text(if (accOk) "Accessibility ✓" else "Accessibility", color = if (accOk) SyncGreen else CoralOrange)
            }
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                }
            ) {
                Text("App Info", color = CharcoalText)
            }
            OutlinedButton(
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                }
            ) {
                Text("Overlay", color = CharcoalText)
            }
        }
        if (!accOk) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Android 14 TV: Open App Info → Allow restricted settings, then turn ON Accessibility.",
                color = MutedText,
                fontSize = 11.5.sp
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        TextButton(onClick = onSwitchToMobile) {
            Text("Switch to Mobile Controller Mode", color = MutedText, fontSize = 12.5.sp)
        }
    }
}
