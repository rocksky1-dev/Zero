package com.zero.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.media.MediaPlayer
import android.net.Uri
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.zero.agent.R
import kotlin.math.sin

class DynamicIslandPillView(
    context: Context,
    private val onStopClick: () -> Unit,
    private val onOpenAppClick: () -> Unit,
    private val onDismissClick: () -> Unit
) : FrameLayout(context) {

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.3f)
    }
    private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(5.5f)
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
    private val borderMatrix = Matrix()
    private var sweepShader: SweepGradient? = null

    private var rotationAngle = 0f
    private var wavePhase = 0f
    private var isActiveState = false
    private var isListeningState = false
    private var isExpandedControls = false

    private val contentColumn: LinearLayout
    private val topRow: LinearLayout
    private val expandedRow: LinearLayout
    private val statusText: TextView
    private val waveformView: View
    private var mediaPlayer: MediaPlayer? = null
    private val logoTexture: TextureView
    private val logoFallback: ImageView

    private val borderAnimator: ValueAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 5200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            rotationAngle = it.animatedValue as Float
            wavePhase += if (isActiveState || isListeningState) 0.22f else 0.05f
            invalidate()
            if (waveformView.visibility == VISIBLE) waveformView.invalidate()
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = true
        clipToPadding = false

        contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt(), dp(7f).toInt())
        }

        // Top row starts COLLAPSED (only Zero cloud logo visible at notch when idle)
        topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val logoContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26f).toInt(), dp(26f).toInt())
        }

        logoFallback = ImageView(context).apply {
            setImageResource(R.drawable.zero_logo_transparent)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        logoTexture = TextureView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            isOpaque = false
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    startLoopingLogo(st)
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        logoContainer.addView(logoFallback)
        logoContainer.addView(logoTexture)

        statusText = TextView(context).apply {
            text = "Zero"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(9f).toInt(), 0, dp(9f).toInt(), 0)
            visibility = GONE
            alpha = 0f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                weight = 1f
            }
        }

        waveformView = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val barCount = 5
                val barW = dp(3.0f)
                val gap = dp(3.2f)
                val totalW = barCount * barW + (barCount - 1) * gap
                val startX = (width - totalW) / 2f
                val cy = height / 2f
                val baseWeights = floatArrayOf(0.32f, 0.62f, 1.0f, 0.65f, 0.34f)

                for (i in 0 until barCount) {
                    val pulse = if (isActiveState || isListeningState) {
                        0.45f + 0.55f * ((sin(wavePhase + i * 0.9f) + 1f) / 2f)
                    } else {
                        0.32f
                    }
                    val barH = (height * 0.85f * baseWeights[i] * pulse).coerceAtLeast(dp(3.5f))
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
            visibility = GONE
            alpha = 0f
            layoutParams = LinearLayout.LayoutParams(dp(32f).toInt(), dp(20f).toInt())
        }

        topRow.addView(logoContainer)
        topRow.addView(statusText)
        topRow.addView(waveformView)

        // Expanded controls row (shown on user tap)
        expandedRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = GONE
            setPadding(0, dp(8f).toInt(), 0, dp(2f).toInt())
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
        addView(contentColumn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        minimumWidth = dp(40f).toInt()
        minimumHeight = dp(40f).toInt()

        setOnClickListener { toggleControls(!isExpandedControls) }
        borderAnimator.start()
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

        borderAnimator.duration = if (status.isActive || status.isListening) 1800L else 5200L
        animateIslandState(showPill = showPill, showControls = isExpandedControls)

        if (status.isActive || status.isListening) {
            logoFallback.animate().alpha(0.15f).setDuration(220).start()
        } else {
            logoFallback.animate().alpha(1f).setDuration(220).start()
        }
    }

    private fun toggleControls(expand: Boolean) {
        isExpandedControls = expand
        val showPill = isActiveState || isListeningState || isExpandedControls
        if (expand && !isActiveState && !isListeningState) {
            statusText.text = "Zero"
        }
        animateIslandState(showPill = showPill, showControls = expand)
    }

    private fun animateIslandState(showPill: Boolean, showControls: Boolean) {
        val transition = AutoTransition().apply {
            duration = 280L
            interpolator = OvershootInterpolator(0.75f)
        }
        (parent as? ViewGroup)?.let { TransitionManager.beginDelayedTransition(it, transition) }
            ?: TransitionManager.beginDelayedTransition(this, transition)

        val padH = if (showPill) dp(12f).toInt() else dp(7f).toInt()
        val padV = dp(7f).toInt()
        contentColumn.setPadding(padH, padV, padH, padV)

        if (showPill) {
            statusText.visibility = VISIBLE
            waveformView.visibility = VISIBLE
            statusText.animate().alpha(1f).setDuration(220).start()
            waveformView.animate().alpha(1f).setDuration(220).start()
        } else {
            statusText.animate().alpha(0f).setDuration(140).withEndAction {
                if (!isActiveState && !isListeningState && !isExpandedControls) {
                    statusText.visibility = GONE
                }
            }.start()
            waveformView.animate().alpha(0f).setDuration(140).withEndAction {
                if (!isActiveState && !isListeningState && !isExpandedControls) {
                    waveformView.visibility = GONE
                }
            }.start()
        }

        expandedRow.visibility = if (showControls) VISIBLE else GONE
        requestLayout()
        invalidate()
    }

    private fun startLoopingLogo(st: SurfaceTexture) {
        runCatching {
            val mp = MediaPlayer()
            val uri = Uri.parse("android.resource://${context.packageName}/${R.raw.zero_thinking_anim_dark}")
            mp.setDataSource(context, uri)
            mp.setSurface(Surface(st))
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnPreparedListener {
                if (isActiveState || isListeningState) logoFallback.alpha = 0f
                it.start()
            }
            mp.prepareAsync()
            mediaPlayer = mp
        }
    }

    fun releaseResources() {
        borderAnimator.cancel()
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = dp(2.0f)
        pillRect.set(inset, inset, w - inset, h - inset)
        val radius = (h / 2f).coerceAtMost(dp(24f))

        clipPath.reset()
        clipPath.addRoundRect(pillRect, radius, radius, Path.Direction.CW)

        bodyPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Color.parseColor("#1C1311"),
                Color.parseColor("#0E0908"),
                Color.parseColor("#1A100D")
            ),
            null, Shader.TileMode.CLAMP
        )

        leftGlowPaint.shader = RadialGradient(
            dp(22f), h / 2f, h * 1.15f,
            intArrayOf(Color.parseColor("#99FF5A1F"), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        rightGlowPaint.shader = RadialGradient(
            w - dp(22f), h / 2f, h * 1.05f,
            intArrayOf(Color.parseColor("#88FF6A1A"), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.48f,
            intArrayOf(Color.parseColor("#42FFFFFF"), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )

        sweepShader = SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(
                Color.parseColor("#FF3D00"),
                Color.parseColor("#FF8C00"),
                Color.parseColor("#FFE4B5"),
                Color.parseColor("#FF5A1F"),
                Color.parseColor("#3B1206"),
                Color.parseColor("#FF3D00")
            ),
            floatArrayOf(0f, 0.16f, 0.25f, 0.36f, 0.72f, 1f)
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        val radius = (height / 2f).coerceAtMost(dp(24f))

        // 1. Glossy obsidian glass body
        canvas.drawRoundRect(pillRect, radius, radius, bodyPaint)

        // 2. Warm orange internal edge glows + top specular sheen
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(pillRect, leftGlowPaint)
        if (isActiveState || isListeningState || isExpandedControls) {
            canvas.drawRect(pillRect, rightGlowPaint)
        }
        canvas.drawRect(pillRect.left, pillRect.top, pillRect.right, pillRect.top + height * 0.45f, sheenPaint)
        canvas.restore()

        // 3. Child views (logo, live text, animated waveform, expanded controls)
        super.dispatchDraw(canvas)

        // 4. Rotating deep-orange glowing border
        sweepShader?.let { shader ->
            borderMatrix.setRotate(rotationAngle, width / 2f, height / 2f)
            shader.setLocalMatrix(borderMatrix)

            innerGlowPaint.shader = shader
            innerGlowPaint.alpha = if (isActiveState || isListeningState) 95 else 50
            canvas.drawRoundRect(pillRect, radius, radius, innerGlowPaint)

            borderPaint.shader = shader
            borderPaint.alpha = 255
            canvas.drawRoundRect(pillRect, radius, radius, borderPaint)
        }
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
