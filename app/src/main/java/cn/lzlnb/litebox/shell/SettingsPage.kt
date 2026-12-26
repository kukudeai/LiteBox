package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Dialog
import android.widget.EditText
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.engine.BusinessEngine
import cn.lzlnb.litebox.engine.CommunityCatalog
import cn.lzlnb.litebox.engine.Feature
import cn.lzlnb.litebox.engine.LocalSettings

internal object SettingsPage {
    @androidx.annotation.MainThread
    fun open(activity: Activity, settings: LocalSettings, engine: BusinessEngine?, scripts: LocalScripts) {
        val host = if (activity.packageName == CommunityCatalog.TIM) "TIM" else "QQ"
        val page = NativePage(activity)
        page.heading("LiteBox 社区版", "不同应用的设置互相独立，同一应用内的账号共用开关。", "$host   /   本地设置")
        fun render() {
            val body = page.content
            body.removeViews(3, body.childCount - 3)
            page.toggle(page.panel(), "模块总开关", "不会清空各项设置", settings.master) {
                settings.setMaster(it)
                if (engine != null) scripts.timers.refresh()
                engine?.refresh()
            }
            page.section("功能")
            val groups = page.panel()
            settings.features.groupBy { it.group }.forEach { (title, items) ->
                val count = items.count { settings.selected(it.id) }
                val pending = items.any { engine?.status(it.id) == "完整重启后生效" }
                page.item(groups, title, if (pending) "完整重启后生效" else "", "$count / " + items.size + "   ›") {
                    group(activity, settings, engine, title, items).setOnDismissListener { render() }
                }
            }
            page.section("工具")
            val tools = page.panel()
            page.item(tools, "本地脚本", "导入、编辑、加载和设置自动启动") { ScriptPage(activity, scripts).open() }
            page.item(tools, "定时任务", "消息、群打卡、资料点赞和脚本") { TimerPage(activity, scripts).open() }
        }
        render()
        page.dialog()
    }

    private fun group(a: Activity, settings: LocalSettings, engine: BusinessEngine?,
                      title: String, items: List<Feature>): Dialog {
        val page = NativePage(a)
        page.heading(title, if (settings.master) "点按行切换，部分功能还可单独配置。" else "总开关已关闭，仍可保存配置。")
        fun render() {
            val body = page.content
            body.removeViews(3, body.childCount - 3)
            val panel = page.panel()
            for (spec in items) {
                val status = engine?.status(spec.id).orEmpty()
                val detail = listOf(spec.hint, status).filter { it.isNotBlank() }.joinToString(" · ")
                page.toggle(panel, spec.label, detail, settings.selected(spec.id)) {
                    settings.toggle(spec.id, it)
                    engine?.refresh()
                    if (spec.restart) page.root.post { render() }
                }
                if (spec.options.isNotEmpty()) {
                    page.item(panel, "设置 · " + spec.label, end = "编辑") { edit(a, spec, settings, engine) }
                }
            }
        }
        render()
        return page.dialog()
    }

    private fun edit(a: Activity, spec: Feature, settings: LocalSettings, engine: BusinessEngine?) {
        val page = NativePage(a)
        page.heading(spec.label, "保存选项后，返回上一级开启功能。")
        val data = settings.options(spec)
        val values = mutableMapOf<String, String>()
        val inputs = mutableMapOf<String, EditText>()
        val toggles = if (spec.options.any { it.isToggle }) page.panel() else null
        for (option in spec.options) {
            if (option.isToggle) {
                val checked = data.optBoolean(option.key)
                values[option.key] = checked.toString()
                page.toggle(requireNotNull(toggles), option.label, "", checked) { values[option.key] = it.toString() }
            } else inputs[option.key] = page.input(option.label, data.getString(option.key))
        }
        lateinit var dialog: Dialog
        page.action("保存", true) {
            for ((key, input) in inputs) values[key] = input.text.toString()
            try {
                settings.save(spec.id, values)
                engine?.refresh()
                dialog.dismiss()
                ModuleUi.notice(a, "已保存", 0)
            } catch (invalid: IllegalArgumentException) {
                ModuleUi.notice(a, invalid.message ?: "请检查输入", 1)
            }
        }
        dialog = page.dialog()
    }

}
