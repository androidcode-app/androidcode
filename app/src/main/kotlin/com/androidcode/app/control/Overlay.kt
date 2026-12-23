package com.androidcode.app.control

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object Overlay {
    @Volatile
    var enabled = true

    var onStop: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var frame: FrameView? = null
    private var pill: LinearLayout? = null
    private var label: TextView? = null
    private var dot: View? = null
    private var touches: TouchView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var hideTask: Runnable? = null
    private var pulse: ValueAnimator? = null

    private fun service(): ControlService? = ControlService.instance

    private fun Context.dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun accent(c: Context): Int = if (Build.VERSION.SDK_INT >= 31) c.getColor(android.R.color.system_accent1_400) else 0xFF3DDC84.toInt()

    private fun night(c: Context) = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun baseParams(width: Int, height: Int, touchable: Boolean) = WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply {
        if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    private fun ensure(): Boolean {
        val s = service() ?: return false
        if (frame != null) return true
        val wm = s.getSystemService(WindowManager::class.java)
        val color = accent(s)
        val f = FrameView(s, color)
        wm.addView(f, baseParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, false))
        frame = f
        val t = TouchView(s, color)
        wm.addView(t, baseParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, false))
        touches = t
        val dark = night(s)
        val row = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = s.dp(12f).toInt()
            setPadding(padH, s.dp(6f).toInt(), s.dp(6f).toInt(), s.dp(6f).toInt())
            background = GradientDrawable().apply {
                cornerRadius = s.dp(20f)
                setColor(if (dark) 0xE6202124.toInt() else 0xF2FFFFFF.toInt())
                setStroke(s.dp(1f).toInt(), (color and 0x00FFFFFF) or 0x66000000)
            }
            elevation = s.dp(4f)
        }
        val d = View(s).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        }
        row.addView(d, LinearLayout.LayoutParams(s.dp(8f).toInt(), s.dp(8f).toInt()))
        val caption = TextView(s).apply {
            setTextColor(if (dark) 0xFFE8EAED.toInt() else 0xFF202124.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (s.resources.displayMetrics.widthPixels * 0.62f).toInt()
        }
        row.addView(caption, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = s.dp(8f).toInt(); marginEnd = s.dp(6f).toInt()
        })
        val stop = TextView(s).apply {
            text = "Stop"
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(s.dp(10f).toInt(), s.dp(4f).toInt(), s.dp(10f).toInt(), s.dp(4f).toInt())
            background = GradientDrawable().apply {
                cornerRadius = s.dp(14f)
                setColor((color and 0x00FFFFFF) or 0x26000000)
            }
            setOnClickListener {
                runCatching { onStop() }
                hideNow()
            }
        }
        row.addView(stop)
        val params = baseParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, true).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBar(s) + s.dp(6f).toInt()
        }
        wm.addView(row, params)
        pill = row
        label = caption
        dot = d
        pillParams = params
        pulse = ValueAnimator.ofFloat(1f, 0.25f).apply {
            duration = 700
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { d.alpha = it.animatedValue as Float }
            start()
        }
        return true
    }

    private fun statusBar(c: Context): Int {
        val id = c.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) c.resources.getDimensionPixelSize(id) else c.dp(28f).toInt()
    }

    fun show(action: String) {
        if (!enabled) return
        main.post {
            runCatching {
                if (!ensure()) return@post
                label?.text = action
                frame?.visibility = View.VISIBLE
                pill?.visibility = View.VISIBLE
                frame?.fadeIn()
                hideTask?.let { main.removeCallbacks(it) }
                val task = Runnable { hideNow() }
                hideTask = task
                main.postDelayed(task, 8_000)
            }
        }
    }

    fun tap(x: Float, y: Float) {
        if (!enabled) return
        main.post { runCatching { if (ensure()) touches?.tap(x, y) } }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (!enabled) return
        main.post { runCatching { if (ensure()) touches?.swipe(x1, y1, x2, y2) } }
    }

    fun hideNow() {
        main.post {
            runCatching {
                val s = service()
                val wm = s?.getSystemService(WindowManager::class.java)
                pulse?.cancel()
                for (v in listOf<View?>(frame, touches, pill)) if (v != null) runCatching { wm?.removeViewImmediate(v) }
                frame = null; touches = null; pill = null; label = null; dot = null; pillParams = null; pulse = null
            }
        }
    }

    private fun setTouchable(on: Boolean) {
        val s = service() ?: return
        val p = pillParams ?: return
        val v = pill ?: return
        p.flags = if (on) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { s.getSystemService(WindowManager::class.java).updateViewLayout(v, p) }
    }

    suspend fun <T> passThrough(block: suspend () -> T): T {
        withContext(Dispatchers.Main) { setTouchable(false) }
        try {
            return block()
        } finally {
            withContext(Dispatchers.Main) { setTouchable(true) }
        }
    }

    suspend fun <T> hidden(block: suspend () -> T): T {
        val had = withContext(Dispatchers.Main) {
            val views = listOfNotNull<View>(frame, touches, pill)
            views.forEach { it.visibility = View.INVISIBLE }
            views.isNotEmpty()
        }
        if (had) delay(140)
        try {
            return block()
        } finally {
            withContext(Dispatchers.Main) { listOfNotNull<View>(frame, pill).forEach { it.visibility = View.VISIBLE }; touches?.visibility = View.VISIBLE }
        }
    }

    private class FrameView(context: Context, private val color: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val rect = RectF()
        private var glow = 0f

        fun fadeIn() {
            if (glow >= 1f) return
            ValueAnimator.ofFloat(glow, 1f).apply {
                duration = 350
                addUpdateListener { glow = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val d = resources.displayMetrics.density
            val radius = 28f * d
            for ((stroke, alpha) in listOf(10f to 0.10f, 6f to 0.18f, 2.5f to 0.55f)) {
                paint.strokeWidth = stroke * d
                paint.shader = LinearGradient(0f, 0f, w, h,
                    intArrayOf(withAlpha(color, alpha * glow), withAlpha(Color.WHITE, alpha * 0.6f * glow), withAlpha(color, alpha * glow)),
                    null, Shader.TileMode.CLAMP)
                val inset = paint.strokeWidth / 2
                rect.set(inset, inset, w - inset, h - inset)
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
        }

        private fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)
    }

    private class TouchView(context: Context, private val color: Int) : View(context) {
        private class Mark(val x: Float, val y: Float, val x2: Float, val y2: Float, val swipe: Boolean, var t: Float = 0f)
        private val marks = mutableListOf<Mark>()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val loc = IntArray(2)

        private fun add(m: Mark) {
            marks += m
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (m.swipe) 900 else 650
                interpolator = DecelerateInterpolator()
                addUpdateListener { m.t = it.animatedValue as Float; invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { marks -= m; invalidate() }
                })
                start()
            }
        }

        fun tap(x: Float, y: Float) = add(Mark(x, y, x, y, false))
        fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) = add(Mark(x1, y1, x2, y2, true))

        override fun onDraw(canvas: Canvas) {
            getLocationOnScreen(loc)
            val d = resources.displayMetrics.density
            for (m in marks.toList()) {
                val fade = 1f - m.t
                val ox = -loc[0].toFloat()
                val oy = -loc[1].toFloat()
                if (m.swipe) {
                    line.strokeWidth = 6f * d
                    line.color = (color and 0x00FFFFFF) or ((fade * 150).toInt() shl 24)
                    val px = m.x + (m.x2 - m.x) * m.t
                    val py = m.y + (m.y2 - m.y) * m.t
                    canvas.drawLine(m.x + ox, m.y + oy, px + ox, py + oy, line)
                    fill.color = (color and 0x00FFFFFF) or ((fade * 200).toInt() shl 24)
                    canvas.drawCircle(px + ox, py + oy, 10f * d, fill)
                } else {
                    fill.color = (color and 0x00FFFFFF) or ((fade * 110).toInt() shl 24)
                    canvas.drawCircle(m.x + ox, m.y + oy, (10f + 8f * m.t) * d, fill)
                    ring.strokeWidth = 2.5f * d
                    ring.color = (color and 0x00FFFFFF) or ((fade * 230).toInt() shl 24)
                    canvas.drawCircle(m.x + ox, m.y + oy, (14f + 22f * m.t) * d, ring)
                }
            }
        }
    }
}
