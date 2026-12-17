/** 展示可关闭的只读安全与许可声明，不持有接受状态或启动门禁。 */
package com.mcarplay.app.legal

import android.app.Activity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.mcarplay.app.R
import com.mcarplay.app.i18n.AppLanguage
import com.mcarplay.app.ui.PanelWindow

/** 启动与菜单均可查看的只读声明，无倒计时、滚动限制或接受按钮。 */
object DisclaimerDialog {
    /** 弹窗高度占可用屏幕的比例，留出外部点击关闭区域。 */
    private const val WINDOW_HEIGHT_FRACTION = 0.78f

    /** 分节标题字号，单位 sp，与原声明排版一致。 */
    private const val TITLE_TEXT_SIZE_SP = 13.5f

    /** 正文字号，单位 sp，与原声明排版一致。 */
    private const val BODY_TEXT_SIZE_SP = 12.5f

    /** 非首节标题的上方间距，单位 dp。 */
    private const val SECTION_GAP_DP = 14

    /** 标题和正文间距，单位 dp。 */
    private const val TITLE_BOTTOM_GAP_DP = 5

    /** 正文行间额外间距，单位 dp。 */
    private const val BODY_LINE_SPACING_DP = 4

    /**
     * 展示当前语言的声明，允许关闭、返回键和外部点击退出。
     * @param activity 手动打开声明的界面宿主。
     * @param onDismiss 任意方式关闭后清理宿主引用的回调。
     * @return 已显示的只读弹窗。
     */
    fun show(
        activity: Activity,
        onDismiss: (() -> Unit)? = null,
    ): AlertDialog {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_disclaimer, null)
        val subtitle = view.findViewById<TextView>(R.id.disclaimerSubtitle)
        val sections = view.findViewById<LinearLayout>(R.id.disclaimerSections)
        val closeButton = view.findViewById<TextView>(R.id.btnDisclaimerClose)

        renderSections(activity, sections)

        subtitle.text = activity.getString(R.string.disclaimer_reread, DisclaimerContent.CURRENT_VERSION)

        val dialog =
            AlertDialog
                .Builder(activity)
                .setView(view)
                .create()

        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        closeButton.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener {
            onDismiss?.invoke()
        }

        dialog.setOnShowListener {
            // 宽度 92%、高度 78% 屏高；登记后旋转时由 Activity 调 resizeShowing 重算
            PanelWindow.apply(dialog, activity, WINDOW_HEIGHT_FRACTION)
        }
        dialog.show()
        return dialog
    }

    /**
     * 逐节渲染当前语言的标题和正文，保持原排版与滚动阅读。
     * @param activity 提供语言、颜色和屏幕密度的宿主。
     * @param container 用于依次添加分节视图的容器。
     * @return 无；只更新给定容器。
     */
    private fun renderSections(
        activity: Activity,
        container: LinearLayout,
    ) {
        val density = activity.resources.displayMetrics.density
        DisclaimerContent.sectionsFor(AppLanguage.current(activity)).forEachIndexed { index, section ->
            val title = TextView(activity)
            title.text = section.title
            title.setTextColor(activity.getColor(R.color.m3_primary))
            title.textSize = TITLE_TEXT_SIZE_SP
            title.setTypeface(title.typeface, android.graphics.Typeface.BOLD)
            title.setPadding(0, (if (index == 0) 0 else SECTION_GAP_DP * density).toInt(), 0, (TITLE_BOTTOM_GAP_DP * density).toInt())
            container.addView(title)

            val body = TextView(activity)
            body.text = section.body
            body.setTextColor(activity.getColor(R.color.m3_on_var))
            body.textSize = BODY_TEXT_SIZE_SP
            body.setLineSpacing(BODY_LINE_SPACING_DP * density, 1f)
            body.setPadding(0, 0, 0, 0)
            container.addView(
                body,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }
}
