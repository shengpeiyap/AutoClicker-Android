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

/** Owns the floating controls and performs the taps and swipes. */
class ClickerService : AccessibilityService() {
    companion object {
        var instance: ClickerService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private val points = mutableListOf<ClickPoint>()
    private val markers = mutableListOf<List<TextView>>() // start, and end for a swipe
    private var lines: SwipeLines? = null
    private val editButtons = mutableListOf<View>()
    private var bar: LinearLayout? = null
    private var playButton: TextView? = null
    private var editor: View? = null
    private var running = false
    private var run = 0 // callbacks from an earlier run are ignored
    private var due = LongArray(0)
    private var sequence = false
    private var step = 0 // the next action in sequence mode
    private var scheduled: Runnable? = null
    private var releaseHold: (() -> Unit)? = null // set while a finger is held before dragging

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

    private fun modeSymbol() = if (sequence) "序" else "独"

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
            y = saved.getInt("y", dp(160)).coerceIn(0, screen.heightPixels - dp(336))
        }

        val handle = barButton("≡", "拖动控制条")
        makeDraggable(handle, layout, params, onDrop = {
            getSharedPreferences("bar", Context.MODE_PRIVATE).edit()
                .putInt("x", params.x).putInt("y", params.y).apply()
        }, onTap = {})
        val play = barButton("▶", "开始或停止").apply { setOnClickListener { if (running) stop() else start() } }
        sequence = PointStore.loadSequence(this)
        val mode = barButton(modeSymbol(), "切换执行模式")
        mode.setOnClickListener {
            sequence = !sequence
            PointStore.saveSequence(this, sequence)
            mode.text = modeSymbol()
            closeEditor()
            toast(if (sequence) "顺序执行：按 1→2→3 一圈一圈做" else "独立计时：每个动作按自己的间隔做")
        }
        val add = barButton("＋", "添加点击点").apply { setOnClickListener { addPoint() } }
        val swipe = barButton("⇢", "添加滑动").apply { setOnClickListener { addSwipe() } }
        val remove = barButton("－", "删除最后一个动作").apply { setOnClickListener { removePoint(points.lastIndex) } }
        val close = barButton("✕", "关闭控制条").apply { setOnClickListener { hideControls() } }
        listOf(handle, play, mode, add, swipe, remove, close).forEach(layout::addView)

