package com.zero.agent.tv

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import android.view.KeyEvent
import com.zero.agent.accessibility.ZeroAccessibilityService
import com.zero.agent.overlay.ZeroCursorOverlay
import com.zero.agent.overlay.ZeroFloatingService
import com.zero.agent.overlay.ZeroOverlayState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket

data class TvServerState(
    val running: Boolean = false,
    val lastClientIp: String = "",
    val lastActivity: String = "Waiting for Mobile…",
    val pairedConnected: Boolean = false
)

object ZeroTvNodeServer {
    private val _state = MutableStateFlow(TvServerState())
    val state = _state.asStateFlow()

    private var serverSocket: ServerSocket? = null
    @Volatile
    private var appContextRef: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoHideRunnable = Runnable {
        ZeroOverlayState.setIdle()
    }

    private fun showNotchForTask(text: String, timeoutMs: Long = 14_000L) {
        val ctx = appContextRef
        if (ctx != null && !ZeroFloatingService.isAttached) {
            runCatching { ZeroFloatingService.start(ctx) }
        }
        mainHandler.removeCallbacks(autoHideRunnable)
        ZeroOverlayState.setActing(text)
        mainHandler.postDelayed(autoHideRunnable, timeoutMs)
    }

    private fun dispatchMediaKey(am: AudioManager, keyCode: Int): Boolean {
        return runCatching {
            val now = System.currentTimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            true
        }.getOrDefault(false)
    }

    private fun tryInputKeyEvent(keyCode: Int): Boolean {
        return runCatching {
            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", "input keyevent $keyCode"))
            proc.waitFor() == 0
        }.getOrDefault(false)
    }

    private fun hideNotchNow() {
        mainHandler.removeCallbacks(autoHideRunnable)
        ZeroOverlayState.setIdle()
    }

    fun start(context: Context, port: Int = ZeroTvConfig.DEFAULT_PORT) {
        if (_state.value.running) return
        val appCtx = context.applicationContext
        appContextRef = appCtx
        scope.launch {
            runCatching {
                val ss = ServerSocket(port)
                serverSocket = ss
                _state.value = TvServerState(running = true, lastActivity = "TV Node Online")
                hideNotchNow()
                while (!ss.isClosed) {
                    val client = runCatching { ss.accept() }.getOrNull() ?: break
                    scope.launch { handleClient(appCtx, client) }
                }
            }.onFailure {
                _state.value = TvServerState(running = false, lastActivity = "Error: ${it.message}")
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        hideNotchNow()
        _state.value = TvServerState(running = false, lastActivity = "Stopped")
    }

    private fun handleClient(context: Context, socket: Socket) {
        socket.use { s ->
            s.soTimeout = 20_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore("?")

            val headers = mutableMapOf<String, String>()
            var contentLen = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase()
                    val v = line.substring(colon + 1).trim()
                    headers[k] = v
                    if (k == "content-length") contentLen = v.toIntOrNull() ?: 0
                }
            }
            val bodyStr = if (contentLen > 0) {
                val buf = CharArray(contentLen.coerceAtMost(64_000))
                var read = 0
                while (read < buf.size) {
                    val r = reader.read(buf, read, buf.size - read)
                    if (r == -1) break
                    read += r
                }
                String(buf, 0, read)
            } else ""

            val clientIp = s.inetAddress?.hostAddress ?: ""
            val resp = route(context, method, path, headers, bodyStr, clientIp)
            val respBytes = resp.toString().toByteArray(Charsets.UTF_8)
            val out = s.getOutputStream()
            val httpHead = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${respBytes.size}\r\nConnection: close\r\n\r\n"
            out.write(httpHead.toByteArray(Charsets.UTF_8))
            out.write(respBytes)
            out.flush()
        }
    }

