package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.*
import android.view.WindowManager
import android.widget.*
import cn.lzlnb.litebox.api.ModuleUi.*

/** View-only components, safe to inflate with host resources. */
internal class NativePage(val activity: Activity) {
    fun dp(value: Int) = dp(activity, value.toFloat())
    val content = boundedColumn(activity, 600).apply {
        setPadding(dp(18), dp(22), dp(18), dp(38))
    }
    private val stage = boundedColumn(activity, 600).apply {
        addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    val root = ScrollView(activity).apply {
        isFillViewport = true
        setBackgroundColor(BACKGROUND)
        if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        addView(stage, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        setOnApplyWindowInsetsListener { _, insets ->
            val safe = safeInsets(insets)
            setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
    }
    fun label(value: String, size: Int = 14, color: Int = INK, bold: Boolean = false) =
        text(activity, value, size, color, bold).apply { setLineSpacing(dp(2).toFloat(), 1.08f) }

    fun heading(title: String, detail: String, badge: String = "LITEBOX   /   COMMUNITY") {
        add(content, label(badge, 12, ACCENT, true).apply { letterSpacing = .08f }, 2)
        add(content, label(title, 27, INK, true), 9)
        add(content, label(detail, 14, MUTED), 7)
    }
    fun section(title: String) = add(content, label(title, 15, INK, true), 24)
    fun panel() = card(activity).also {
        it.setPadding(dp(14), dp(8), dp(14), dp(8))
        add(content, it, 10)
    }
    fun item(parent: LinearLayout, title: String, hint: String = "", end: String = "›",
             action: (() -> Unit)? = null): TextView {
        if (parent.childCount > 0) add(parent, divider(activity), 0)
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            setPadding(dp(4), dp(11), dp(4), dp(11))
        }
        val labels = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        add(labels, label(title, 15, INK, true), 0)
        if (hint.isNotBlank()) add(labels, label(hint, 12, MUTED), 4)
        row.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val value = label(end, if (end == "›") 22 else 13, ACCENT, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        if (end.isNotEmpty()) row.addView(value)
        if (action != null) {
            row.background = ripple(activity, SURFACE, 12)
            row.setOnClickListener { action() }
        }
        add(parent, row, 0)
        return value
    }
    fun toggle(parent: LinearLayout, title: String, hint: String, checked: Boolean,
               changed: (Boolean) -> Unit) {
        var state = checked
        lateinit var value: TextView
        fun render() {
            value.text = if (state) "已开" else "关闭"
            value.setTextColor(if (state) ACCENT else MUTED)
            value.background = shape(activity, if (state) ACCENT_SOFT else SURFACE_SUBTLE, 16)
            (value.parent as View).contentDescription = title + "，" + value.text
        }
        value = item(parent, title, hint, "开关") {
            changed(!state)
            state = !state
            render()
        }
        render()
    }
    fun input(title: String, initial: String, multiline: Boolean = false) = EditText(activity).also {
        add(content, label(title, 14, INK, true), 18)
        styleInput(it)
        it.setSingleLine(!multiline)
        if (multiline) {
            it.minLines = 6
            it.gravity = Gravity.TOP or Gravity.START
            it.typeface = Typeface.MONOSPACE
        }
        it.setText(initial)
        add(content, it, 8)
    }
    fun action(title: String, primary: Boolean = false, run: () -> Unit) =
        add(content, button(activity, title, primary, run), 12)
    fun clearRows() {
        content.removeViews(3, content.childCount - 3)
    }
    fun confirm(title: String, detail: String, button: String, run: () -> Unit) {
        val page = NativePage(activity)
        page.heading(title, detail)
        lateinit var alert: Dialog
        page.action(button, true) { alert.dismiss(); run() }
        alert = page.dialog()
    }
    fun dialog(): Dialog {
        val dialog = dialog(activity)
        val back = button(activity, "返回", false) { dialog.dismiss() }
        stage.addView(back, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(18), 0, dp(18), dp(32))
        })
        dialog.setContentView(root)
        dialog.show()
        fullscreen(dialog, BACKGROUND) { true }
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        root.requestApplyInsets()
        return dialog
    }
}
