package m8.tw.noorkamal.tw.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import m8.tw.noorkamal.tw.ui.theme.CoreStyle
import m8.tw.noorkamal.tw.ui.theme.TWThemeCatalog
import kotlin.math.cos
import kotlin.math.sin

/**
 * ArcReactorView — Multi-Core Holographic HUD View supporting 12 unique core geometries
 * and user-selected accent colors, synchronized across Dashboard, Settings & Floating Bubble.
 */
class ArcReactorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class State {
        IDLE,
        LISTENING,
        THINKING,
        SPEAKING
    }

    private var currentState = State.IDLE
    private var coreStyle: CoreStyle = TWThemeCatalog.activeCoreStyle
    private var primaryColor: Int = TWThemeCatalog.activeAccent.primaryInt
    private var secondaryColor: Int = TWThemeCatalog.activeAccent.secondaryInt
    private var glowColor: Int = TWThemeCatalog.activeAccent.glowInt

    private var rotationAngle = 0f
    private var pulseAlpha = 0.8f
    private var pulseScale = 1.0f

    private var rotationAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    private val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#0A1220")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val scratchPath = Path()
    private val scratchRect = RectF()

    init {
        TWThemeCatalog.load(context)
        coreStyle = TWThemeCatalog.activeCoreStyle
        primaryColor = TWThemeCatalog.activeAccent.primaryInt
        secondaryColor = TWThemeCatalog.activeAccent.secondaryInt
        glowColor = TWThemeCatalog.activeAccent.glowInt
        startIdleAnimation()
    }

    fun setCoreStyle(style: CoreStyle) {
        if (coreStyle != style) {
            coreStyle = style
            invalidate()
        }
    }

    fun setCoreColors(primary: Int, secondary: Int, glow: Int) {
        if (primaryColor != primary || secondaryColor != secondary || glowColor != glow) {
            primaryColor = primary
            secondaryColor = secondary
            glowColor = glow
            invalidate()
        }
    }

    fun syncFromCatalog() {
        coreStyle = TWThemeCatalog.activeCoreStyle
        primaryColor = TWThemeCatalog.activeAccent.primaryInt
        secondaryColor = TWThemeCatalog.activeAccent.secondaryInt
        glowColor = TWThemeCatalog.activeAccent.glowInt
        invalidate()
    }

    fun setState(state: State) {
        if (currentState == state) return
        currentState = state
        rotationAnimator?.cancel()
        pulseAnimator?.cancel()
        when (state) {
            State.IDLE -> startIdleAnimation()
            State.LISTENING -> startActiveAnimation(speedMs = 3200L)
            State.THINKING -> startActiveAnimation(speedMs = 1300L)
            State.SPEAKING -> startSpeakingAnimation()
        }
        invalidate()
    }

    private fun startIdleAnimation() {
        rotationAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 12000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { rotationAngle = it.animatedValue as Float; invalidate() }
            start()
        }
        pulseAnimator = ValueAnimator.ofFloat(0.65f, 0.96f).apply {
            duration = 1800L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { pulseAlpha = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun startActiveAnimation(speedMs: Long) {
        rotationAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = speedMs
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { rotationAngle = it.animatedValue as Float; invalidate() }
            start()
        }
        pulseAnimator = ValueAnimator.ofFloat(0.86f, 1.14f).apply {
            duration = 460L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { pulseScale = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun startSpeakingAnimation() {
        rotationAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 5800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { rotationAngle = it.animatedValue as Float; invalidate() }
            start()
        }
        pulseAnimator = ValueAnimator.ofFloat(0.75f, 1.2f).apply {
            duration = 320L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { pulseScale = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun withAlpha(color: Int, factor: Float): Int =
        Color.argb((255 * factor).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = (minOf(cx, cy) * 0.92f).coerceAtLeast(8f)

        val activeColor = when (currentState) {
            State.THINKING -> secondaryColor
            State.LISTENING -> glowColor
            else -> primaryColor
        }
        val accentColor = if (currentState == State.THINKING) primaryColor else secondaryColor

        // 1. Dark metallic casing
        canvas.drawCircle(cx, cy, r, casingPaint)

        // 2. Outer glowing bezel ring
        ringPaint.color = withAlpha(activeColor, pulseAlpha)
        ringPaint.strokeWidth = (r * 0.04f).coerceAtLeast(2.5f)
        canvas.drawCircle(cx, cy, r - ringPaint.strokeWidth / 2f, ringPaint)

        // 3. Unique rotating core geometry per CoreStyle (12 distinct cores!)
        canvas.save()
        canvas.rotate(rotationAngle, cx, cy)
        when (coreStyle) {
            CoreStyle.MARK_VII -> drawSpokes(canvas, cx, cy, r, 10, 0.50f, 0.78f, 0.09f, activeColor)
            CoreStyle.TURBINE_16 -> drawSpokes(canvas, cx, cy, r, 16, 0.44f, 0.80f, 0.05f, activeColor, slantDeg = 22f)
            CoreStyle.NANO_TRI -> drawPolygonCore(canvas, cx, cy, r, 3, activeColor, accentColor)
            CoreStyle.HEX_MATRIX -> drawPolygonCore(canvas, cx, cy, r, 6, activeColor, accentColor)
            CoreStyle.DIAMOND_CUT -> drawPolygonCore(canvas, cx, cy, r, 4, activeColor, accentColor, doubleLayer = true)
            CoreStyle.ATOM_ORBIT -> drawAtomOrbits(canvas, cx, cy, r, activeColor, accentColor)
            CoreStyle.CROSSHAIR -> drawCrosshair(canvas, cx, cy, r, activeColor, accentColor)
            CoreStyle.PULSE_WAVE -> drawPulseWaves(canvas, cx, cy, r, activeColor, accentColor)
            CoreStyle.STAR_NOVA -> drawStarNova(canvas, cx, cy, r, activeColor, accentColor)
            CoreStyle.SPLIT_SHIELD -> drawSplitShields(canvas, cx, cy, r, activeColor, accentColor)
            CoreStyle.BINARY_DOTS -> drawBinaryDots(canvas, cx, cy, r, 18, activeColor, accentColor)
            CoreStyle.INFINITY_RING -> drawInfinityLoop(canvas, cx, cy, r, activeColor, accentColor)
        }
        canvas.restore()

        // 4. Radial plasma glow
        val coreR = r * 0.42f * pulseScale
        innerGlowPaint.shader = RadialGradient(
            cx, cy, coreR,
            intArrayOf(
                Color.WHITE,
                withAlpha(activeColor, 0.9f),
                withAlpha(accentColor, 0.35f),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.40f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreR, innerGlowPaint)

        // 5. White-hot center point
        corePaint.alpha = (255 * pulseAlpha).toInt().coerceIn(120, 255)
        canvas.drawCircle(cx, cy, r * 0.14f, corePaint)
    }

    private fun drawSpokes(
        canvas: Canvas, cx: Float, cy: Float, r: Float,
        count: Int, innerF: Float, outerF: Float, widthF: Float,
        color: Int, slantDeg: Float = 0f
    ) {
        segmentPaint.color = withAlpha(color, 0.85f * pulseAlpha + 0.12f)
        segmentPaint.strokeWidth = r * widthF
        val step = 360f / count
        for (i in 0 until count) {
            val a1 = Math.toRadians((i * step).toDouble())
            val a2 = Math.toRadians((i * step + slantDeg).toDouble())
            canvas.drawLine(
                cx + (r * innerF * cos(a1)).toFloat(), cy + (r * innerF * sin(a1)).toFloat(),
                cx + (r * outerF * cos(a2)).toFloat(), cy + (r * outerF * sin(a2)).toFloat(),
                segmentPaint
            )
        }
    }

    private fun drawPolygonCore(
        canvas: Canvas, cx: Float, cy: Float, r: Float,
        sides: Int, c1: Int, c2: Int, doubleLayer: Boolean = true
    ) {
        fun poly(radius: Float, offsetDeg: Float, col: Int, strokeF: Float) {
            scratchPath.reset()
            for (i in 0 until sides) {
                val a = Math.toRadians((i * (360f / sides) + offsetDeg).toDouble())
                val x = cx + (radius * cos(a)).toFloat()
                val y = cy + (radius * sin(a)).toFloat()
                if (i == 0) scratchPath.moveTo(x, y) else scratchPath.lineTo(x, y)
            }
            scratchPath.close()
            segmentPaint.color = withAlpha(col, 0.9f)
            segmentPaint.strokeWidth = (r * strokeF).coerceAtLeast(2.2f)
            canvas.drawPath(scratchPath, segmentPaint)
        }
        poly(r * 0.78f, -90f, c1, 0.055f)
        if (doubleLayer) poly(r * 0.60f, -90f + (180f / sides), c2, 0.04f)
    }

    private fun drawAtomOrbits(canvas: Canvas, cx: Float, cy: Float, r: Float, c1: Int, c2: Int) {
        segmentPaint.strokeWidth = (r * 0.036f).coerceAtLeast(2f)
        scratchRect.set(cx - r * 0.80f, cy - r * 0.30f, cx + r * 0.80f, cy + r * 0.30f)
        for (i in 0 until 3) {
            canvas.save()
            canvas.rotate(i * 60f, cx, cy)
            segmentPaint.color = withAlpha(if (i % 2 == 0) c1 else c2, 0.85f)
            canvas.drawOval(scratchRect, segmentPaint)
            canvas.restore()
        }
    }

    private fun drawCrosshair(canvas: Canvas, cx: Float, cy: Float, r: Float, c1: Int, c2: Int) {
        ringPaint.color = withAlpha(c1, 0.7f)
        ringPaint.strokeWidth = (r * 0.03f).coerceAtLeast(2f)
        canvas.drawCircle(cx, cy, r * 0.72f, ringPaint)
        segmentPaint.strokeWidth = (r * 0.05f).coerceAtLeast(2.5f)
        segmentPaint.color = withAlpha(c2, 0.9f)
        for (i in 0 until 4) {
            val a = Math.toRadians((i * 90).toDouble())
            canvas.drawLine(
                cx + (r * 0.45f * cos(a)).toFloat(), cy + (r * 0.45f * sin(a)).toFloat(),
                cx + (r * 0.86f * cos(a)).toFloat(), cy + (r * 0.86f * sin(a)).toFloat(),
                segmentPaint
            )
        }
    }

    private fun drawPulseWaves(canvas: Canvas, cx: Float, cy: Float, r: Float, c1: Int, c2: Int) {
        ringPaint.strokeWidth = (r * 0.035f).coerceAtLeast(2f)
        listOf(0.80f to c1, 0.64f to c2, 0.49f to c1).forEachIndexed { idx, (f, col) ->
            ringPaint.color = withAlpha(col, (0.45f + (idx * 0.2f)) * pulseAlpha)
            canvas.drawCircle(cx, cy, r * f, ringPaint)
        }
    }

    private fun drawStarNova(canvas: Canvas, cx: Float, cy: Float, r: Float, c1: Int, c2: Int) {
        val points = 8
        scratchPath.reset()
        for (i in 0 until points * 2) {
            val rad = if (i % 2 == 0) r * 0.82f else r * 0.44f
            val a = Math.toRadians((i * 180f / points).toDouble())
            val x = cx + (rad * cos(a)).toFloat()
            val y = cy + (rad * sin(a)).toFloat()
            if (i == 0) scratchPath.moveTo(x, y) else scratchPath.lineTo(x, y)
        }
        scratchPath.close()
        segmentPaint.color = withAlpha(c1, 0.92f)
        segmentPaint.strokeWidth = (r * 0.042f).coerceAtLeast(2f)
        canvas.drawPath(scratchPath, segmentPaint)
        ringPaint.color = withAlpha(c2, 0.65f)
        ringPaint.strokeWidth = (r * 0.025f).coerceAtLeast(1.8f)
        canvas.drawCircle(cx, cy, r * 0.56f, ringPaint)
    }

    private fun drawSplitShields(canvas: Canvas, cx: Float, cy: Float, r: Float, c1: Int, c2: Int) {
        segmentPaint.strokeWidth = (r * 0.085f).coerceAtLeast(3.5f)
        scratchRect.set(cx - r * 0.74f, cy - r * 0.74f, cx + r * 0.74f, cy + r * 0.74f)
        segmentPaint.color = withAlpha(c1, 0.9f)
        canvas.drawArc(scratchRect, -40f, 110f, false, segmentPaint)
        canvas.drawArc(scratchRect, 140f, 110f, false, segmentPaint)
        scratchRect.set(cx - r * 0.56f, cy - r * 0.56f, cx + r * 0.56f, cy + r * 0.56f)
        segmentPaint.color = withAlpha(c2, 0.85f)
        segmentPaint.strokeWidth = (r * 0.055f).coerceAtLeast(2.5f)
        canvas.drawArc(scratchRect, 30f, 120f, false, segmentPaint)
        canvas.drawArc(scratchRect, 210f, 120f, false, segmentPaint)
    }

    private fun drawBinaryDots(canvas: Canvas, cx: Float, cy: Float, r: Float, count: Int, c1: Int, c2: Int) {
        val dotR = (r * 0.055f).coerceAtLeast(2.5f)
        for (i in 0 until count) {
            val a = Math.toRadians((i * (360f / count)).toDouble())
            fillPaint.color = withAlpha(if (i % 3 == 0) c2 else c1, 0.88f * pulseAlpha + 0.1f)
            canvas.drawCircle(cx + (r * 0.74f * cos(a)).toFloat(), cy + (r * 0.74f * sin(a)).toFloat(), dotR, fillPaint)
        }
    }

    private fun drawInfinityLoop(canvas: Canvas, cx: Float, cy: Float, r: Float, c1: Int, c2: Int) {
        segmentPaint.strokeWidth = (r * 0.05f).coerceAtLeast(2.5f)
        scratchRect.set(cx - r * 0.80f, cy - r * 0.36f, cx + r * 0.80f, cy + r * 0.36f)
        segmentPaint.color = withAlpha(c1, 0.9f)
        canvas.drawOval(scratchRect, segmentPaint)
        canvas.save()
        canvas.rotate(90f, cx, cy)
        segmentPaint.color = withAlpha(c2, 0.85f)
        canvas.drawOval(scratchRect, segmentPaint)
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        rotationAnimator?.cancel()
        pulseAnimator?.cancel()
    }
}
