package io.github.shengpeiyap.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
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
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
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
        // For the recording layer to become click-through. 30 ms was too short on a real phone.
        private const val FORWARD_DELAY_MS = 100L
        private const val BAR_BUTTONS = 9
        private const val SMALL_BAR_BUTTONS = 3
        private const val RECORD_ONLY_MIN_WAIT_MS = 500L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private val points = mutableListOf<ClickPoint>()
    private val markers = mutableListOf<List<TextView>>() // start, and end for a swipe
    private var lines: SwipeLines? = null
    private val editButtons = mutableListOf<View>()
    private var barParams: WindowManager.LayoutParams? = null
    private var addMenu: View? = null
    private var bar: LinearLayout? = null
    private var playButton: ImageView? = null
    private var editor: View? = null
    private var running = false
    private var run = 0 // callbacks from an earlier run are ignored
    private var due = LongArray(0)
    private var sequence = false
    private var step = 0 // the next action in sequence mode
    private var scheduled: Runnable? = null
    private var releaseHold: (() -> Unit)? = null // set while a finger is held before dragging
    private var recorder: View? = null // the touch-catching layer, while recording
    private var recordButton: ImageView? = null
    private var modeButton: ImageView? = null
    private var recorded = 0 // actions added by this recording
    private var forwarding = true // false: only write the touches down, the app does not get them
    private var drawingOne = false // recording a single hand-drawn action
    private var recordedEndAt = 0L // when the app last finished receiving a recorded action
    private var recordingLabel: TextView? = null
    private var busy = false // an action is being replayed; touches then are not the user's
    private var rounds = 0 // full rounds done in sequence mode
    private var shownHeight = 0 // the screen height the bar was built for
    private var collapsed = false // only move, start and expand are shown; no markers
    private var collapseButton: ImageView? = null
    private var smallY: Int? = null // where the small bar was, if expanding had to move it up
    private val timeUp = Runnable {
        stop()
        toast("时间到，已停止")
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            stop()
            stopRecording()
        }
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

    override fun onInterrupt() {
        stop()
        stopRecording()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        // Positions are pixels of one orientation, so never keep tapping after a rotation.
        if (running) {
            stop()
            toast("屏幕方向改变，已停止")
        }
        stopRecording()
        // Rebuilt, so it fits the new screen height.
        if (bar != null && resources.displayMetrics.heightPixels != shownHeight) {
            hideControls()
            showControls()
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

    private fun modeIcon() = if (sequence) R.drawable.ic_sequence else R.drawable.ic_timer

    /** 48 dp, smaller where the whole bar would not fit (a phone held sideways). */
    private fun buttonSize() = minOf(dp(48), resources.displayMetrics.heightPixels / BAR_BUTTONS)

    /** Long pressing any button says what it does. */
    private fun barButton(icon: Int, description: String) = ImageView(this).apply {
        setImageResource(icon)
        contentDescription = description
        val size = buttonSize()
        setPadding(size / 4, size / 4, size / 4, size / 4)
        layoutParams = LinearLayout.LayoutParams(size, size)
        setOnLongClickListener {
            toast(contentDescription.toString())
            true
        }
    }

    fun showControls() {
        if (bar != null) return
        shownHeight = resources.displayMetrics.heightPixels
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
            val buttons = if (collapsed) SMALL_BAR_BUTTONS else BAR_BUTTONS
            y = saved.getInt("y", dp(160)).coerceIn(0, maxOf(0, screen.heightPixels - buttonSize() * buttons))
        }

        val handle = barButton(R.drawable.ic_move, "拖动控制条")
        makeDraggable(handle, layout, params, onDrop = {
            smallY = null
            getSharedPreferences("bar", Context.MODE_PRIVATE).edit()
                .putInt("x", params.x).putInt("y", params.y).apply()
        }, onTap = {}, onMove = ::closeAddMenu)
        val play = barButton(R.drawable.ic_play, "开始或停止").apply {
            setOnClickListener { if (running) stop() else start() }
        }
        val record = barButton(R.drawable.ic_record, "录制").apply { setOnClickListener { toggleRecording() } }
        sequence = PointStore.loadSequence(this)
        val mode = barButton(modeIcon(), "运行设置")
        mode.setOnClickListener { showRunSettings() }
        val add = barButton(R.drawable.ic_add, "添加动作").apply { setOnClickListener { toggleAddMenu() } }
        val remove = barButton(R.drawable.ic_delete, "删除最后一个动作").apply {
            setOnClickListener {
                closeAddMenu()
                closeEditor()
                removePoint(points.lastIndex)
            }
        }
        val profiles = barButton(R.drawable.ic_folder, "方案").apply { setOnClickListener { showProfiles() } }
        val close = barButton(R.drawable.ic_close, "关闭控制条").apply { setOnClickListener { hideControls() } }
        val collapse = barButton(R.drawable.ic_collapse, "收起").apply {
            setOnClickListener { setCollapsed(!collapsed) }
        }
        listOf(handle, play, collapse, record, mode, add, remove, profiles, close).forEach(layout::addView)
        collapseButton = collapse

        playButton = play
        recordButton = record
        modeButton = mode
        barParams = params
        editButtons.clear()
        editButtons.addAll(listOf(record, mode, add, remove, profiles, close))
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
        applyCollapsed()
        if (!getSharedPreferences("bar", Context.MODE_PRIVATE).getBoolean("legend", false)) showLegend()
    }

    fun hideControls() {
        stop()
        stopRecording()
        closeAddMenu()
        closeEditor()
        markers.flatten().forEach(windows::removeView)
        markers.clear()
        lines?.let(windows::removeView)
        lines = null
        bar?.let(windows::removeView)
        bar = null
        playButton = null
        collapseButton = null
        smallY = null
    }

    /** Shrinks the bar and hides the markers, so the screen underneath can be seen. */
    private fun setCollapsed(small: Boolean) {
        val controls = bar ?: return
        val params = barParams ?: return
        // A bigger bar could cover an action, and the next tap would then press the bar.
        if (running && !small) {
            toast("请先停止，再展开")
            return
        }
        closeAddMenu()
        closeEditor()
        collapsed = small
        if (small) {
            smallY?.let { params.y = it }
            smallY = null
        } else {
            val lowest = maxOf(0, resources.displayMetrics.heightPixels - buttonSize() * BAR_BUTTONS)
            if (params.y > lowest) {
                smallY = params.y
                params.y = lowest
            }
        }
        applyCollapsed()
        windows.updateViewLayout(controls, params)
    }

    private fun applyCollapsed() {
        val shown = if (collapsed) View.GONE else View.VISIBLE
        editButtons.forEach { it.visibility = shown }
        collapseButton?.apply {
            setImageResource(if (collapsed) R.drawable.ic_expand else R.drawable.ic_collapse)
            contentDescription = if (collapsed) "展开" else "收起"
        }
        markers.flatten().forEach { it.visibility = shown }
        lines?.visibility = shown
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
        markers.add(makeMarkers(index))
        lines?.invalidate()
    }

    private fun rebuildMarker(index: Int) {
        markers[index].forEach(windows::removeView)
        markers[index] = emptyList()
        markers[index] = makeMarkers(index)
        lines?.invalidate()
    }

    private fun makeMarkers(index: Int): List<TextView> {
        val point = points[index]
        val views = mutableListOf(makeMarker(index, point.x, point.y, isEnd = false))
        val endX = point.endX
        val endY = point.endY
        if (endX != null && endY != null) views.add(makeMarker(index, endX, endY, isEnd = true))
        return views
    }

    /** "终" is where a swipe ends, "指" one finger of a pinch. */
    private fun label(index: Int, isEnd: Boolean) = when {
        !isEnd -> "${index + 1}"
        points[index].isPinch -> "${index + 1}指"
        else -> "${index + 1}终"
    }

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
            if (points[at].isDrawn) {
                val old = if (isEnd) points[at].endX!! to points[at].endY!! else points[at].x to points[at].y
                points[at].shift(x - old.first, y - old.second)
                placeMarker(at, 0, points[at].x, points[at].y)
                placeMarker(at, 1, points[at].endX!!, points[at].endY!!)
            } else if (isEnd) {
                points[at].endX = x.coerceAtLeast(0)
                points[at].endY = y.coerceAtLeast(0)
            } else {
                val dx = x.coerceAtLeast(0) - points[at].x
                val dy = y.coerceAtLeast(0) - points[at].y
                points[at].x += dx
                points[at].y += dy
                // Moving the centre of a pinch takes its fingers along.
                if (points[at].isPinch) shiftFinger(at, dx, dy)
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

    private fun shiftFinger(index: Int, dx: Int, dy: Int) {
        val point = points[index]
        point.endX = (point.endX!! + dx).coerceAtLeast(0)
        point.endY = (point.endY!! + dy).coerceAtLeast(0)
        placeMarker(index, 1, point.endX!!, point.endY!!)
    }

    private fun placeMarker(index: Int, which: Int, centerX: Int, centerY: Int) {
        val marker = markers[index].getOrNull(which) ?: return
        val params = marker.layoutParams as WindowManager.LayoutParams
        params.x = centerX - dp(24)
        params.y = centerY - dp(24)
        windows.updateViewLayout(marker, params)
    }

    private fun newCenter(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        val offset = dp(56) * (points.size % 5)
        return metrics.widthPixels / 2 to metrics.heightPixels / 3 + offset
    }

    /** Gives the action the end point its new type needs, keeping a fitting one. */
    private fun changeType(point: ClickPoint, type: ActionType) {
        if (type.zoom != 0) {
            if (!point.isPinch) {
                point.endX = point.x + dp(90)
                point.endY = (point.y - dp(90)).coerceAtLeast(0)
            }
        } else if (type.moves) {
            if (!point.isSwipe) {
                point.endX = point.x
                point.endY = (point.y - dp(200)).coerceAtLeast(0) // upward, the most common
            }
        } else {
            point.endX = null
            point.endY = null
        }
        point.zoom = type.zoom
        if (type != ActionType.DRAW) point.path = null
    }

    private fun addAction(type: ActionType) {
        if (type == ActionType.DRAW) {
            drawingOne = true
            forwarding = false
            beginRecording()
            return
        }
        val (x, y) = newCenter()
        val point = ClickPoint(x, if (type.moves) y + dp(200) else y)
        changeType(point, type)
        point.holdMs = type.defaultHoldMs
        point.holdBeforeMs = type.defaultHoldBeforeMs
        add(point)
    }

    // ---- menu of the add button ----

    private fun toggleAddMenu() {
        if (addMenu != null) {
            closeAddMenu()
            return
        }
        val anchor = barParams ?: return
        closeEditor()
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = background(0xF2333333.toInt(), 14)
        }
        for (type in ActionType.available) {
            menu.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(12), 0)
                contentDescription = "添加${type.label}"
                addView(ImageView(context).apply { setImageResource(type.icon) }, LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(TextView(context).apply {
                    text = type.label
                    textSize = 16f
                    setTextColor(Color.WHITE)
                    setPadding(dp(12), 0, 0, 0)
                })
                setOnClickListener {
                    closeAddMenu()
                    addAction(type)
                }
            }, LinearLayout.LayoutParams(dp(120), dp(48)))
        }
        val screen = resources.displayMetrics
        val height = dp(48) * ActionType.available.size
        val params = overlayParams(dp(120), WindowManager.LayoutParams.WRAP_CONTENT).apply {
            // Beside the add button, on whichever side has room.
            x = if (anchor.x < screen.widthPixels / 2) anchor.x + dp(56) else anchor.x - dp(128)
            y = (anchor.y + buttonSize() * 5).coerceIn(0, maxOf(0, screen.heightPixels - height))
        }
        addMenu = menu
        windows.addView(menu, params)
    }

    private fun closeAddMenu() {
        addMenu?.let(windows::removeView)
        addMenu = null
    }

    // ---- first run ----

    private fun showLegend() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(TextView(context).apply {
                text = "控制条上的图标"
                textSize = 18f
                setTextColor(Color.BLACK)
                setPadding(0, 0, 0, dp(8))
            })
            addView(legend(context, Color.BLACK))
            addView(TextView(context).apply {
                text = "长按任意图标可以再看说明。"
                textSize = 13f
                setTextColor(Color.DKGRAY)
                setPadding(0, dp(8), 0, 0)
            })
            addView(Button(context).apply {
                text = "知道了"
                setOnClickListener {
                    getSharedPreferences("bar", Context.MODE_PRIVATE).edit().putBoolean("legend", true).apply()
                    closeEditor()
                }
            })
        }
        showPanel(panel, 96)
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

    private fun seconds(millis: Long) =
        java.math.BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString()


    private fun millisOf(input: TextView) =
        input.text.toString().toDoubleOrNull()?.let { (it * 1000).roundToLong() }

    private fun showEditor(index: Int) {
        if (running || index !in points.indices) return
        closeAddMenu()
        closeEditor()
        val point = points[index]
        var type = point.type
        val pad = NumberPad(this)
        val interval = pad.field(seconds(point.intervalMs))
        val hold = pad.field(seconds(point.holdMs))
        val before = pad.field(seconds(point.holdBeforeMs))
        fun caption(value: String, size: Float = 14f) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.BLACK)
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }
        val title = caption("", 16f)
        val beforeCaption = caption("起点先按住多少秒")
        val holdCaption = caption("")
        val choices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val choiceViews = mutableListOf<View>()
        fun refresh() {
            title.text = "动作 ${index + 1}：${type.label}"
            holdCaption.text = when (type) {
                ActionType.TAP -> "按住多少秒"
                ActionType.LONG_PRESS -> "长按多少秒"
                ActionType.SWIPE -> "滑动用时（秒），越短甩得越快"
                ActionType.DRAG -> "拖到终点用时（秒）"
                ActionType.DRAW -> "沿线移动用时（秒）"
                ActionType.ZOOM_OUT, ActionType.ZOOM_IN -> "两指移动用时（秒）"
            }
            val canHoldFirst = type == ActionType.DRAG || (type == ActionType.DRAW && Build.VERSION.SDK_INT >= 26)
            val beforeVisibility = if (canHoldFirst) View.VISIBLE else View.GONE
            beforeCaption.text = if (type == ActionType.DRAW) "起点先按住多少秒（0 = 直接画）" else "起点先按住多少秒"
            beforeCaption.visibility = beforeVisibility
            before.visibility = beforeVisibility
            for (choice in choiceViews) {
                choice.isSelected = choice.tag == type
                choice.background = background(if (choice.isSelected) 0xFFB3261E.toInt() else 0xFF777777.toInt(), 8)
            }
        }
        // A line has to be drawn, so nothing can be turned into one.
        for (option in ActionType.available.filter { it != ActionType.DRAW || point.isDrawn }) {
            val choice = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                tag = option
                contentDescription = "改为${option.label}"
                addView(ImageView(context).apply { setImageResource(option.icon) }, LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(TextView(context).apply {
                    text = option.label
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                })
                setOnClickListener {
                    if (type == option) return@setOnClickListener
                    type = option
                    // Back to the saved times for the original type, the usual ones otherwise.
                    val original = option == point.type
                    hold.text = seconds(if (original) point.holdMs else option.defaultHoldMs)
                    before.text = seconds(if (original) point.holdBeforeMs else option.defaultHoldBeforeMs)
                    refresh()
                }
            }
            // Four to a row; weightSum keeps a shorter last row the same size.
            if (choiceViews.size % 4 == 0) choices.addView(LinearLayout(this).apply { weightSum = 4f })
            (choices.getChildAt(choices.childCount - 1) as LinearLayout).addView(
                choice,
                LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(2), dp(4), dp(2), dp(4)) },
            )
            choiceViews.add(choice)
        }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(button("删除") { closeEditor(); removePoint(index) })
            addView(button("取消") { closeEditor() })
            addView(button("确定") {
                val every = millisOf(interval)
                val down = millisOf(hold)
                val wait = if (before.visibility == View.VISIBLE) millisOf(before) else 0L
                if (every == null || every !in MIN_INTERVAL_MS..MAX_INTERVAL_MS) {
                    toast("间隔请输入 0.1 到 86400 秒")
                } else if (down == null || down !in MIN_HOLD_MS..MAX_HOLD_MS) {
                    toast("按住或移动时间请输入 0.01 到 60 秒")
                } else if (wait == null || wait !in (if (type == ActionType.DRAG) MIN_HOLD_MS else 0L)..MAX_HOLD_MS) {
                    toast("起点按住时间请输入 0.01 到 60 秒")
                } else {
                    changeType(point, type)
                    point.intervalMs = every
                    point.holdMs = down
                    point.holdBeforeMs = wait
                    PointStore.save(this@ClickerService, points)
                    closeEditor()
                    rebuildMarker(index) // the type decides which markers there are
                }
            })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(title)
            addView(choices)
            addView(caption(if (sequence) "做完后等多少秒再做下一个" else "每隔多少秒执行一次"))
            addView(interval)
            addView(beforeCaption)
            addView(before)
            addView(holdCaption)
            addView(hold)
            addView(pad)
            addView(buttons)
        }
        refresh()
        showPanel(panel, 48)
    }

    private fun closeEditor() {
        editor?.let(windows::removeView)
        editor = null
    }

    /** Shows [content] near the top; it scrolls where the screen is too short for it. */
    private fun showPanel(content: View, top: Int, focusable: Boolean = false) {
        val screenHeight = resources.displayMetrics.heightPixels
        val short = screenHeight < dp(720)
        val scroller = ScrollView(this).apply { addView(content) }
        val params = overlayParams(
            dp(300), if (short) screenHeight - dp(24) else WindowManager.LayoutParams.WRAP_CONTENT,
        ).apply {
            if (focusable) flags = flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = if (short) dp(12) else dp(top)
        }
        editor = scroller
        windows.addView(scroller, params)
    }

    // ---- profiles ----

    /** Empties the working set. A saved profile keeps its actions. */
    private fun newSet() {
        ProfileStore.detach(this)
        points.clear()
        PointStore.save(this, points)
        reload()
    }

    private fun openProfile(name: String) {
        ProfileStore.open(this, name)
        points.clear()
        points.addAll(PointStore.load(this))
        sequence = PointStore.loadSequence(this)
        modeButton?.setImageResource(modeIcon())
        reload()
    }

    private fun reload() {
        markers.flatten().forEach(windows::removeView)
        markers.clear()
        points.indices.forEach(::addMarker)
        lines?.invalidate()
    }

    private fun showProfiles() {
        if (running) return
        closeAddMenu()
        closeEditor()
        val current = ProfileStore.current(this)
        // Loading or emptying would lose actions that belong to no profile: ask twice then.
        val unsaved = current == null && points.isNotEmpty()

        fun caption(value: String, size: Float = 14f) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.BLACK)
        }
        fun button(label: String, action: (Button) -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action(this) }
        }
        /** The first press only changes the label, to [warning]. */
        fun confirmed(label: String, warning: String?, action: () -> Unit): Button {
            var asked = false
            return button(label) {
                if (warning == null || asked) {
                    action()
                } else {
                    asked = true
                    it.text = warning
                }
            }
        }
        val row = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val names = ProfileStore.names(this)
        for (saved in names) {
            list.addView(LinearLayout(this).apply {
                val mark = if (saved == current) "✓ " else ""
                val label = "$mark$saved（${ProfileStore.size(context, saved)}）"
                addView(confirmed(label, if (unsaved) "再按一次（会丢当前）" else null) {
                    openProfile(saved)
                    closeEditor()
                    toast("已载入“$saved”")
                }, row())
                addView(confirmed("删除", "确定删除？") {
                    ProfileStore.delete(context, saved)
                    showProfiles()
                }, LinearLayout.LayoutParams(dp(88), LinearLayout.LayoutParams.WRAP_CONTENT))
            })
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(caption("方案", 18f))
            addView(caption(if (current == null) "当前动作还没保存" else "当前：$current（改动会自动存进去）"))
            addView(button("另存为…") {
                if (points.isEmpty()) toast("还没有动作可以保存") else showNaming()
            })
            if (names.isEmpty()) {
                addView(caption("还没有保存过方案"))
            } else {
                addView(caption("点名字载入"))
                // A long list scrolls, so the buttons below stay on screen.
                addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    if (names.size > 4) dp(200) else LinearLayout.LayoutParams.WRAP_CONTENT,
                ))
            }
            addView(LinearLayout(context).apply {
                addView(confirmed("新建空白", if (unsaved) "再按一次（会丢当前）" else null) {
                    newSet()
                    closeEditor()
                }, row())
                addView(button("关闭") { closeEditor() }, row())
            })
        }
        showPanel(panel, 64)
    }

    /** The only panel that takes the focus, for the keyboard. */
    private fun showNaming() {
        closeEditor()
        val current = ProfileStore.current(this)
        val name = EditText(this).apply {
            hint = "给这套动作起个名字"
            setText(current)
            isSingleLine = true
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
        }
        var overwriting: String? = null
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(name)
            addView(Button(context).apply {
                text = "保存"
                setOnClickListener {
                    val chosen = name.text.toString().trim()
                    when {
                        chosen.isEmpty() -> toast("请先输入名字")
                        chosen != current && chosen != overwriting &&
                            chosen in ProfileStore.names(this@ClickerService) -> {
                            overwriting = chosen
                            toast("已有“$chosen”，再按一次覆盖它")
                        }
                        else -> {
                            ProfileStore.saveAs(this@ClickerService, chosen)
                            closeEditor()
                            toast("已保存“$chosen”")
                        }
                    }
                }
            })
            addView(Button(context).apply {
                text = "取消"
                setOnClickListener { closeEditor() }
            })
        }
        showPanel(panel, 64, focusable = true)
    }

    // ---- run settings ----

    private fun showRunSettings() {
        if (running) return
        closeAddMenu()
        closeEditor()
        var stopType = PointStore.loadStopType(this)
        var inOrder = sequence
        val pad = NumberPad(this)
        val number = PointStore.loadStopValue(this)
        val value = pad.field(if (number % 1f == 0f) number.toInt().toString() else number.toString())
        fun caption(label: String, size: Float = 14f) = TextView(this).apply {
            text = label
            textSize = size
            setTextColor(Color.BLACK)
            setPadding(0, dp(6), 0, dp(4))
        }
        fun choice(label: String, chosen: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setOnClickListener { chosen() }
        }
        val modes = mutableListOf<TextView>()
        val stops = mutableListOf<TextView>()
        val unit = caption("")
        val explanation = caption("")
        fun refresh() {
            fun paint(view: TextView, on: Boolean) {
                view.isSelected = on
                view.background = background(if (on) 0xFFB3261E.toInt() else 0xFF777777.toInt(), 8)
            }
            paint(modes[0], !inOrder)
            paint(modes[1], inOrder)
            explanation.text = if (inOrder) "按 1→2→3 一圈一圈做" else "每个动作按自己的间隔做"
            // Rounds only exist when the actions run in order.
            stops[2].visibility = if (inOrder) View.VISIBLE else View.GONE
            if (!inOrder && stopType == STOP_AFTER_ROUNDS) stopType = STOP_NEVER
            stops.forEachIndexed { type, view -> paint(view, type == stopType) }
            val timed = stopType != STOP_NEVER
            value.visibility = if (timed) View.VISIBLE else View.GONE
            unit.visibility = value.visibility
            if (!timed) pad.visibility = View.GONE
            unit.text = if (stopType == STOP_AFTER_MINUTES) "分钟后停止" else "圈后停止"
        }
        fun row(views: List<TextView>) = LinearLayout(this).apply {
            views.forEach {
                addView(it, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            }
        }
        modes.add(choice("独立计时") { inOrder = false; refresh() })
        modes.add(choice("顺序执行") { inOrder = true; refresh() })
        listOf("一直运行", "按时间", "按圈数").forEachIndexed { type, label ->
            stops.add(choice(label) { stopType = type; refresh() })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(caption("执行方式", 18f))
            addView(row(modes))
            addView(explanation)
            addView(caption("自动停止", 18f))
            addView(row(stops))
            addView(value)
            addView(unit)
            addView(pad)
            addView(LinearLayout(context).apply {
                gravity = Gravity.END
                addView(Button(context).apply {
                    text = "取消"
                    setOnClickListener { closeEditor() }
                })
                addView(Button(context).apply {
                    text = "确定"
                    setOnClickListener {
                        val entered = value.text.toString().toFloatOrNull()
                        val valid = when (stopType) {
                            STOP_AFTER_MINUTES -> entered != null && entered in 0.1f..1440f
                            STOP_AFTER_ROUNDS -> entered != null && entered % 1f == 0f && entered in 1f..100000f
                            else -> true
                        }
                        if (!valid) {
                            toast(if (stopType == STOP_AFTER_ROUNDS) "圈数请输入 1 到 100000 的整数" else "时间请输入 0.1 到 1440 分钟")
                        } else {
                            val kept = if (stopType == STOP_NEVER) PointStore.loadStopValue(this@ClickerService) else entered!!
                            sequence = inOrder
                            PointStore.saveSequence(this@ClickerService, sequence)
                            PointStore.saveStop(this@ClickerService, stopType, kept)
                            modeButton?.setImageResource(modeIcon())
                            closeEditor()
                        }
                    }
                })
            })
        }
        refresh()
        showPanel(panel, 64)
    }

    // ---- recording ----

    private fun toggleRecording() {
        if (recorder != null) {
            stopRecording()
            return
        }
        if (running) return
        closeAddMenu()
        closeEditor()
        askBeforeRecording()
    }

    private fun askBeforeRecording() {
        var clear: CheckBox? = null
        fun choice(label: String, explanation: String, forward: Boolean) = Button(this).apply {
            text = "$label\n$explanation"
            isAllCaps = false
            setOnClickListener {
                val clearFirst = clear?.isChecked == true
                closeEditor()
                if (clearFirst) newSet()
                forwarding = forward
                beginRecording()
            }
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            background = background(0xFFF5F5F5.toInt(), 14)
            addView(TextView(context).apply {
                text = "怎么录？"
                textSize = 18f
                setTextColor(Color.BLACK)
            })
            addView(choice("边录边执行", "下面的应用跟着动，每步慢一拍", true))
            addView(choice("只记录", "没有延迟，下面的应用不动，录完按 ▶", false))
            if (points.isNotEmpty()) {
                clear = CheckBox(context).apply {
                    val name = ProfileStore.current(context)
                    text = if (name == null) "先清空已有的 ${points.size} 个动作（还没保存）"
                    else "录成新的一套（“$name”保留不变）"
                    setTextColor(Color.BLACK)
                    buttonTintList = ColorStateList.valueOf(Color.DKGRAY)
                }
                addView(clear)
            }
            addView(Button(context).apply {
                text = "取消"
                setOnClickListener { closeEditor() }
            })
        }
        showPanel(panel, 96)
    }

    /**
     * Android does not let an app watch touches meant for others, so a see-through layer takes
     * them. When [forwarding], each one is replayed to the app below as soon as the finger lifts.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun beginRecording() {
        val controls = bar ?: return
        val barLayout = barParams ?: return
        val classifier = TouchClassifier(ViewConfiguration.get(this).scaledTouchSlop, keepLine = drawingOne)
        val label = TextView(this).apply {
            textSize = 14f
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val layer = FrameLayout(this).apply {
            addView(label, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(40) })
        }
        layer.setOnTouchListener { _, event ->
            if (busy) return@setOnTouchListener true
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) toast("暂时不能录制双指操作")
            classifier.onTouch(event)?.let { record(it, layer) }
            true
        }
        recorder = layer
        recordingLabel = label
        recorded = 0
        // Markers would be in the way of forwarded gestures. Otherwise they stay, to show what
        // has been recorded, and let touches through to the layer.
        if (forwarding) {
            markers.flatten().forEach { it.visibility = View.GONE }
            lines?.visibility = View.GONE
        } else {
            markers.flatten().forEach(::letTouchesThrough)
        }
        showBusy(layer, false)
        windows.addView(layer, overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        ))
        // Put the bar back on top of the layer, so it can still end the recording.
        windows.removeView(controls)
        windows.addView(controls, barLayout)
        setRecordingLook(true)
        toast(if (drawingOne) "画一笔；想先长按就在起点停一下再画" else "开始录制，做完按红色方块结束")
    }

    /** Red frame: touch away. Yellow: wait, the last action is still being performed. */
    private fun showBusy(layer: View, busy: Boolean) {
        this.busy = busy
        val color = if (busy) 0xFFFFC107.toInt() else Color.RED
        layer.background = GradientDrawable().apply { setStroke(dp(if (busy) 6 else 3), color) }
        recordingLabel?.apply {
            text = when {
                drawingOne -> "画线：画一笔"
                busy -> "执行中…请稍等"
                forwarding -> "录制中：可以操作"
                else -> "只记录：应用不会有反应"
            }
            setTextColor(if (busy) Color.BLACK else Color.WHITE)
            background = background(color, 16)
        }
    }

    private fun letTouchesThrough(view: View) {
        val params = view.layoutParams as WindowManager.LayoutParams
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        windows.updateViewLayout(view, params)
    }

    private fun setRecordingLook(active: Boolean) {
        recordButton?.apply {
            setImageResource(if (active) R.drawable.ic_stop else R.drawable.ic_record)
            if (active) setColorFilter(Color.RED) else clearColorFilter()
            contentDescription = if (active) "结束录制" else "录制"
        }
        // Everything but the record button itself and the close button.
        (editButtons.filter { it !== recordButton && it !== editButtons.last() } + playButton).forEach {
            it?.isEnabled = !active
            it?.alpha = if (active) 0.3f else 1f
        }
        collapseButton?.apply {
            isEnabled = !active
            alpha = if (active) 0.3f else 1f
        }
        bar?.keepScreenOn = active
    }

    private fun record(touch: Recorded, layer: View) {
        if (drawingOne && !touch.point.isDrawn) {
            toast("请按住并划出一条线")
            return
        }
        // The pause since the app had the previous action is how long to wait after it. Without
        // forwarding the app never reacted meanwhile, so leave it some time when playing.
        if (recorded > 0) {
            val shortest = if (forwarding) MIN_INTERVAL_MS else RECORD_ONLY_MIN_WAIT_MS
            points.last().intervalMs = (touch.downAt - recordedEndAt).coerceIn(shortest, MAX_INTERVAL_MS)
        }
        points.add(touch.point)
        recorded++
        PointStore.save(this, points)
        if (forwarding) {
            forward(touch.point, layer)
        } else {
            recordedEndAt = touch.upAt
            addMarker(points.lastIndex)
            markers.last().forEach(::letTouchesThrough)
            // Posted: the layer should not go away while it is handling this touch.
            if (drawingOne) handler.post(::stopRecording)
        }
    }

    /** Replays one recorded action to the app underneath, letting touches through meanwhile. */
    private fun forward(point: ClickPoint, layer: View) {
        fun setTouchable(touchable: Boolean) {
            if (recorder !== layer) return
            val params = layer.layoutParams as WindowManager.LayoutParams
            val through = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            params.flags = if (touchable) params.flags and through.inv() else params.flags or through
            windows.updateViewLayout(layer, params)
            showBusy(layer, !touchable)
        }
        fun ready() {
            recordedEndAt = SystemClock.uptimeMillis()
            setTouchable(true)
        }
        setTouchable(false)
        handler.postDelayed({
            if (recorder === layer) {
                gesture(point, run, ::ready) {
                    ready()
                    toast("这一步没能传给下面的应用")
                }
            }
        }, FORWARD_DELAY_MS)
    }

    private fun stopRecording() {
        val layer = recorder ?: return
        recorder = null
        recordingLabel = null
        windows.removeView(layer)
        markers.flatten().forEach(windows::removeView)
        markers.clear()
        points.indices.forEach(::addMarker)
        lines?.visibility = View.VISIBLE
        setRecordingLook(false)
        if (drawingOne) {
            drawingOne = false
            return
        }
        if (recorded == 0) {
            toast("没有录到操作")
            return
        }
        // A recording is played back in the order it was made.
        sequence = true
        PointStore.saveSequence(this, sequence)
        modeButton?.setImageResource(modeIcon())
        toast("录好了 $recorded 步，按 ▶ 按顺序播放")
    }

    // ---- running ----

    private fun setRunningLook(active: Boolean) {
        playButton?.setImageResource(if (active) R.drawable.ic_stop else R.drawable.ic_play)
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
        closeAddMenu()
        closeEditor()
        if (points.isEmpty()) {
            toast("请先按 ＋ 添加动作")
            return
        }
        val location = IntArray(2)
        controls.getLocationOnScreen(location)
        val area = Rect(location[0], location[1], location[0] + controls.width, location[1] + controls.height)
        val screen = DisplayMetrics().also {
            @Suppress("DEPRECATION") windows.defaultDisplay.getRealMetrics(it)
        }
        val outside = points.indexOfFirst { point ->
            point.isPinch && point.pinchFingers().flatMap { listOf(it.first, it.second) }.any {
                it.x < 0 || it.y < 0 || it.x >= screen.widthPixels || it.y >= screen.heightPixels
            }
        }
        if (outside >= 0) {
            toast("动作 ${outside + 1} 的手指超出屏幕，请把“指”圆点移近中心")
            return
        }
        val covered = points.indexOfFirst { point ->
            if (point.isPinch) {
                point.pinchFingers().any { (from, to) ->
                    area.contains(from.x.toInt(), from.y.toInt()) || area.contains(to.x.toInt(), to.y.toInt())
                }
            } else {
                area.contains(point.x, point.y) ||
                    (point.isSwipe && point.route.any { area.contains(it.x, it.y) })
            }
        }
        if (covered >= 0) {
            toast("控制条挡住了动作 ${covered + 1}，请先移开")
            return
        }
        running = true
        run++
        due = LongArray(points.size) { SystemClock.uptimeMillis() }
        step = 0
        rounds = 0
        if (PointStore.loadStopType(this) == STOP_AFTER_MINUTES) {
            handler.postDelayed(timeUp, (PointStore.loadStopValue(this) * 60_000).toLong())
        }
        setRunningLook(true)
        // Give the windows a moment to become click-through.
        scheduleNext(run, 200)
    }

    private fun stop() {
        if (!running) return
        running = false
        run++
        scheduled?.let(handler::removeCallbacks)
        handler.removeCallbacks(timeUp)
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
        fun finished() {
            if (current != run) return
            // In sequence mode the wait after this action delays the next one instead.
            if (sequence) step = (index + 1) % points.size
            if (sequence && step == 0 && PointStore.loadStopType(this) == STOP_AFTER_ROUNDS) {
                rounds++
                if (rounds >= PointStore.loadStopValue(this)) {
                    stop()
                    toast("已跑完 $rounds 圈，停止")
                    return
                }
            }
            due[if (sequence) step else index] = SystemClock.uptimeMillis() + point.intervalMs
            scheduleNext(current)
        }
        gesture(point, current, ::finished) {
            stop()
            toast("动作 ${index + 1} 无法执行（可能超出屏幕），已停止")
        }
    }

    /** Performs one action. [current] is the run it belongs to: stopping ends a held drag. */
    private fun gesture(point: ClickPoint, current: Int, finished: () -> Unit, failed: () -> Unit) {
        val start = Path().apply { moveTo(point.x.toFloat(), point.y.toFloat()) }
        val path = Path(start).apply {
            if (point.isSwipe) point.route.drop(1).forEach { lineTo(it.x.toFloat(), it.y.toFloat()) }
        }
        if (point.isPinch) {
            val gesture = GestureDescription.Builder()
            for ((from, to) in point.pinchFingers()) {
                val finger = Path().apply {
                    moveTo(from.x, from.y)
                    lineTo(to.x, to.y)
                }
                gesture.addStroke(GestureDescription.StrokeDescription(finger, 0, point.holdMs))
            }
            if (!send(gesture.build(), finished, finished)) failed()
        } else if (Build.VERSION.SDK_INT >= 26 && point.isSwipe && point.holdBeforeMs > 0) {
            // Touch down, wait, then drag with the same finger. The wait is timed here
            // because Android reports a motionless unfinished stroke as done at once.
            val down = GestureDescription.StrokeDescription(start, 0, 1, true)
            fun lift() {
                send(down.continueStroke(start, 0, 1, false), onCancelled = {}) {}
            }
            val accepted = send(down, onCancelled = finished) {
                if (current != run) {
                    lift() // stopped meanwhile
                } else {
                    val drag = Runnable {
                        releaseHold = null
                        val stroke = down.continueStroke(path, 0, point.holdMs, false)
                        if (!send(stroke, finished, finished)) failed()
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
        } else if (!send(GestureDescription.StrokeDescription(path, 0, point.holdMs), finished, finished)) {
            failed()
        }
    }

    private fun send(
        stroke: GestureDescription.StrokeDescription,
        onCancelled: () -> Unit,
        onCompleted: () -> Unit,
    ) = send(GestureDescription.Builder().addStroke(stroke).build(), onCancelled, onCompleted)

    private fun send(
        gesture: GestureDescription,
        onCancelled: () -> Unit,
        onCompleted: () -> Unit,
    ) = dispatchGesture(
        gesture,
        object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) = onCompleted()
            override fun onCancelled(description: GestureDescription?) = onCancelled()
        },
        handler,
    )
}
