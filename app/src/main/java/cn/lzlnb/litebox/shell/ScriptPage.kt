package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Dialog
import android.net.Uri
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.engine.ScriptPackage
import java.io.File

internal fun NativePage.document(save: Boolean, name: String, action: (Uri) -> Unit) {
    runCatching {
        LocalDocuments.open(activity, root, save, name) { uri ->
            if (uri != null && !activity.isDestroyed && !activity.isFinishing) action(uri)
        }
    }.onFailure { ModuleUi.notice(activity,"文件选择器不可用",1) }
}

internal class ScriptPage(private val a: Activity, private val scripts: LocalScripts) {
    private val page = NativePage(a)
    private val account = scripts.account()
    private lateinit var dialog: Dialog
    fun open() {
        page.heading("本地脚本","脚本拥有宿主进程权限，没有沙箱。导入后不会自动运行，请先审查正文和附带文件。")
        render()
        dialog = page.dialog()
    }
    private fun notice(message: String) = ModuleUi.notice(a,message,1)

    private fun render() {
        page.clearRows()
        page.action("新建脚本", true) { editor(null) }
        page.action("导入脚本包") { importPackage() }
        val names = scripts.names()
        if (names.isNotEmpty()) {
            page.section("已保存 · " + names.size)
            val list = page.panel()
            for (name in names) {
                val state = if (scripts.running(name)) "已加载" else "未加载"
                val hint = listOf(state, if (scripts.auto(name)) "自动启动" else "", scripts.reason(name))
                    .filter(String::isNotEmpty).joinToString(" · ")
                page.item(list,name,hint) { detail(name) }
            }
        }
        page.action("查看事件适配") {
            val status = NativePage(a)
            status.heading("事件适配","以下结果仅表示在当前版本找到了相应宿主入口。")
            val panel = status.panel()
            scripts.adapters.toSortedMap().forEach { (id,ready) ->
                status.item(panel,id,end=if(ready) "已定位" else "未匹配")
            }
            status.dialog()
        }
    }

    private fun importPackage() = page.document(false,"") { uri ->
        scripts.request(a,"",{ notice(it); render() }) {
            val archive = File.createTempFile("script-", ".zip", a.cacheDir)
            try {
                checkNotNull(a.contentResolver.openInputStream(uri)).use { input ->
                    archive.outputStream().use { output ->
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= 20*1024*1024) { "脚本包不能超过 20 MiB" }
                            output.write(buf,0,n)
                        }
                    }
                }
                "已导入 " + scripts.library.install(archive) + "，未加载"
            } finally { archive.delete() }
        }
    }

    private fun detail(name: String) {
        val detail = NativePage(a)
        lateinit var window: Dialog
        detail.heading(name, "加载后可响应事件和注册菜单。自动启动只对当前账号生效。")
        fun update() {
            detail.clearRows()
            val loaded = scripts.running(name)
            val auto = scripts.auto(name)
            fun run(action: () -> String) {
                scripts.request(a, name, { notice(it); if (window.isShowing) update() }, action)
            }
            detail.action(if (loaded) "停止脚本" else "加载脚本", true) {
                if (loaded) run { scripts.stop(name); "已停止" }
                else detail.confirm("加载脚本？", "会执行正文并接收宿主事件。仅加载你信任的脚本。","确认加载") {
                    run {
                        scripts.loadNow(name,account,scripts.library.revision(name))
                        "已加载"
                    }
                }
            }
            detail.action(if (auto) "关闭自动启动" else "开启自动启动") {
                fun change() = run {
                    scripts.setAuto(account,name,!auto)
                    if (auto) "已关闭自动启动" else "下次启动或切回当前账号时加载"
                }
                if (auto) change()
                else detail.confirm("允许自动启动？","此脚本以后可在登录该账号后自行运行。脚本更改后需重新确认。","确认开启",::change)
            }
            if (scripts.reason(name).isNotEmpty()) {
                ModuleUi.add(detail.content, detail.label(scripts.reason(name),13,ModuleUi.DANGER),12)
            }
            detail.action("查看和编辑代码") { editor(name) { update() } }
            detail.action("查看本地日志") {
                val logs = NativePage(a)
                logs.heading("本地日志",name)
                val file = File(scripts.library.folder(name),"error.txt")
                val text = if (file.isFile) file.readText().takeLast(16000) else "暂无记录"
                ModuleUi.add(logs.content,logs.label(text,13).apply { setTextIsSelectable(true) },16)
                logs.dialog()
            }
            detail.action("导出脚本包") {
                detail.confirm("导出这份脚本？","将打包正文和资源。请先检查自行写入的文件，确保不含隐私。","选择位置") {
                    detail.document(true,"$name.zip") { uri ->
                        run {
                            val bytes = ScriptPackage.pack(scripts.library.prepare(name))
                            checkNotNull(a.contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
                            "已导出"
                        }
                    }
                }
            }
            detail.action("删除脚本") {
                detail.confirm("删除脚本？","脚本、资源和本地数据均会删除。引用它的任务将无法执行。","确认删除") {
                    scripts.request(a, name, { notice(it); window.dismiss() }) {
                        scripts.stop(name)
                        scripts.remove(name)
                        "已删除"
                    }
                }
            }
        }
        update()
        window = detail.dialog()
        window.setOnDismissListener { if (dialog.isShowing) render() }
    }

    private fun editor(existing: String?, onSave: () -> Unit = {}) {
        val editor = NativePage(a)
        editor.heading(existing ?: "新建脚本","保存后可在脚本详情加载。修改已加载脚本前请先停止。")
        val name = editor.input("脚本名",existing.orEmpty()).apply { isEnabled = existing == null }
        val code = editor.input("main.java",existing?.let(scripts::read) ?: "Toast(\"你好，LiteBox\");",true)
        lateinit var window: Dialog
        editor.action("保存", true) {
            val id = name.text.toString().trim()
            val text = code.text.toString()
            var saved = false
            scripts.request(a, "", {
                notice(it)
                if (saved) { window.dismiss(); onSave(); render() }
            }) {
                require(existing != null || id !in scripts.names()) { "该名称已存在" }
                scripts.save(id,text)
                saved = true
                "已保存"
            }
        }
        if (existing != null) editor.action("运行当前代码") {
            val source = code.text.toString()
            editor.confirm("仅运行一次？","执行编辑器中的正文，不保留事件监听和菜单。","确认运行") {
                scripts.execute(a,source,existing,::notice)
            }
        }
        window = editor.dialog()
    }
}