        playButton = play
        editButtons.clear()
        editButtons.addAll(listOf(mode, add, swipe, remove, close))
        bar = layout
        points.clear()
        points.addAll(PointStore.load(this))
        // Added first, so the arrows stay underneath the markers and the bar.
        val drawing = SwipeLines(this, points)
        lines = drawing
        windows.addView(drawing, overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        ).apply { flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE })
        windows.addView(layout, params)
        points.indices.forEach(::addMarker)
    }

    fun hideControls() {
        stop()
        closeEditor()
        markers.flatten().forEach(windows::removeView)
        markers.clear()
        lines?.let(windows::removeView)
        lines = null
        bar?.let(windows::removeView)
        bar = null
        playButton = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(
        handle: View, window: View, params: WindowManager.LayoutParams,
        onDrop: () -> Unit, onTap: () -> Unit, onMove: () -> Unit = {},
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
                        onMove()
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
        val point = points[index]
        val views = mutableListOf(makeMarker(index, point.x, point.y, isEnd = false))
        val endX = point.endX
        val endY = point.endY
        if (endX != null && endY != null) views.add(makeMarker(index, endX, endY, isEnd = true))
        markers.add(views)
        lines?.invalidate()
    }

    private fun label(index: Int, isEnd: Boolean) = if (isEnd) "${index + 1}终" else "${index + 1}"

    private fun makeMarker(index: Int, centerX: Int, centerY: Int, isEnd: Boolean): TextView {
        val size = dp(48)
        val marker = TextView(this).apply {
            text = label(index, isEnd)
            contentDescription = "动作 ${label(index, isEnd)}"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = background(0xB3B3261E.toInt(), 24).apply { setStroke(dp(2), Color.WHITE) }
        }
        val params = overlayParams(size, size).apply {
            x = centerX - size / 2
            y = centerY - size / 2
        }
        fun position() = markers.indexOfFirst { marker in it }
        // Gestures may not start outside the screen, so positions are never negative.
        fun moveTo(x: Int, y: Int) {
            val at = position()
            if (at < 0) return
            if (isEnd) {
                points[at].endX = x.coerceAtLeast(0)
                points[at].endY = y.coerceAtLeast(0)
            } else {
                points[at].x = x.coerceAtLeast(0)
                points[at].y = y.coerceAtLeast(0)
            }
            lines?.invalidate()
        }
        makeDraggable(marker, marker, params, onDrop = {
            val (x, y) = centerOf(marker)
            moveTo(x, y)
            PointStore.save(this, points)
        }, onTap = { showEditor(position()) }, onMove = { moveTo(params.x + size / 2, params.y + size / 2) })
        windows.addView(marker, params)
        return marker
    }

    private fun newCenter(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        val offset = dp(56) * (points.size % 5)
        return metrics.widthPixels / 2 to metrics.heightPixels / 3 + offset
    }

    private fun addPoint() {
        val (x, y) = newCenter()
        add(ClickPoint(x, y))
    }

    private fun addSwipe() {
        val (x, y) = newCenter()
        // Starts as an upward swipe, the most common one.
        add(ClickPoint(x, y + dp(200), holdMs = SWIPE_MS, endX = x, endY = y))
    }

    private fun add(point: ClickPoint) {
        points.add(point)
        addMarker(points.lastIndex)
        PointStore.save(this, points)
    }

    private fun removePoint(index: Int) {
        if (index !in points.indices) return
        points.removeAt(index)
        markers.removeAt(index).forEach(windows::removeView)
        markers.forEachIndexed { number, views ->
            views.forEachIndexed { end, marker -> marker.text = label(number, end == 1) }
        }
        lines?.invalidate()
        PointStore.save(this, points)
    }

    // ---- action editor ----

    private fun secondsInput(millis: Long) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        setText(java.math.BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString())
        setTextColor(Color.BLACK)
        setSelectAllOnFocus(true)
    }

    private fun millisOf(input: EditText) =
        input.text.toString().toDoubleOrNull()?.let { (it * 1000).roundToLong() }

    private fun showEditor(index: Int) {
        if (running || index !in points.indices) return
        closeEditor()
        val point = points[index]
        val interval = secondsInput(point.intervalMs)
        val hold = secondsInput(point.holdMs)
        val before = secondsInput(point.holdBeforeMs)
        val canHoldFirst = point.isSwipe && Build.VERSION.SDK_INT >= 26
        fun caption(value: String, size: Float = 14f) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.BLACK)
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(button("删除") { closeEditor(); removePoint(index) })
            addView(button("取消") { closeEditor() })
            addView(button("确定") {
                val every = millisOf(interval)
                val down = millisOf(hold)
                val wait = if (canHoldFirst) millisOf(before) else point.holdBeforeMs
                if (every == null || every !in MIN_INTERVAL_MS..MAX_INTERVAL_MS) {
                    toast("间隔请输入 0.1 到 86400 秒")
                } else if (down == null || down !in MIN_HOLD_MS..MAX_HOLD_MS) {
                    toast("按住或滑动时间请输入 0.01 到 60 秒")
                } else if (wait == null || wait !in 0..MAX_HOLD_MS) {
                    toast("起点按住时间请输入 0 到 60 秒")
                } else {
                    point.holdBeforeMs = wait
                    point.intervalMs = every
                    point.holdMs = down
                    PointStore.save(this@ClickerService, points)
                    closeEditor()
                }
            })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(caption("动作 ${index + 1}：${if (point.isSwipe) "滑动" else "点击"}", 16f))
            addView(caption(if (sequence) "做完后等多少秒再做下一个" else "每隔多少秒执行一次"))
            addView(interval)
            if (canHoldFirst) {
                addView(caption("起点先按住多少秒（0 = 直接滑）"))
                addView(before)
            }
            addView(caption(if (point.isSwipe) "滑动用时（秒），越短甩得越快" else "按住多少秒（调大就是长按）"))
            addView(hold)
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

    // ---- running ----

    private fun setRunningLook(active: Boolean) {
        playButton?.text = if (active) "■" else "▶"
        editButtons.forEach {
            it.isEnabled = !active
            it.alpha = if (active) 0.3f else 1f
        }
        markers.flatten().forEach {
            val params = it.layoutParams as WindowManager.LayoutParams
            val through = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            params.flags = if (active) params.flags or through else params.flags and through.inv()
            it.alpha = if (active) 0.4f else 1f
            windows.updateViewLayout(it, params)
        }
        lines?.alpha = if (active) 0.4f else 1f
        bar?.keepScreenOn = active
    }

    private fun start() {
        val controls = bar ?: return
        closeEditor()
        if (points.isEmpty()) {
            toast("请先按 ＋ 添加点击，或按 ⇢ 添加滑动")
            return
        }
        val location = IntArray(2)
        controls.getLocationOnScreen(location)
        val area = Rect(location[0], location[1], location[0] + controls.width, location[1] + controls.height)
        val covered = points.indexOfFirst {
            area.contains(it.x, it.y) || (it.isSwipe && area.contains(it.endX!!, it.endY!!))
        }
        if (covered >= 0) {
            toast("控制条挡住了动作 ${covered + 1}，请先移开")
            return
        }
        running = true
        run++
        due = LongArray(points.size) { SystemClock.uptimeMillis() }
        step = 0
        setRunningLook(true)
        // Give the windows a moment to become click-through.
        scheduleNext(run, 200)
    }

    private fun stop() {
        if (!running) return
        running = false
        run++
        scheduled?.let(handler::removeCallbacks)
        releaseHold?.invoke()
        setRunningLook(false)
    }

    private fun scheduleNext(current: Int, minimumDelay: Long = 0) {
        if (current != run) return
        val index = if (sequence) step else due.indices.minByOrNull { due[it] } ?: return
        val delay = maxOf(due[index] - SystemClock.uptimeMillis(), minimumDelay)
        val next = Runnable { perform(current, index) }
        scheduled = next
        handler.postDelayed(next, delay)
    }

    /** Only one gesture can run at a time, so the next is scheduled when this one ends. */
    private fun perform(current: Int, index: Int) {
        if (current != run) return
        val point = points[index]
        val start = Path().apply { moveTo(point.x.toFloat(), point.y.toFloat()) }
        val path = Path(start).apply {
            if (point.isSwipe) lineTo(point.endX!!.toFloat(), point.endY!!.toFloat())
        }
        fun finished() {
            if (current != run) return
            // In sequence mode the wait after this action delays the next one instead.
            if (sequence) step = (index + 1) % points.size
            due[if (sequence) step else index] = SystemClock.uptimeMillis() + point.intervalMs
            scheduleNext(current)
        }
        fun failed() {
            stop()
            toast("动作 ${index + 1} 无法执行（可能超出屏幕），已停止")
        }
        if (Build.VERSION.SDK_INT >= 26 && point.isSwipe && point.holdBeforeMs > 0) {
            // Touch down, wait, then drag with the same finger. The wait is timed here
            // because Android reports a motionless unfinished stroke as done at once.
            val down = GestureDescription.StrokeDescription(start, 0, 1, true)
            fun lift() {
                send(down.continueStroke(start, 0, 1, false), onCancelled = {}) {}
            }
            val accepted = send(down, onCancelled = ::finished) {
                if (current != run) {
                    lift() // stopped meanwhile
                } else {
                    val drag = Runnable {
                        releaseHold = null
                        val stroke = down.continueStroke(path, 0, point.holdMs, false)
                        if (!send(stroke, ::finished, ::finished)) failed()
                    }
                    releaseHold = {
                        releaseHold = null
                        handler.removeCallbacks(drag)
                        lift()
                    }
                    handler.postDelayed(drag, point.holdBeforeMs)
                }
            }
            if (!accepted) failed()
        } else if (!send(GestureDescription.StrokeDescription(path, 0, point.holdMs), ::finished, ::finished)) {
            failed()
        }
    }

    private fun send(
        stroke: GestureDescription.StrokeDescription,
        onCancelled: () -> Unit,
        onCompleted: () -> Unit,
    ) = dispatchGesture(
        GestureDescription.Builder().addStroke(stroke).build(),
        object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) = onCompleted()
            override fun onCancelled(description: GestureDescription?) = onCancelled()
        },
        handler,
    )
}