    private fun route(
        context: Context,
        method: String,
        path: String,
        headers: Map<String, String>,
        bodyStr: String,
        clientIp: String
    ): JSONObject {
        if (method == "GET" && path == "/ping") {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val dm = context.resources.displayMetrics
            val svc = ZeroAccessibilityService.instance
            val curPkg = runCatching { svc?.rootInActiveWindow?.packageName?.toString() ?: "" }.getOrDefault("")
            return JSONObject()
                .put("ok", true)
                .put("role", "tv")
                .put("tv_on", pm?.isInteractive ?: true)
                .put("accessibility_ok", svc != null)
                .put("current_package", curPkg)
                .put("model", Build.MODEL)
                .put("android_version", Build.VERSION.RELEASE)
                .put("resolution", if (svc != null) svc.getRealScreenSize().let { "${it.first}x${it.second}" } else "${dm.widthPixels}x${dm.heightPixels}")
                .put("screen_width", if (svc != null) svc.getRealScreenSize().first else dm.widthPixels)
                .put("screen_height", if (svc != null) svc.getRealScreenSize().second else dm.heightPixels)
        }

        if (method == "POST" && path == "/pair") {
            val json = runCatching { JSONObject(bodyStr) }.getOrElse { JSONObject() }
            val code = json.optString("code").trim()
            val expected = ZeroTvConfig.getOrCreatePairCode(context)
            return if (code == expected) {
                val token = ZeroTvConfig.getOrCreateServerToken(context)
                _state.value = _state.value.copy(
                    lastClientIp = clientIp,
                    pairedConnected = true,
                    lastActivity = "Mobile Paired ($clientIp)"
                )
                hideNotchNow()
                JSONObject().put("ok", true).put("token", token).put("model", Build.MODEL)
            } else {
                JSONObject().put("ok", false).put("error", "Invalid 6-digit pairing code.")
            }
        }

        if (method == "POST" && path == "/action") {
            val token = headers["x-zero-token"] ?: ""
            val expected = ZeroTvConfig.getOrCreateServerToken(context)
            if (token != expected) {
                return JSONObject().put("ok", false).put("error", "Unauthorized. Pair your Mobile with TV again.")
            }
            val json = runCatching { JSONObject(bodyStr) }.getOrElse { JSONObject() }
            val action = json.optString("action")
            val args = json.optJSONObject("args") ?: JSONObject()
            _state.value = _state.value.copy(lastClientIp = clientIp, pairedConnected = true, lastActivity = action)
            return executeTvAction(context, action, args)
        }

        return JSONObject().put("ok", false).put("error", "Unknown endpoint")
    }

