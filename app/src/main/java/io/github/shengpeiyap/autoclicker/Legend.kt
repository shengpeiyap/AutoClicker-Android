package io.github.shengpeiyap.autoclicker

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

private val LEGEND = listOf(
    R.drawable.ic_move to "按住拖动控制条",
    R.drawable.ic_play to "开始；运行时变成 ■ 停止",
    R.drawable.ic_collapse to "收起：只留移动、开始和展开，圆点一起隐藏",
    R.drawable.ic_record to "录制：你的操作会变成圆点，再按一下结束",
    R.drawable.ic_timer to "运行设置（独立计时）：按一下选执行方式和自动停止",
    R.drawable.ic_sequence to "运行设置（顺序执行）：按 1→2→3 一圈一圈做",
    R.drawable.ic_add to "添加动作：单击、长按、滑动、拖拽、画线、缩放",
    R.drawable.ic_delete to "删除最后一个动作",
    R.drawable.ic_folder to "方案：把这套动作另存、载入、删除",
    R.drawable.ic_close to "关闭控制条",
)

/** One row per bar icon with what it does. */
fun legend(context: Context, color: Int) = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    val density = resources.displayMetrics.density
    fun dp(value: Int) = (value * density).roundToInt()
    for ((icon, meaning) in LEGEND) {
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(color)
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(TextView(context).apply {
                text = meaning
                textSize = 14f
                setTextColor(color)
                setPadding(dp(12), 0, 0, 0)
            })
        })
    }
}
