package com.zero.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.zero.agent.overlay.ZeroCursorOverlay
import androidx.core.content.FileProvider
import com.zero.agent.agent.SafetyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume

data class ScreenSnapshot(
    val packageName: String,
    val treeText: String,
    val hasPasswordField: Boolean,
    val sensitiveReason: String?,
    val isBlockedBankingApp: Boolean
)

class ZeroAccessibilityService : AccessibilityService() {

    companion object {
        var instance: ZeroAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected = _isConnected.asStateFlow()
    }

    private val nodeBoundsMap = mutableMapOf<String, Rect>()
    private val nodeInfoMap = mutableMapOf<String, AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        // Do not flip _isConnected false on transient system interrupts.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        _isConnected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        _isConnected.value = false
        nodeBoundsMap.clear()
        nodeInfoMap.clear()
    }

    fun getRealScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) return b.width() to b.height()
            } else {
                val pt = android.graphics.Point()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealSize(pt)
                if (pt.x > 0 && pt.y > 0) return pt.x to pt.y
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun captureScreenTree(maxNodes: Int = 80): ScreenSnapshot {
        val root = rootInActiveWindow
            ?: windows?.firstOrNull { it.isActive && it.root != null }?.root
            ?: windows?.maxByOrNull { it.root?.childCount ?: 0 }?.root
            ?: return ScreenSnapshot(
            packageName = "",
            treeText = "No active window",
            hasPasswordField = false,
            sensitiveReason = null,
            isBlockedBankingApp = false
        )

        val pkg = root.packageName?.toString().orEmpty()
        val blocked = SafetyGuard.isBlockedPackage(pkg)
        if (blocked) {
            return ScreenSnapshot(
                packageName = pkg,
                treeText = "[Blocked: Banking/Payment app ($pkg) automation is disabled by default.]",
                hasPasswordField = false,
                sensitiveReason = "Banking or payment app ($pkg) is open. Automation is disabled here by default.",
                isBlockedBankingApp = true
            )
        }

        nodeBoundsMap.clear()
        nodeInfoMap.clear()
        val sb = StringBuilder()
        val rawTextLower = StringBuilder()
        var count = 0
        var hasPassword = false

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || count >= maxNodes) return
            if (node.isPassword) hasPassword = true

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val clickable = node.isClickable
            val editable = node.isEditable

            if (text.isNotEmpty()) rawTextLower.append(text.lowercase()).append(' ')
            if (desc.isNotEmpty()) rawTextLower.append(desc.lowercase()).append(' ')

            if (text.isNotEmpty() || desc.isNotEmpty() || clickable || editable) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val id = "n$count"
                nodeBoundsMap[id] = bounds
                nodeInfoMap[id] = node

                sb.append("[$id] ")
                if (text.isNotEmpty()) sb.append("text='$text' ")
                if (desc.isNotEmpty()) sb.append("desc='$desc' ")
                if (clickable) sb.append("[CLICK] ")
                if (editable) sb.append("[INPUT] ")
                if (node.isPassword) sb.append("[PASSWORD] ")
                sb.append("at(${bounds.centerX()},${bounds.centerY()})\n")
                count++
            }
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i))
            }
        }
        traverse(root)

        val sensitiveReason = SafetyGuard.detectSensitiveScreenReason(hasPassword, rawTextLower.toString())
        return ScreenSnapshot(
            packageName = pkg,
            treeText = sb.toString().ifEmpty { "Empty screen tree" },
            hasPasswordField = hasPassword,
            sensitiveReason = sensitiveReason,
            isBlockedBankingApp = false
        )
    }

    fun resolveCoordinates(nodeId: String?, x: Int?, y: Int?): Pair<Float, Float>? {
        if (!nodeId.isNullOrBlank()) {
            val rect = nodeBoundsMap[nodeId] ?: return null
            return rect.centerX().toFloat() to rect.centerY().toFloat()
        }
        if (x != null && y != null) {
            return x.toFloat() to y.toFloat()
        }
        return null
    }

    fun clickFocusedNode(): Boolean {
        val roots = buildList {
            rootInActiveWindow?.let { add(it) }
            windows?.forEach { it.root?.let { r -> add(r) } }
        }
        fun tryClickChain(start: AccessibilityNodeInfo?): Boolean {
            var cur = start
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                cur = cur.parent
                depth++
            }
            return start?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
        }
        for (root in roots) {
            val f1 = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (f1 != null && tryClickChain(f1)) return true
            val f2 = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            if (f2 != null && tryClickChain(f2)) return true
        }
        fun searchFocused(node: AccessibilityNodeInfo?, seen: IntArray): AccessibilityNodeInfo? {
            if (node == null || seen[0] > 180) return null
            seen[0]++
            if (node.isFocused || node.isSelected || node.isAccessibilityFocused) return node
            for (i in 0 until node.childCount) {
                val found = searchFocused(node.getChild(i), seen)
                if (found != null) return found
            }
            return null
        }
        for (root in roots) {
            val hit = searchFocused(root, intArrayOf(0))
            if (hit != null && tryClickChain(hit)) return true
        }
        return false
    }

    fun tap(nodeId: String?, x: Int?, y: Int?): Boolean {
        val coords = resolveCoordinates(nodeId, x, y)
        if (!nodeId.isNullOrBlank()) {
            val node = nodeInfoMap[nodeId]
            if (node != null && node.isClickable) {
                coords?.let { ZeroCursorOverlay.moveToAndTap(this, it.first, it.second) }
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
        }
        val finalCoords = coords ?: return false
        return tapAt(finalCoords.first, finalCoords.second)
    }

    fun tapAt(x: Float, y: Float): Boolean {
        ZeroCursorOverlay.moveToAndTap(this, x.toFloat(), y.toFloat())
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    suspend fun doubleTap(nodeId: String?, x: Int?, y: Int?): Boolean {
        val coords = resolveCoordinates(nodeId, x, y) ?: return false
        val first = tapAt(coords.first, coords.second)
        delay(90)
        val second = tapAt(coords.first, coords.second)
        return first && second
    }

    fun longPress(nodeId: String?, x: Int?, y: Int?): Boolean {
        val coords = resolveCoordinates(nodeId, x, y) ?: return false
        ZeroCursorOverlay.moveToAndTap(this, coords.first, coords.second)
        val path = Path().apply { moveTo(coords.first, coords.second) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 650L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun typeText(nodeId: String?, text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = if (!nodeId.isNullOrBlank()) {
            nodeInfoMap[nodeId]
        } else {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } ?: return false

        if (target.isPassword) return false
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun clearText(nodeId: String?): Boolean {
        return typeText(nodeId, "")
    }

    fun scrollDirection(direction: String): Boolean {
        val (w, h) = getRealScreenSize()
        val cx = w / 2f
        val cy = h / 2f
        return when (direction.lowercase()) {
            "down" -> swipe(cx, h * 0.78f, cx, h * 0.22f)
            "up" -> swipe(cx, h * 0.22f, cx, h * 0.78f)
            "left" -> swipe(w * 0.82f, cy, w * 0.18f, cy)
            "right" -> swipe(w * 0.18f, cy, w * 0.82f, cy)
            else -> false
        }
    }

    fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long = 280L): Boolean {
        ZeroCursorOverlay.moveToAndTap(this, startX, startY)
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun drag(startX: Float, startY: Float, endX: Float, endY: Float): Boolean {
        return swipe(startX, startY, endX, endY, durationMs = 700L)
    }

    fun pinchZoom(mode: String): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val spread = dm.widthPixels * 0.25f
        val inner = 40f

        val p1 = Path()
        val p2 = Path()
        if (mode.lowercase() == "in") {
            p1.moveTo(cx - spread, cy); p1.lineTo(cx - inner, cy)
            p2.moveTo(cx + spread, cy); p2.lineTo(cx + inner, cy)
        } else {
            p1.moveTo(cx - inner, cy); p1.lineTo(cx - spread, cy)
            p2.moveTo(cx + inner, cy); p2.lineTo(cx + spread, cy)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, 320L))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, 320L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun findOnScreen(query: String): List<String> {
        val snap = captureScreenTree()
        return snap.treeText.lines().filter { it.contains(query, ignoreCase = true) }
    }

    suspend fun waitForText(query: String, timeoutMs: Long = 5000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (findOnScreen(query).isNotEmpty()) return true
            delay(350)
        }
        return false
    }

    suspend fun takeScreenshotSummary(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "Screenshot via Accessibility requires Android 11 (API 30) or higher."
        }
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val hwBitmap = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                    val sizeInfo = if (hwBitmap != null) {
                        val soft = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                        val out = ByteArrayOutputStream()
                        soft.compress(Bitmap.CompressFormat.JPEG, 60, out)
                        val kb = out.size() / 1024
                        soft.recycle()
                        hwBitmap.recycle()
                        screenshot.hardwareBuffer.close()
                        "Captured screenshot (${kb} KB JPEG, ${screenshot.hardwareBuffer.width}x${screenshot.hardwareBuffer.height})."
                    } else {
                        screenshot.hardwareBuffer.close()
                        "Captured screenshot."
                    }
                    if (cont.isActive) cont.resume(sizeInfo)
                }

                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume("Screenshot failed with error code $errorCode.")
                }
            })
        }
    }


    suspend fun captureScreenshotJpegBytes(maxWidth: Int = 1280, quality: Int = 72): ByteArray? {
        return captureScreenshotJpegResult(maxWidth, quality).first
    }

    suspend fun captureScreenshotJpegResult(maxWidth: Int = 1080, quality: Int = 70): Pair<ByteArray?, String?> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null to "Screenshot requires Android 11+ (current SDK ${Build.VERSION.SDK_INT})."
        }
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val bytes = runCatching {
                        val hwBitmap = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        if (hwBitmap != null) {
                            val soft = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                            val scaled = if (soft.width > maxWidth) {
                                val h = (soft.height * (maxWidth.toFloat() / soft.width)).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(soft, maxWidth, h, true).also { soft.recycle() }
                            } else soft
                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                            scaled.recycle()
                            out.toByteArray()
                        } else null
                    }.getOrNull()
                    runCatching { screenshot.hardwareBuffer.close() }
                    if (cont.isActive) {
                        if (bytes != null && bytes.isNotEmpty()) cont.resume(bytes to null)
                        else cont.resume(null to "Failed to encode screenshot buffer to JPEG.")
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val msg = when (errorCode) {
                        1 -> "Screenshot internal error (code 1)."
                        2 -> "Screenshot lacks accessibility access (code 2). Install latest Zero APK and re-enable Accessibility."
                        3 -> "Screenshot interval too short (code 3). Try again in 1 second."
                        4 -> "Invalid display for screenshot (code 4)."
                        5 -> "Secure window blocked screenshot (code 5)."
                        else -> "Screenshot failed with error code $errorCode."
                    }
                    if (cont.isActive) cont.resume(null to msg)
                }
            })
        }
    }

    // --- APPS TOOLS ---
    fun listInstalledApps(query: String? = null): List<String> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { "${it.loadLabel(pm)} (${it.activityInfo.packageName})" }
            .distinct()
            .filter { query.isNullOrBlank() || it.contains(query, ignoreCase = true) }
            .sorted()
            .take(50)
    }

    fun openApp(appNameOrPkg: String): Pair<Boolean, String> {
        if (SafetyGuard.isBlockedAppName(appNameOrPkg) || SafetyGuard.isBlockedPackage(appNameOrPkg)) {
            return false to "Blocked: Banking and payment apps cannot be automated by default."
        }
        val pm = packageManager
        val direct = pm.getLaunchIntentForPackage(appNameOrPkg)
        if (direct != null) {
            direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(direct)
            return true to "Opened $appNameOrPkg."
        }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        val matches = apps.filter { it.loadLabel(pm).toString().contains(appNameOrPkg, ignoreCase = true) }
        if (matches.isEmpty()) return false to "No installed app matched '$appNameOrPkg'."
        val chosen = matches.first()
        val pkg = chosen.activityInfo.packageName
        if (SafetyGuard.isBlockedPackage(pkg)) {
            return false to "Blocked: $pkg is a banking/payment app."
        }
        val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: return false to "Cannot launch $pkg."
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launchIntent)
        return true to "Opened ${chosen.loadLabel(pm)} ($pkg)."
    }

    fun getAppInfo(packageName: String): String {
        val pm = packageManager
        return runCatching {
            val info = pm.getPackageInfo(packageName, 0)
            val label = info.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: packageName
            "App: $label | Package: $packageName | Version: ${info.versionName}"
        }.getOrElse { "Package '$packageName' not found." }
    }

    fun openLink(url: String): Boolean {
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
        return true
    }

    fun shareText(text: String): Boolean {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(intent, "Share via").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(chooser)
        return true
    }

    fun requestInstallApk(apkPath: String): Pair<Boolean, String> {
        val file = File(apkPath)
        if (!file.exists()) return false to "APK file not found at $apkPath."
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
        return true to "Opened system installer for ${file.name}."
    }

    fun requestUninstallApp(pkg: String): Boolean {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
        return true
    }

    fun openAppSettings(pkg: String): Boolean {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
        return true
    }
}
