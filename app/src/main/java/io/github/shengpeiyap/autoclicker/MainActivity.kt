package io.github.shengpeiyap.autoclicker

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONException
import java.io.IOException
import java.io.InputStream

/** Explains the permission and opens the floating controls. */
class MainActivity : Activity() {
    private companion object {
        const val EXPORT = 1
        const val IMPORT = 2
        const val MOST_BYTES = 2_000_000
    }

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
        button("导出方案到文件") { pickFile(Intent.ACTION_CREATE_DOCUMENT, EXPORT) }
        button("从文件导入方案") { pickFile(Intent.ACTION_OPEN_DOCUMENT, IMPORT) }
        text("文件可以备份，或复制到另一台手机导入。同名方案不会被覆盖。", 13f)
        text("控制条上的图标", 18f)
        content.addView(legend(this, status.currentTextColor))
        text(
            "\n把红色圆点拖到位置上（滑动和拖拽从数字圆点移向“终”圆点；缩小和放大时数字圆点是中心，“指”圆点决定两根手指的位置和距离）。“画线”是让手指沿你画的那一笔移动，拖动它的任一圆点可以整条移动。点一下圆点可以改动作类型和时间，设置会自动保存。\n\n录制：按 ● 选“边录边执行”（每一步抬手后才传给下面的应用，黄框时请稍等）或“只记录”（没有延迟，下面的应用不动），再按一下结束；录到的步骤就是圆点，可以继续修改。\n\n方案：按文件夹图标可以把当前这套动作另存起名，之后随时载入；载入后的改动会自动存回该方案。\n\n自动停止：按时钟或循环图标，可以选跑多少分钟，或顺序执行跑多少圈后停止。\n\n" +
                "只能点屏幕上正在显示的画面，熄屏或旋转屏幕会停止。部分游戏禁止使用连点器，请自行确认规则。",
        )
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(content)
        })
    }

    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()

    /** The system's file picker, so the app needs no storage permission. */
    private fun pickFile(action: String, request: Int) {
        if (request == EXPORT && ProfileStore.export(this) == null) {
            toast("还没有可以导出的动作")
            return
        }
        val intent = Intent(action).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // Some file apps label JSON files differently, so importing accepts any type.
            type = if (request == EXPORT) "application/json" else "*/*"
            if (request == EXPORT) putExtra(Intent.EXTRA_TITLE, "autoclicker-方案.json")
        }
        try {
            startActivityForResult(intent, request)
        } catch (error: ActivityNotFoundException) {
            toast("手机上没有可用的文件管理器")
        }
    }

    @Deprecated("The replacement needs AndroidX.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            if (requestCode == EXPORT) {
                val content = ProfileStore.export(this) ?: return
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(content.toByteArray()) }
                toast("已导出")
            } else if (requestCode == IMPORT) {
                val content = contentResolver.openInputStream(uri)!!.use { read(it) }
                val added = ProfileStore.import(this, content)
                toast(if (added == 0) "没有新的方案" else "导入了 $added 个方案，按控制条上的文件夹载入")
            }
        } catch (error: JSONException) {
            toast("这不是 AutoClicker 的方案文件，或内容已损坏")
        } catch (error: IOException) {
            toast("读写文件失败")
        } catch (error: SecurityException) {
            toast("读写文件失败")
        }
    }

    private fun read(stream: InputStream): String {
        val buffer = ByteArray(MOST_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val count = stream.read(buffer, size, buffer.size - size)
            if (count < 0) break
            size += count
        }
        if (size > MOST_BYTES) throw IOException("file too large")
        return String(buffer, 0, size)
    }

    override fun onResume() {
        super.onResume()
        val ready = ClickerService.instance != null
        status.text = if (ready) "✅ 无障碍权限已开启" else "⚠️ 尚未开启无障碍权限"
        show.isEnabled = ready
    }
}
