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
 * 60fps Dynamic Island pill inside a fixed transparent overlay container.
 * - Idle: static transparent Zero icon (zero rotation, zero wave).
 * - Active: transparent 1:1 animated WebP loop (zero_notch_anim.webp), no rotation, no wave.
 * - Listening: transparent 1:1 animated WebP loop + live mic-reactive waveform bars.
 */
class DynamicIslandPillView(
    context: Context,
    private val onStopClick: () -> Unit,
    private val onOpenAppClick: () -> Unit,
    private val onDismissClick: () -> Unit
) : FrameLayout(context) {

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
    }
    private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(4.2f)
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
    private var isExpandedControls = false

    // Smooth animated pill geometry (no WindowManager layout thrashing!)
    private var currentW = dp(40f)
    private var currentH = dp(40f)
    private var widthAnim: ValueAnimator? = null
    private var heightAnim: ValueAnimator? = null

    private val collapsedSize = dp(40f)
    private val activeW = dp(212f)
    private val activeH = dp(42f)
    private val expandedW = dp(248f)
    private val expandedH = dp(86f)

    private val topRow: LinearLayout
    private val expandedRow: LinearLayout
    private val logoContainer: FrameLayout
    private val statusText: TextView
    private val waveformView: View
    private val staticLogoIcon: ImageView
    private var animLogoView: ImageView? = null
    private var animatedDrawable: AnimatedImageDrawable? = null

    // Runs ONLY while listening to drive the mic-reactive waveform smoothly at 60fps.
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
            layoutParams = LayoutParams(expandedW.toInt(), LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            setPadding(dp(10f).toInt(), dp(7f).toInt(), dp(10f).toInt(), dp(6f).toInt())
        }

        topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(28f).toInt()
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }

        logoContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26f).toInt(), dp(26f).toInt())
        }

        // Static transparent logo (shown when idle or as API < 28 fallback)
        staticLogoIcon = ImageView(context).apply {
            setImageResource(R.drawable.zero_logo_transparent)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        logoContainer.addView(staticLogoIcon)

        // Native transparent 1:1 animated WebP (no black video background, no rotation!)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(9f).toInt(), 0, dp(9f).toInt(), 0)
            alpha = 0f
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(dp(120f).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        // Audio-reactive waveform (visible ONLY while Listening)
        waveformView = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val barCount = 5
                val barW = dp(3.0f)
                val gap = dp(3.0f)
                val totalW = barCount * barW + (barCount - 1) * gap
                val startX = (width - totalW) / 2f
                val cy = height / 2f
                val baseWeights = floatArrayOf(0.45f, 0.78f, 1.0f, 0.76f, 0.44f)
                val amp = smoothedAudioLevel.coerceIn(0f, 1f)

                for (i in 0 until barCount) {
                    val ripple = 0.72f + 0.28f * sin(wavePhase + i * 1.15f).toFloat()
                    val energy = amp * baseWeights[i] * ripple
                    val minH = dp(3.2f)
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
            layoutParams = LinearLayout.LayoutParams(dp(32f).toInt(), dp(20f).toInt())
        }

        topRow.addView(logoContainer)
        topRow.addView(statusText)
        topRow.addView(waveformView)

        expandedRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            alpha = 0f
            visibility = GONE
            setPadding(0, dp(10f).toInt(), 0, dp(2f).toInt())
        }
        expandedRow.addView(makeChip("Stop", Color.parseColor("#FF5A36"), Color.WHITE) {
            onStopClick()
            toggleControls(false)
        })
        expandedRow.addView(spacer(dp(8f).toInt()))
        expandedRow.addView(makeChip("Open Zero", Color.parseColor("#2A211F"), Color.WHITE) {
            onOpenAppClick()
            toggleControls(false)
        })
        expandedRow.addView(spacer(dp(8f).toInt()))
        expandedRow.addView(makeChip("Hide", Color.parseColor("#1D1716"), Color.parseColor("#CFC7C2")) {
            onDismissClick()
        })

        contentColumn.addView(topRow)
        contentColumn.addView(expandedRow)
        addView(contentColumn)

        updatePillRect()
        setOnClickListener { toggleControls(!isExpandedControls) }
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

        if (status.isActive || status.isListening) {
            statusText.text = status.text
        } else if (isExpandedControls) {
            statusText.text = "Zero"
        }

        // Toggle between static transparent logo (idle) and 1:1 transparent WebP loop (active/listening)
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

        // Waveform runs & appears ONLY while Listening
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

        val interp = if (showPill || showControls) OvershootInterpolator(0.55f) else DecelerateInterpolator(1.6f)
        val dur = if (showPill || showControls) 320L else 240L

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
            statusText.animate().alpha(1f).setDuration(200).start()
        } else {
            statusText.animate().alpha(0f).setDuration(120).withEndAction {
                if (!isActiveState && !isListeningState && !isExpandedControls) statusText.visibility = GONE
            }.start()
        }

        if (showWave) {
            waveformView.visibility = VISIBLE
            waveformView.animate().alpha(1f).setDuration(180).start()
        } else {
            waveformView.animate().alpha(0f).setDuration(120).withEndAction {
                if (!isListeningState) waveformView.visibility = GONE
            }.start()
        }

        if (showControls) {
            expandedRow.visibility = VISIBLE
            expandedRow.animate().alpha(1f).setStartDelay(70).setDuration(180).start()
        } else {
            expandedRow.animate().alpha(0f).setStartDelay(0).setDuration(100).withEndAction {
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
        val radius = ((bottom - top) / 2f).coerceAtMost(dp(22f))
        clipPath.reset()
        clipPath.addRoundRect(pillRect, radius, radius, Path.Direction.CW)

        if (width > 0 && height > 0) {
            bodyPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(
                    Color.parseColor("#1C1311"),
                    Color.parseColor("#0E0908"),
                    Color.parseColor("#1A100D")
                ),
                null, Shader.TileMode.CLAMP
            )
            leftGlowPaint.shader = RadialGradient(
                left + dp(20f), (top + bottom) / 2f, (bottom - top) * 1.15f,
                intArrayOf(Color.parseColor("#88FF5A1F"), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            rightGlowPaint.shader = RadialGradient(
                right - dp(20f), (top + bottom) / 2f, (bottom - top) * 1.05f,
                intArrayOf(Color.parseColor("#66FF6A1A"), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            sheenPaint.shader = LinearGradient(
                0f, top, 0f, top + (bottom - top) * 0.48f,
                intArrayOf(Color.parseColor("#38FFFFFF"), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            // Static clean coral-orange edge border (no rotating animation)
            borderPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(
                    Color.parseColor("#FF7A45"),
                    Color.parseColor("#FF5A1F"),
                    Color.parseColor("#80321B")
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
        val radius = (pillRect.height() / 2f).coerceAtMost(dp(22f))

        // 1. Glossy obsidian pill body
        canvas.drawRoundRect(pillRect, radius, radius, bodyPaint)

        // 2. Subtle warm internal edge glows + top specular sheen
        canvas.save()
        canvas.clipPath(clipPath)
        if (isActiveState || isListeningState || isExpandedControls) {
            canvas.drawRect(pillRect, leftGlowPaint)
            canvas.drawRect(pillRect, rightGlowPaint)
        }
        canvas.drawRect(pillRect.left, pillRect.top, pillRect.right, pillRect.top + pillRect.height() * 0.45f, sheenPaint)

        // 3. Child views clipped smoothly inside animated capsule bounds
        super.dispatchDraw(canvas)
        canvas.restore()

        // 4. Static subtle orange border (brighter while active/listening, zero rotation)
        innerGlowPaint.alpha = if (isActiveState || isListeningState) 75 else 35
        canvas.drawRoundRect(pillRect, radius, radius, innerGlowPaint)

        borderPaint.alpha = if (isActiveState || isListeningState) 235 else 150
        canvas.drawRoundRect(pillRect, radius, radius, borderPaint)
    }

    private fun makeChip(label: String, bgColor: Int, textColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(11f).toInt(), dp(5f).toInt(), dp(11f).toInt(), dp(5f).toInt())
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
