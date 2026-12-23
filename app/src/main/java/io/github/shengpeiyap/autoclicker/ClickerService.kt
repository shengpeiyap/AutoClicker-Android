package io.github.shengpeiyap.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Owns the floating controls and performs the taps. */
class ClickerService : AccessibilityService() {
    companion object {
        var instance: ClickerService? = null
            private set
        private const val TAP_MS = 50L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private val points = mutableListOf<ClickPoint>()
    private val markers = mutableListOf<TextView>()
    private val editButtons = mutableListOf<View>()
    private var bar: LinearLayout? = null
    private var playButton: TextView? = null
    private var editor: View? = null
    private var running = false
    private var run = 0 // callbacks from an earlier run are ignored
    private var due = LongArray(0)

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = stop()
    }

    override fun onServiceConnected() {
        instance = this
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    override fun onUnbind(intent: Intent?): Boolean {
        hideControls()
        if (instance != null) unregisterReceiver(screenOff)
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = stop()

    override fun onConfigurationChanged(newConfig: Configuration) {
        // Positions are pixels of one orientation, so never keep tapping after a rotation.
        if (running) {
            stop()
            toast("屏幕方向改变，已停止")
        }
    }

    // ---- floating controls ----

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun overlayParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Window coordinates must equal screen coordinates.
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
    }

    private fun background(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun barButton(symbol: String, description: String) = TextView(this).apply {
        text = symbol
        contentDescription = description
        textSize = 22f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }

    fun showControls() {
        if (bar != null) return
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = background(0xE6333333.toInt(), 14)
        }
        val params = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        ).apply {
            val saved = getSharedPreferences("bar", Context.MODE_PRIVATE)
            val screen = resources.displayMetrics
            // Clamped, so a position saved in another orientation stays reachable.
            x = saved.getInt("x", dp(8)).coerceIn(0, screen.widthPixels - dp(48))
            y = saved.getInt("y", dp(160)).coerceIn(0, screen.heightPixels - dp(240))
        }

        val handle = barButton("≡", "拖动控制条")
        makeDraggable(handle, layout, params, onDrop = {
            getSharedPreferences("bar", Context.MODE_PRIVATE).edit()
                .putInt("x", params.x).putInt("y", params.y).apply()
        }, onTap = {})
        val play = barButton("▶", "开始或停止").apply { setOnClickListener { if (running) stop() else start() } }
        val add = barButton("＋", "添加点击点").apply { setOnClickListener { addPoint() } }
        val remove = barButton("－", "删除最后一个点").apply { setOnClickListener { removePoint(points.lastIndex) } }
        val close = barButton("✕", "关闭控制条").apply { setOnClickListener { hideControls() } }
        listOf(handle, play, add, remove, close).forEach(layout::addView)

        playButton = play
        editButtons.clear()
        editButtons.addAll(listOf(add, remove, close))
        bar = layout
        windows.addView(layout, params)

        points.clear()
        points.addAll(PointStore.load(this))
        points.indices.forEach(::addMarker)
    }

    fun hideControls() {
        stop()
        closeEditor()
        markers.forEach(windows::removeView)
        markers.clear()
        bar?.let(windows::removeView)
        bar = null
        playButton = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(
        handle: View, window: View, params: WindowManager.LayoutParams,
        onDrop: () -> Unit, onTap: () -> Unit,
    ) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (moved || abs(dx) > slop || abs(dy) > slop) {
                        moved = true
                        params.x = startX + dx.roundToInt()
                        params.y = startY + dy.roundToInt()
                        windows.updateViewLayout(window, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (moved) window.post { onDrop() } else onTap()
            }
            true
        }
    }

    private fun centerOf(view: View): Pair<Int, Int> {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return location[0] + view.width / 2 to location[1] + view.height / 2
    }

    private fun addMarker(index: Int) {
        val size = dp(48)
        val marker = TextView(this).apply {
            text = "${index + 1}"
            contentDescription = "点击点 ${index + 1}"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = background(0xB3B3261E.toInt(), 24).apply { setStroke(dp(2), Color.WHITE) }
        }
        val params = overlayParams(size, size).apply {
            x = points[index].x - size / 2
            y = points[index].y - size / 2
        }
        makeDraggable(marker, marker, params, onDrop = {
            val position = markers.indexOf(marker)
            if (position >= 0) {
                val (x, y) = centerOf(marker)
                points[position].x = x
                points[position].y = y
                PointStore.save(this, points)
            }
        }, onTap = { showEditor(markers.indexOf(marker)) })
        markers.add(marker)
        windows.addView(marker, params)
    }

