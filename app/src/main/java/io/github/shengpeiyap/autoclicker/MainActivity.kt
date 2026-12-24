package io.github.shengpeiyap.autoclicker

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Explains the permission and opens the floating controls. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var show: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (20 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        fun text(value: String, size: Float = 16f) = TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 0, 0, padding / 2)
            content.addView(this)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value
            setOnClickListener { action() }
            content.addView(this)
        }

        status = text("", 18f)
        text("本应用用“无障碍服务”模拟点击。它不读取屏幕内容，也没有联网权限。")
        button("1. 开启无障碍权限") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        text(
            "如果开关是灰色的（自行安装的应用常见）：到“设置 → 应用 → 自动点击”，" +
                "点右上角 ⋮，选“允许受限制的设置”，再回来开启。",
            13f,
        )
        show = button("2. 显示悬浮控制条") {
            ClickerService.instance?.showControls()
            moveTaskToBack(true)
        }
        text("控制条上的图标", 18f)
        content.addView(legend(this, status.currentTextColor))
        text(
            "\n把红色圆点拖到位置上（滑动和拖拽从数字圆点移向“终”圆点；缩小和放大时数字圆点是中心，“指”圆点决定两根手指的位置和距离）。“画线”是让手指沿你画的那一笔移动，拖动它的任一圆点可以整条移动。点一下圆点可以改动作类型和时间，设置会自动保存。\n\n录制：按 ● 选“边录边执行”（每一步抬手后才传给下面的应用，黄框时请稍等）或“只记录”（没有延迟，下面的应用不动），再按一下结束；录到的步骤就是圆点，可以继续修改。\n\n方案：按文件夹图标可以把当前这套动作另存起名，之后随时载入；载入后的改动会自动存回该方案。\n\n" +
                "只能点屏幕上正在显示的画面，熄屏或旋转屏幕会停止。部分游戏禁止使用连点器，请自行确认规则。",
        )
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(content)
        })
    }

    override fun onResume() {
        super.onResume()
        val ready = ClickerService.instance != null
        status.text = if (ready) "✅ 无障碍权限已开启" else "⚠️ 尚未开启无障碍权限"
        show.isEnabled = ready
    }
}
