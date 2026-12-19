package com.zero.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.zero.agent.R
import kotlin.math.sin

/**
 * Compact, sleek 60fps Dynamic Island pill inside a fixed transparent overlay container.
 * - Idle: 32dp static transparent Zero icon.
 * - Active: 166x34dp pill with 1:1 transparent animated WebP (no rotation, no wave).
 * - Listening: 166x34dp pill with WebP animation + real mic-reactive waveform.
 * - Tap pill: compact 196x72dp card with clear [Off] (stops task & Auto-Pilot) and [Open] buttons.
 */
class DynamicIslandPillView(
    context: Context,
    private val onOffClick: () -> Unit,
    private val onOpenAppClick: () -> Unit,
    private val onAccessibilityClick: () -> Unit
) : FrameLayout(context) {

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
    }
    private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.2f)
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leftGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val pillRect = RectF()
    private val clipPath = Path()

    private var wavePhase = 0f
    private var targetAudioLevel = 0f
    private var smoothedAudioLevel = 0f

    private var isActiveState = false
    private var isListeningState = false
    private var isAccessibilityOffState = false
    private var isExpandedControls = false

    // Sleek compact dimensions
    private val collapsedSize = dp(30f)
    private val activeW = dp(114f)
    private val activeH = dp(28f)
    private val expandedW = dp(152f)
    private val expandedH = dp(62f)

    private var currentW = collapsedSize
    private var currentH = collapsedSize
    private var widthAnim: ValueAnimator? = null
    private var heightAnim: ValueAnimator? = null

    private val topRow: LinearLayout
    private val expandedRow: LinearLayout
    private val logoContainer: FrameLayout
    private val statusText: TextView
    private val waveformView: View
    private val staticLogoIcon: ImageView
    private var animLogoView: ImageView? = null
    private var animatedDrawable: AnimatedImageDrawable? = null

    private val waveAnimator: ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            if (isListeningState) {
                val factor = if (targetAudioLevel > smoothedAudioLevel) 0.42f else 0.16f
                smoothedAudioLevel += (targetAudioLevel - smoothedAudioLevel) * factor
                wavePhase += 0.24f
                if (waveformView.alpha > 0.02f) waveformView.invalidate()
            }
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false

        val contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            setPadding(dp(6f).toInt(), dp(5f).toInt(), dp(6f).toInt(), dp(4f).toInt())
        }

        topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(18f).toInt()
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }

        logoContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18f).toInt(), dp(18f).toInt())
        }

        staticLogoIcon = ImageView(context).apply {
            setImageResource(R.drawable.zero_logo_transparent)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        logoContainer.addView(staticLogoIcon)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val source = ImageDecoder.createSource(resources, R.drawable.zero_notch_anim)
                val drawable = ImageDecoder.decodeDrawable(source)
                if (drawable is AnimatedImageDrawable) {
                    drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    animatedDrawable = drawable
                    animLogoView = ImageView(context).apply {
                        setImageDrawable(drawable)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        visibility = GONE
                        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                    }
                    logoContainer.addView(animLogoView)
                }
            }
        }

        statusText = TextView(context).apply {
            text = "Zero"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            maxWidth = dp(78f).toInt()
            gravity = Gravity.CENTER_VERTICAL
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6f).toInt(), 0, dp(2f).toInt(), 0)
            alpha = 0f
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        waveformView = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val barCount = 4
                val barW = dp(2.4f)
                val gap = dp(2.4f)
                val totalW = barCount * barW + (barCount - 1) * gap
                val startX = (width - totalW) / 2f
                val cy = height / 2f
                val baseWeights = floatArrayOf(0.50f, 0.90f, 1.0f, 0.58f)
                val amp = smoothedAudioLevel.coerceIn(0f, 1f)

                for (i in 0 until barCount) {
                    val ripple = 0.72f + 0.28f * sin(wavePhase + i * 1.15f).toFloat()
                    val energy = amp * baseWeights[i] * ripple
                    val minH = dp(2.8f)
                    val barH = (minH + (height * 0.88f - minH) * energy).coerceIn(minH, height.toFloat())
                    val left = startX + i * (barW + gap)
                    val top = cy - barH / 2f
                    wavePaint.shader = LinearGradient(
                        left, top, left, top + barH,
                        intArrayOf(Color.parseColor("#FFD27D"), Color.parseColor("#FF5A1F")),
                        null, Shader.TileMode.CLAMP
                    )
                    canvas.drawRoundRect(left, top, left + barW, top + barH, barW / 2f, barW / 2f, wavePaint)
                }
            }
        }.apply {
            alpha = 0f
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(dp(24f).toInt(), dp(15f).toInt())
        }

        topRow.addView(logoContainer)
        topRow.addView(statusText)
        topRow.addView(waveformView)

        expandedRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            alpha = 0f
            visibility = GONE
            setPadding(0, dp(7f).toInt(), 0, dp(1f).toInt())
        }
        expandedRow.addView(makeChip("Off", Color.parseColor("#FF5A36"), Color.WHITE) {
            toggleControls(false)
            onOffClick()
        })
        expandedRow.addView(spacer(dp(6f).toInt()))
        expandedRow.addView(makeChip("Open", Color.parseColor("#2A211F"), Color.WHITE) {
            toggleControls(false)
            onOpenAppClick()
        })

        contentColumn.addView(topRow)
        contentColumn.addView(expandedRow)
        addView(contentColumn)

        updatePillRect()
        setOnClickListener {
            if (isAccessibilityOffState) {
                onAccessibilityClick()
            } else {
                toggleControls(!isExpandedControls)
            }
        }
    }

    fun getCurrentPillBounds(out: RectF) {
        out.set(pillRect)
    }

    fun updateAudioLevel(level: Float) {
        targetAudioLevel = level.coerceIn(0f, 1f)
    }

    fun updateStatus(status: OverlayStatus) {
        val showPill = status.isActive || status.isListening || isExpandedControls
        isActiveState = status.isActive
        isListeningState = status.isListening
        isAccessibilityOffState = status.isAccessibilityOff

        if (status.isActive && !status.isListening) {
            statusText.text = status.text
        } else if (isExpandedControls) {
            statusText.text = "Zero"
        }

        val shouldAnimateLogo = (status.isActive || status.isListening) && animatedDrawable != null && animLogoView != null
        if (shouldAnimateLogo) {
            staticLogoIcon.visibility = GONE
            animLogoView?.visibility = VISIBLE
            if (animatedDrawable?.isRunning != true) animatedDrawable?.start()
        } else {
            animatedDrawable?.stop()
            animLogoView?.visibility = GONE
            staticLogoIcon.visibility = VISIBLE
        }

        if (status.isListening) {
            if (!waveAnimator.isStarted) waveAnimator.start()
        } else {
            waveAnimator.cancel()
            targetAudioLevel = 0f
            smoothedAudioLevel = 0f
        }

        invalidate()
        animateGeometry(showPill = showPill, showControls = isExpandedControls, showWave = status.isListening)
    }

    private fun toggleControls(expand: Boolean) {
        isExpandedControls = expand
        val showPill = isActiveState || isListeningState || isExpandedControls
        if (expand && !isActiveState && !isListeningState) {
            statusText.text = "Zero"
        }
        animateGeometry(showPill = showPill, showControls = expand, showWave = isListeningState)
    }

    private fun animateGeometry(showPill: Boolean, showControls: Boolean, showWave: Boolean) {
        val targetW = when {
            showControls -> expandedW
            showPill -> activeW
            else -> collapsedSize
        }
        val targetH = when {
            showControls -> expandedH
            showPill -> activeH
            else -> collapsedSize
        }

        widthAnim?.cancel()
        heightAnim?.cancel()

        val interp = if (showPill || showControls) OvershootInterpolator(0.5f) else DecelerateInterpolator(1.6f)
        val dur = if (showPill || showControls) 280L else 220L

        widthAnim = ValueAnimator.ofFloat(currentW, targetW).apply {
            duration = dur
            interpolator = interp
            addUpdateListener {
                currentW = it.animatedValue as Float
                updatePillRect()
                invalidate()
            }
            start()
        }
        heightAnim = ValueAnimator.ofFloat(currentH, targetH).apply {
            duration = dur
            interpolator = interp
            addUpdateListener {
                currentH = it.animatedValue as Float
                updatePillRect()
                invalidate()
            }
            start()
        }

        if (showPill) {
            statusText.visibility = VISIBLE
            statusText.animate().alpha(1f).setDuration(180).start()
        } else {
            statusText.animate().alpha(0f).setDuration(110).withEndAction {
                if (!isActiveState && !isListeningState && !isExpandedControls) statusText.visibility = GONE
            }.start()
        }

        if (showWave) {
            waveformView.visibility = VISIBLE
            waveformView.animate().alpha(1f).setDuration(160).start()
        } else {
            waveformView.animate().alpha(0f).setDuration(110).withEndAction {
                if (!isListeningState) waveformView.visibility = GONE
            }.start()
        }

        if (showControls) {
            expandedRow.visibility = VISIBLE
            expandedRow.animate().alpha(1f).setStartDelay(60).setDuration(160).start()
        } else {
            expandedRow.animate().alpha(0f).setStartDelay(0).setDuration(90).withEndAction {
                if (!isExpandedControls) expandedRow.visibility = GONE
            }.start()
        }
    }

    private fun updatePillRect() {
        val cx = width / 2f
        val left = (cx - currentW / 2f).coerceAtLeast(dp(2f))
        val right = (cx + currentW / 2f).coerceAtMost(width - dp(2f))
        val top = dp(2f)
        val bottom = (top + currentH).coerceAtMost(height - dp(2f))
        pillRect.set(left, top, right, bottom)
        val radius = ((bottom - top) / 2f).coerceAtMost(dp(18f))
        clipPath.reset()
        clipPath.addRoundRect(pillRect, radius, radius, Path.Direction.CW)

        if (width > 0 && height > 0) {
            bodyPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(
                    Color.parseColor("#1C1311"),
                    Color.parseColor("#0D0908"),
                    Color.parseColor("#180F0C")
                ),
                null, Shader.TileMode.CLAMP
            )
            leftGlowPaint.shader = RadialGradient(
                left + dp(16f), (top + bottom) / 2f, (bottom - top) * 1.1f,
                intArrayOf(Color.parseColor("#80FF5A1F"), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            rightGlowPaint.shader = RadialGradient(
                right - dp(16f), (top + bottom) / 2f, (bottom - top) * 1.0f,
                intArrayOf(Color.parseColor("#5AFF6A1A"), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            sheenPaint.shader = LinearGradient(
                0f, top, 0f, top + (bottom - top) * 0.45f,
                intArrayOf(Color.parseColor("#32FFFFFF"), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            borderPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(
                    Color.parseColor("#FF7A45"),
                    Color.parseColor("#FF5A1F"),
                    Color.parseColor("#6E2A16")
                ),
                null, Shader.TileMode.CLAMP
            )
            innerGlowPaint.shader = borderPaint.shader
        }
    }

    fun releaseResources() {
        waveAnimator.cancel()
        animatedDrawable?.stop()
        widthAnim?.cancel()
        heightAnim?.cancel()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updatePillRect()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (pillRect.isEmpty) updatePillRect()
        val radius = (pillRect.height() / 2f).coerceAtMost(dp(18f))

        canvas.drawRoundRect(pillRect, radius, radius, bodyPaint)

        canvas.save()
        canvas.clipPath(clipPath)
        if (isActiveState || isListeningState || isExpandedControls) {
            canvas.drawRect(pillRect, leftGlowPaint)
            canvas.drawRect(pillRect, rightGlowPaint)
        }
        canvas.drawRect(pillRect.left, pillRect.top, pillRect.right, pillRect.top + pillRect.height() * 0.42f, sheenPaint)
        super.dispatchDraw(canvas)
        canvas.restore()

        innerGlowPaint.alpha = if (isActiveState || isListeningState) 65 else 28
        canvas.drawRoundRect(pillRect, radius, radius, innerGlowPaint)

        borderPaint.alpha = if (isActiveState || isListeningState) 225 else 140
        canvas.drawRoundRect(pillRect, radius, radius, borderPaint)
    }

    private fun makeChip(label: String, bgColor: Int, textColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(14f).toInt(), dp(5f).toInt(), dp(14f).toInt(), dp(5f).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(50f)
                setColor(bgColor)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun spacer(widthPx: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(widthPx, 1)
    }

    private fun dp(value: Float): Float {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
    }
}
