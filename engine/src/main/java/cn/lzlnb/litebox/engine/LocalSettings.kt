package cn.lzlnb.litebox.engine

import android.content.Context
import org.json.JSONObject

data class Option(val key: String, val label: String, val default: String = "") {
    val isToggle get() = default == "false" || default == "true"
    fun normalize(input: String): String {
        val value = input.trim()
        require(value.length <= 256) { "最多填写 256 个字符" }
        return when (key) {
            "style" -> value.also { require(it == "1" || it == "2") { "样式填 1 或 2" } }
            "djxx" -> value.also { require(it.toIntOrNull() in 0..9999) { "等级范围为 0 到 9999" } }
            "jl" -> value.also { require(it.toIntOrNull() in 0..100) { "间距范围为 0 到 100" } }
            "mode" -> value.also { require(it == "badge" || it == "local") { "请填 badge 或 local" } }
            "hiddenIds" -> value.split('|', ' ', ',', '，').filter { it.isNotBlank() }.distinct()
                .onEach { require(it.toIntOrNull() != null) { "按钮 ID 应为数字" } }.joinToString("|")
            "savePath" -> value.also {
                require(it.startsWith("/storage/emulated/0/") && it.split('/').none { part -> part == ".." } &&
                    !it.contains('\u0000') && it.trimEnd('/') != "/storage/emulated/0") { "请填内部存储下的完整子目录路径" }
            }
            else -> value
        }
    }
}

data class Feature(
    val id: String, val label: String, val group: String,
    val hint: String = "", val restart: Boolean = false,
    val options: List<Option> = emptyList(), val host: String? = null
)