    private fun executeTvAction(context: Context, action: String, args: JSONObject): JSONObject {
        return runCatching {
            val svc = ZeroAccessibilityService.instance
            when (action) {
                "tv_task_end" -> {
                    hideNotchNow()
                    _state.value = _state.value.copy(lastActivity = "Idle")
                    JSONObject().put("ok", true).put("notch", "hidden")
                }

                "tv_notch_status" -> {
                    val hide = args.optBoolean("hide", false)
                    val text = args.optString("text", "").trim()
                    if (hide || text.isEmpty() || text.equals("idle", true) || text.equals("done", true)) {
                        hideNotchNow()
                        JSONObject().put("ok", true).put("notch", "hidden")
                    } else {
                        showNotchForTask(text)
                        JSONObject().put("ok", true).put("notch", text)
                    }
                }

                "tv_read_screen" -> {
                    if (svc == null) return@runCatching JSONObject().put("ok", false).put("error", "Enable Zero Accessibility on TV.")
                    showNotchForTask("Reading TV")
                    val snap = svc.captureScreenTree(maxNodes = 120)
                    val (rw, rh) = svc.getRealScreenSize()
                    JSONObject().put("ok", true)
                        .put("package", snap.packageName)
                        .put("screen_width", rw)
                        .put("screen_height", rh)
                        .put("screen", snap.treeText)
                }

                "tv_tap" -> {
                    if (svc == null) return@runCatching JSONObject().put("ok", false).put("error", "Enable Zero Accessibility on TV.")
                    val nodeId = args.optString("node_id").takeIf { it.isNotBlank() }
                    val x = if (args.has("x")) args.optInt("x") else null
                    val y = if (args.has("y")) args.optInt("y") else null
                    val coords = svc.resolveCoordinates(nodeId, x, y)
                    if (coords != null) {
                        ZeroCursorOverlay.moveToAndTap(context, coords.first, coords.second)
                    }
                    showNotchForTask("Clicking")
                    val (tw, th) = svc.getRealScreenSize()
                    val curPkg = runCatching { svc.rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")
                    val isLeanbackYt = curPkg.contains("youtube.tv", ignoreCase = true)
                    val ok = if (isLeanbackYt) {
                        tryInputKeyEvent(KeyEvent.KEYCODE_DPAD_CENTER) || svc.clickFocusedNode() || svc.tap(nodeId, x, y)
                    } else {
                        svc.tap(nodeId, x, y) || (nodeId == null && svc.clickFocusedNode())
                    }
                    val after = svc.captureScreenTree(maxNodes = 80)
                    JSONObject().put("ok", ok)
                        .put("tapped_x", coords?.first?.toInt() ?: -1)
                        .put("tapped_y", coords?.second?.toInt() ?: -1)
                        .put("screen_width", tw)
                        .put("screen_height", th)
                        .put("post_package", after.packageName)
                        .put("screen_after", after.treeText)
                }

                "tv_type_text" -> {
                    if (svc == null) return@runCatching JSONObject().put("ok", false).put("error", "Enable Zero Accessibility on TV.")
                    val nodeId = args.optString("node_id").takeIf { it.isNotBlank() }
                    val text = args.optString("text")
                    showNotchForTask("Typing")
                    val ok = svc.typeText(nodeId, text)
                    JSONObject().put("ok", ok).put("typed", text)
                }

                "tv_scroll" -> {
                    if (svc == null) return@runCatching JSONObject().put("ok", false).put("error", "Enable Zero Accessibility on TV.")
                    val dir = args.optString("direction", "down")
                    showNotchForTask("Scrolling")
                    val ok = svc.scrollDirection(dir)
                    JSONObject().put("ok", ok).put("direction", dir)
                }

                "tv_press_key" -> {
                    val key = args.optString("key", "home").trim().lowercase()
                    val count = args.optInt("count", 1).coerceIn(1, 15)
                    val gapMs = args.optLong("delay_ms", 140L).coerceIn(60L, 600L)
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    showNotchForTask(if (count > 1) "$key x$count" else key)
                    var method = "none"
                    var lastOk = false
                    var pressed = 0
                    for (step in 1..count) {
                        val stepOk = when (key) {
                        "home" -> { method = "global"; svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: tryInputKeyEvent(KeyEvent.KEYCODE_HOME) }
                        "back" -> { method = "global"; svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: tryInputKeyEvent(KeyEvent.KEYCODE_BACK) }
                        "recents" -> { method = "global"; svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) ?: tryInputKeyEvent(KeyEvent.KEYCODE_APP_SWITCH) }
                        "volume_up" -> { method = "audio"; am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); true }
                        "volume_down" -> { method = "audio"; am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); true }
                        "mute" -> { method = "audio"; am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI); true }
                        "play_pause" -> { method = "media"; dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
                        "play" -> { method = "media"; dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY) }
                        "pause" -> { method = "media"; dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE) }
                        "next" -> { method = "media"; dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT) }
                        "prev", "previous" -> { method = "media"; dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
                        "ok", "center", "enter", "select" -> {
                            val keyOk = tryInputKeyEvent(KeyEvent.KEYCODE_DPAD_CENTER)
                            if (keyOk) { method = "keyevent"; true }
                            else { method = "a11y_focus_click"; svc?.clickFocusedNode() ?: false }
                        }
                        "up" -> {
                            if (tryInputKeyEvent(KeyEvent.KEYCODE_DPAD_UP)) { method = "keyevent"; true }
                            else { method = "scroll_fallback"; svc?.scrollDirection("up") ?: false }
                        }
                        "down" -> {
                            if (tryInputKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN)) { method = "keyevent"; true }
                            else { method = "scroll_fallback"; svc?.scrollDirection("down") ?: false }
                        }
                        "left" -> {
                            if (tryInputKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT)) { method = "keyevent"; true }
                            else { method = "scroll_fallback"; svc?.scrollDirection("left") ?: false }
                        }
                        "right" -> {
                            if (tryInputKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT)) { method = "keyevent"; true }
                            else { method = "scroll_fallback"; svc?.scrollDirection("right") ?: false }
                        }
                        "menu" -> { method = "keyevent"; tryInputKeyEvent(KeyEvent.KEYCODE_MENU) }
                        "source", "input" -> { method = "keyevent"; tryInputKeyEvent(KeyEvent.KEYCODE_TV_INPUT) }
                        "power", "sleep" -> { method = "keyevent"; tryInputKeyEvent(KeyEvent.KEYCODE_SLEEP) || tryInputKeyEvent(KeyEvent.KEYCODE_POWER) }
                        "channel_up", "ch_up" -> { method = "keyevent"; tryInputKeyEvent(KeyEvent.KEYCODE_CHANNEL_UP) }
                        "channel_down", "ch_down" -> { method = "keyevent"; tryInputKeyEvent(KeyEvent.KEYCODE_CHANNEL_DOWN) }
                        "settings" -> {
                            method = "intent"
                            runCatching {
                                context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                true
                            }.getOrDefault(false)
                        }
                        "youtube" -> {
                            method = "intent"
                            val li = context.packageManager.getLaunchIntentForPackage("com.google.android.youtube.tv")
                            if (li != null) { li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(li); true } else false
                        }
                        else -> false
                        }
                        lastOk = stepOk
                        if (stepOk) pressed++
                        if (step < count) runCatching { Thread.sleep(gapMs) }
                    }
                    JSONObject().put("ok", lastOk).put("key", key).put("count", count).put("pressed_count", pressed).put("method", method)
                }

                "tv_open_app" -> {
                    val name = args.optString("app_name")
                    showNotchForTask("Open $name")
                    val res = svc?.openApp(name) ?: run {
                        val direct = context.packageManager.getLaunchIntentForPackage(name)
                        if (direct != null) {
                            direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(direct)
                            true to "Opened $name"
                        } else false to "Enable Zero Accessibility on TV to open apps by name."
                    }
                    JSONObject().put("ok", res.first).put("message", res.second)
                }

                "tv_play_youtube" -> {
                    val query = args.optString("query").trim()
                    val url = args.optString("url").trim()
                    showNotchForTask("YouTube")
                    val intent = if (url.isNotBlank()) {
                        Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    } else {
                        Intent(Intent.ACTION_SEARCH).apply {
                            setPackage("com.google.android.youtube.tv")
                            putExtra("query", query)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                    val started = runCatching { context.startActivity(intent); true }.getOrDefault(false)
                    if (!started) {
                        val fallback = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                        context.startActivity(fallback)
                    }
                    JSONObject().put("ok", true).put("message", "Launched YouTube for '$query' on TV.")
                }

                "tv_screenshot" -> {
                    if (svc == null) return@runCatching JSONObject().put("ok", false).put("error", "Enable Zero Accessibility on TV.")
                    showNotchForTask("Screenshot")
                    val snap = svc.captureScreenTree(maxNodes = 120)
                    val (sw, sh) = svc.getRealScreenSize()
                    val (jpegBytes, errMsg) = runBlocking { svc.captureScreenshotJpegResult(maxWidth = 1080, quality = 70) }
                    val res = JSONObject()
                        .put("package", snap.packageName)
                        .put("screen_width", sw)
                        .put("screen_height", sh)
                        .put("screen", snap.treeText)
                    if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                        res.put("ok", true)
                        res.put("image_base64", Base64.encodeToString(jpegBytes, Base64.NO_WRAP))
                        res.put("size_bytes", jpegBytes.size)
                    } else {
                        res.put("ok", false)
                        res.put("error", errMsg ?: "TV screenshot failed.")
                    }
                    res
                }

                else -> JSONObject().put("ok", false).put("error", "Unknown TV action: $action")
            }
        }.getOrElse {
            JSONObject().put("ok", false).put("error", it.message ?: "TV action failed")
        }
    }
}
