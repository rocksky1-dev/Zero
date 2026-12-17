package com.zero.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.zero.agent.R

/**
 * Pure native 60fps hardware-accelerated small floating AI cursor using Zero's
 * custom glossy obsidian pointer (22dp). Visible strictly during active AI
 * gestures and fades out automatically when idle.
 */
object ZeroCursorOverlay {

    private var wm: WindowManager? = null
    private var cursorView: CursorView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoHide = Runnable { fadeOutAndRemove() }

    fun moveToAndTap(context: Context, x: Float, y: Float) {
        if (!Settings.canDrawOverlays(context)) return
        mainHandler.post {
            ensureAttached(context.applicationContext)
            cursorView?.alpha = 1f
            cursorView?.glideAndRipple(x, y)
            mainHandler.removeCallbacks(autoHide)
            mainHandler.postDelayed(autoHide, 1000L)
        }
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacks(autoHide)
            fadeOutAndRemove()
        }
    }

    private fun fadeOutAndRemove() {
        val view = cursorView ?: return
        view.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                runCatching { wm?.removeView(view) }
                if (cursorView === view) cursorView = null
            }
            .start()
    }

    private fun ensureAttached(context: Context) {
        if (cursorView != null) return
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = windowManager
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        val v = CursorView(context)
        cursorView = v
        runCatching { windowManager.addView(v, params) }
    }

    private class CursorView(context: Context) : View(context) {
        private var cx = 360f
        private var cy = 640f
        private var rippleProgress = 1f
        private var glideAnim: ValueAnimator? = null
        private var rippleAnim: ValueAnimator? = null

        private val cursorSizePx = dp(22f)
        // Top-left tip offset inside the cropped glossy pointer graphic
        private val tipOffsetX = cursorSizePx * 0.18f
        private val tipOffsetY = cursorSizePx * 0.16f

        private val destRect = RectF()
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val cursorBitmap: Bitmap? = runCatching {
            BitmapFactory.decodeResource(resources, R.drawable.zero_cursor)
        }.getOrNull()

        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF5A36")
            style = Paint.Style.STROKE
            strokeWidth = dp(2.2f)
        }

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        fun glideAndRipple(targetX: Float, targetY: Float) {
            glideAnim?.cancel()
            rippleAnim?.cancel()

            val startX = cx
            val startY = cy
            glideAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 190L
                interpolator = OvershootInterpolator(0.35f)
                addUpdateListener {
                    val f = it.animatedValue as Float
                    cx = startX + (targetX - startX) * f
                    cy = startY + (targetY - startY) * f
                    invalidate()
                }
                start()
            }
            rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 380L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    rippleProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (rippleProgress < 1f) {
                val r = dp(5f) + dp(24f) * rippleProgress
                ripplePaint.alpha = ((1f - rippleProgress) * 210).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, r, ripplePaint)
            }
            val bmp = cursorBitmap ?: return
            val left = cx - tipOffsetX
            val top = cy - tipOffsetY
            destRect.set(left, top, left + cursorSizePx, top + cursorSizePx)
            canvas.drawBitmap(bmp, null, destRect, bitmapPaint)
        }

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    }
}