object CommunityCatalog {
    const val QQ = "com.tencent.mobileqq"
    const val TIM = "com.tencent.tim"
    val all = listOf(
        Feature("message.messageRevoke", "消息防撤回", "消息", "仅在本机显示撤回标记", options = listOf(
            Option("mode", "标记方式  ·  badge 为标签，local 为本地提示", "badge"),
            Option("jl", "标记间距", "6"))),
        Feature("message.longPressMessage", "长按消息工具", "消息", "修改文本、图片与语音工具、卡片代码和消息转发等"),
        Feature("profile.avatarFunction", "简洁群管", "消息", "点击头像打开，管理操作按当前群身份显示", options = listOf(
            Option("djtx", "单击头像", "true"),
            Option("sjtx", "双击头像", "true"),
            Option("hzdj", "点击灰字消息", "true"))),
        Feature("message.charAntiStutter", "折叠异常长文本", "消息", "减少特定长文本导致的卡顿"),
        Feature("message.smallEmoji", "小表情发送", "消息"),
        Feature("message.replyRemoveAt", "回复去掉自动 @", "消息"),
        Feature("profile.editboxTip", "输入框提示", "消息", options = listOf(Option("bjkts", "提示文字", "发送消息"))),
        Feature("ui.chatBarPurify", "聊天底栏净化", "界面", "按按钮 ID 隐藏工具栏项目", options = listOf(
            Option("hiddenIds", "要隐藏的按钮 ID，用逗号分隔"))),
        Feature("ui.oldSidebar", "恢复旧版侧边栏", "界面", host = QQ),
        Feature("ui.oldSettings", "恢复旧版设置", "界面", host = QQ),
        Feature("ui.oldGroupNotification", "旧版群通知", "界面", host = QQ),
        Feature("ui.blockPokeAnimation", "屏蔽戳一戳动画", "界面"),
        Feature("ui.blockEmojiAnimation", "屏蔽表情动画", "界面"),
        Feature("ui.blockGroupEffect", "屏蔽进群特效", "界面"),
        Feature("ui.blockKeywordAnimation", "屏蔽关键词动画", "界面"),
        Feature("ui.blockQzoneAds", "屏蔽空间广告", "界面"),
        Feature("ui.blockQQShowAvatar", "隐藏 QQ 秀头像", "界面"),
        Feature("ui.forceNewOnlineStatus", "新版在线状态", "界面"),
        Feature("ui.cancelMiniProgram", "取消下拉小程序", "界面", host = QQ),
        Feature("ui.hideMayKnow", "隐藏可能认识的人", "界面", host = QQ),
        Feature("ui.forceShowFriendFeed", "旧版动态", "界面", options = listOf(Option("style", "样式  ·  1 或 2", "1"))),
        Feature("ui.timShowAvatar", "显示聊天头像", "界面", host = TIM),
        Feature("profile.customHomeLevel", "自定义主页等级", "界面", "仅影响本机显示", options = listOf(Option("djxx", "等级", "1"))),
        Feature("media.blockFlashingImages", "拦截频闪动图", "图片与文件", "仅处理能识别的动图和卡片"),
        Feature("media.useOriginalImage", "加载原图", "图片与文件", "由宿主加载，可能增加流量消耗"),
        Feature("media.sendOriginalImage", "默认发送原图", "图片与文件"),
        Feature("media.imageDisplay", "自定义图片摘要", "图片与文件", options = listOf(Option("caption", "摘要文字", "[图片]"))),
        Feature("media.emojiAsImage", "用图片方式打开表情", "图片与文件"),
        Feature("media.voiceChangeStyle", "语音变声样式", "图片与文件"),
        Feature("media.imageRatio", "调整图片显示比例", "图片与文件"),
        Feature("file.fileRename", "上传安装包自动命名", "图片与文件", "使用应用名和版本号"),
        Feature("file.groupFileDownloadCount", "显示群文件下载次数", "图片与文件"),
        Feature("file.downloadRedirect", "指定下载目录", "图片与文件", "下次初始化下载路径时生效",
            options = listOf(Option("savePath", "下载目录", "/storage/emulated/0/Download/QQ/"))),
        Feature("security.blockQQCall", "屏蔽 QQ 电话", "其他"),
        Feature("security.useSystemBrowser", "用系统浏览器打开网页", "其他"),
        Feature("security.blockNotification", "过滤通知", "其他", options = listOf(
            Option("blockNewFile", "有新文件", "false"), Option("blockMentioned", "有人 @ 我", "false"),
            Option("blockMentionAll", "@ 全体成员", "false"), Option("blockNewAnnouncement", "新公告", "false"),
            Option("blockGroupTodo", "群待办", "false"))),
        Feature("ui.tabletMode", "平板模式", "其他", "完整重启宿主后生效", restart = true)
    )
    fun forHost(host: String): List<Feature> {
        require(host == QQ || host == TIM)
        return all.filter { it.host == null || it.host == host }
    }
}

class LocalSettings internal constructor(private val prefs: android.content.SharedPreferences, host: String) {
    constructor(context: Context, host: String) : this(
        context.getSharedPreferences("litebox_community_v1", Context.MODE_PRIVATE), host)

    val features = CommunityCatalog.forHost(host)
    private val index = features.associateBy { it.id }
    val master get() = prefs.getBoolean("master", true)
    fun setMaster(enabled: Boolean) = prefs.edit().putBoolean("master", enabled).apply()
    fun selected(id: String) = id in index && prefs.getBoolean(id, false)
    fun active(id: String) = master && selected(id)
    fun requiresRestart(id: String) = index[id]?.restart == true
    fun toggle(id: String, enabled: Boolean) {
        require(id in index)
        prefs.edit().putBoolean(id, enabled).apply()
    }
    fun options(spec: Feature): JSONObject {
        val values = JSONObject()
        for (field in spec.options) {
            val saved = prefs.getString(spec.id + "/" + field.key, field.default) ?: field.default
            values.put(field.key, if (field.isToggle) saved.toBoolean() else saved)
        }
        return values
    }
    fun save(id: String, values: Map<String, String>) {
        val fields = index.getValue(id).options
        require(values.keys == fields.map { it.key }.toSet())
        val edit = prefs.edit()
        for (field in fields) {
            val input = values.getValue(field.key)
            val value = if (field.isToggle) input.toBooleanStrict().toString() else field.normalize(input)
            edit.putString(id + "/" + field.key, value)
        }
        edit.apply()
    }
}