    private fun addPoint() {
        val metrics = resources.displayMetrics
        val offset = dp(56) * (points.size % 5)
        points.add(ClickPoint(metrics.widthPixels / 2, metrics.heightPixels / 3 + offset))
        addMarker(points.lastIndex)
        PointStore.save(this, points)
    }

    private fun removePoint(index: Int) {
        if (index !in points.indices) return
        points.removeAt(index)
        windows.removeView(markers.removeAt(index))
        markers.forEachIndexed { number, marker -> marker.text = "${number + 1}" }
        PointStore.save(this, points)
    }

    // ---- interval editor ----

    private fun showEditor(index: Int) {
        if (running || index !in points.indices) return
        closeEditor()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(java.math.BigDecimal.valueOf(points[index].intervalMs, 3).stripTrailingZeros().toPlainString())
            selectAll()
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(button("删除此点") { closeEditor(); removePoint(index) })
            addView(button("取消") { closeEditor() })
            addView(button("确定") {
                val seconds = input.text.toString().toDoubleOrNull()
                val millis = seconds?.let { (it * 1000).roundToLong() }
                if (millis == null || millis !in MIN_INTERVAL_MS..MAX_INTERVAL_MS) {
                    toast("间隔请输入 0.1 到 86400 秒")
                } else {
                    points[index].intervalMs = millis
                    PointStore.save(this@ClickerService, points)
                    closeEditor()
                }
            })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(TextView(context).apply {
                text = "点 ${index + 1}：每隔多少秒点一次？"
                textSize = 16f
                setTextColor(Color.BLACK)
            })
            input.setTextColor(Color.BLACK)
            addView(input)
            addView(buttons)
        }
        // Focusable so the keyboard can open; kept near the top so it is not covered.
        val params = overlayParams(dp(300), WindowManager.LayoutParams.WRAP_CONTENT).apply {
            flags = flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(96)
        }
        editor = panel
        windows.addView(panel, params)
    }

    private fun closeEditor() {
        editor?.let(windows::removeView)
        editor = null
    }

    // ---- clicking ----

    private fun setRunningLook(active: Boolean) {
        playButton?.text = if (active) "■" else "▶"
        editButtons.forEach {
            it.isEnabled = !active
            it.alpha = if (active) 0.3f else 1f
        }
        markers.forEach {
            val params = it.layoutParams as WindowManager.LayoutParams
            val through = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            params.flags = if (active) params.flags or through else params.flags and through.inv()
            it.alpha = if (active) 0.4f else 1f
            windows.updateViewLayout(it, params)
        }
        bar?.keepScreenOn = active
    }

    private fun start() {
        val controls = bar ?: return
        closeEditor()
        if (points.isEmpty()) {
            toast("请先按 ＋ 添加点击点")
            return
        }
        val location = IntArray(2)
        controls.getLocationOnScreen(location)
        val area = Rect(location[0], location[1], location[0] + controls.width, location[1] + controls.height)
        val covered = points.indexOfFirst { area.contains(it.x, it.y) }
        if (covered >= 0) {
            toast("控制条挡住了点 ${covered + 1}，请先移开")
            return
        }
        running = true
        run++
        due = LongArray(points.size) { SystemClock.uptimeMillis() }
        setRunningLook(true)
        // Give the windows a moment to become click-through.
        scheduleNext(run, 200)
    }

    private fun stop() {
        if (!running) return
        running = false
        run++
        handler.removeCallbacksAndMessages(null)
        setRunningLook(false)
    }

    private fun scheduleNext(current: Int, minimumDelay: Long = 0) {
        if (current != run) return
        val index = due.indices.minByOrNull { due[it] } ?: return
        val delay = maxOf(due[index] - SystemClock.uptimeMillis(), minimumDelay)
        handler.postDelayed({ tap(current, index) }, delay)
    }

    /** Only one gesture can run at a time, so the next is scheduled when this one ends. */
    private fun tap(current: Int, index: Int) {
        if (current != run) return
        val point = points[index]
        val path = Path().apply { moveTo(point.x.toFloat(), point.y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TAP_MS))
            .build()
        fun finished() {
            if (current != run) return
            due[index] = SystemClock.uptimeMillis() + point.intervalMs
            scheduleNext(current)
        }
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) = finished()
            override fun onCancelled(description: GestureDescription?) = finished()
        }, handler)
        if (!accepted) {
            stop()
            toast("点 ${index + 1} 无法点击（可能超出屏幕），已停止")
        }
    }
}
