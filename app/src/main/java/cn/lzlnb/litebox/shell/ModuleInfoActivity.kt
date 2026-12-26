package cn.lzlnb.litebox.shell

import android.app.Activity
import android.os.Bundle
import android.view.View
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.engine.CommunityCatalog

class ModuleInfoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val page = NativePage(this)
        page.heading("LiteBox 社区版", "本地运行，无需登录。请在宿主内修改设置。", "LITEBOX   /   " + BuildConfig.VERSION_NAME)
        page.section("开始使用")
        val guide = page.panel()
        page.item(guide, "01   选择作用域", "在 LSPosed 启用模块，按需勾选 QQ、TIM 或小米屏幕录制。", "")
        page.item(guide, "02   完整重启宿主", "结束对应应用进程并重新打开。", "")
        page.item(guide, "03   打开 LiteBox", "在 QQ 或 TIM 的设置页或首页加号菜单寻找入口。各版本可用入口可能不同。", "")
        page.section("功能清单")
        val list = page.panel()
        for ((host, name) in listOf(CommunityCatalog.QQ to "QQ", CommunityCatalog.TIM to "TIM")) {
            val features = CommunityCatalog.forHost(host)
            page.item(list, name, if (host == CommunityCatalog.QQ) "适配目标 9.0.65–9.3.85+" else "适配目标 4.0.97+",
                      features.size.toString() + " 项   ›") {
                val detail = NativePage(this)
                detail.heading(name + " 功能", "此处仅展示清单。具体可用性取决于宿主版本。")
                for ((group, rows) in features.groupBy { it.group }) {
                    detail.section(group)
                    val card = detail.panel()
                    for (row in rows) detail.item(card, row.label, row.hint, "")
                }
                detail.section("工具")
                detail.item(detail.panel(), "本地脚本", "编辑、导入导出、手动执行、加载事件和自动启动。", "")
                detail.item(detail.panel(), "定时任务", "按账号安排消息、群打卡、资料点赞和脚本。", "")
                detail.dialog()
            }
        }
        page.item(list, "澎湃录屏上岛", "需 Android 13 及以上、设备支持和录屏通知权限。", "")
        ModuleUi.add(page.content, page.label("社区版与完整版包名相同，无法并存。更换版本前请自行备份需要保留的数据。", 13, ModuleUi.MUTED), 22)
        setContentView(page.root)
    }
}
