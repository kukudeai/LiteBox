package cn.lzlnb.litebox.engine

import java.io.File
import org.json.JSONObject

enum class MessageAction(val label: String, val section: String) {
    EDIT("修改文本","消息"),
    REACT("回应表情","消息"),
    ONLINE("在线美女","网页与资料"),
    AUDIO("提取音频","语音与视频"),
    VIDEO("视频主页","网页与资料"),
    CAPTION("图片外显","图片"),
    LINK("图片链接","图片"),
    DRESS("好友装扮","网页与资料"),
    PIXELS("图片加解","图片"),
    UPLOAD("上传头像","图片"),
    CLONE("克隆头像","图片"),
    CARD("卡片代码","消息"),
    RAW("原始消息","消息"),
    VOICE("声聊语音(声聊样式)","语音与视频"),
    FORWARD("消息转发","消息")
}

enum class GroupAction(val label: String) {
    MUTE("禁言"), UNMUTE("解禁"), KICK("踢出"),
    MUTE_ALL("全体禁言"), UNMUTE_ALL("全体解禁"),
    PROMOTE("上管"), DEMOTE("下管"), TITLE("头衔"), RENAME("修改群名片"), RECALL("撤回")
}

internal data class GroupRights(
    val owner: Boolean, val admin: Boolean, val self: Boolean,
    val targetAdmin: Boolean?, val muted: Boolean?
) {
    fun allowed(): Set<GroupAction> = buildSet {
        val manager = owner || admin
        val canManage = !self && (owner || (admin && targetAdmin == false))
        if (self || manager) add(GroupAction.RENAME)
        if (self || canManage) add(GroupAction.RECALL)
        if (canManage) {
            add(GroupAction.MUTE); add(GroupAction.UNMUTE); add(GroupAction.KICK)
        }
        if (manager && muted != null) add(if (muted) GroupAction.UNMUTE_ALL else GroupAction.MUTE_ALL)
        if (owner) {
            if (!self && targetAdmin != null) add(if (targetAdmin) GroupAction.DEMOTE else GroupAction.PROMOTE)
            add(GroupAction.TITLE)
        }
    }
}

/** Captured once when the user opens a menu. Never resolve a target from the current chat later. */
class MessageTarget(
    private val engine: BusinessEngine, val record: Any, val avatar: Boolean, val account: String
) {
    private val shell = engine.shell
    private val h = engine.utils
    private val feature = if (avatar) "profile.avatarFunction" else "message.longPressMessage"
    private fun str(key: String) = runCatching { h.get(record,key)?.toString().orEmpty() }.getOrDefault("")
    private val number = Regex("[1-9][0-9]{4,19}")
    val type = str("chatType").toIntOrNull() ?: 0
    val peer = str("peerUid")
    val sender = str("senderUin")
    val name = str("sendMemberName").ifBlank { str("sendNickName") }.ifBlank { sender }
    private val id = str("msgId")
    private val sequence = str("msgSeq")
    val group = type == 2 && number.matches(peer)
    val known = number.matches(sender)
    val tim = shell.hostPackage() == CommunityCatalog.TIM
    val hostPackage = shell.hostPackage()
    val host = HostServices(shell,::checkCurrent)
    fun selectionHost(active: () -> Boolean) = HostServices(shell) {
        checkCurrent()
        check(active()) { "转发已停止" }
    }
    val timestamp = str("msgTime").toLongOrNull()?.let { if (it < 1000000000000L) it*1000 else it } ?: 0L
    val supportsCompose get() = engine.messages.composeReady
    private val elements = (h.get(record,"elements") as? List<*>)?.filterNotNull().orEmpty()
    private fun parts(kind: String) = elements.mapNotNull { runCatching { h.get(it,kind) }.getOrNull() }
    private fun prop(part: Any, key: String) = runCatching { h.get(part,key)?.toString().orEmpty() }.getOrDefault("")
    val text = parts("textElement").joinToString("") { prop(it,"content") }
    val card = parts("arkElement").joinToString("") { prop(it,"bytesData") }
    val caption get() = prop(picture(),"summary")
    private fun picture() = parts("picElement").firstOrNull() ?: error("请选择图片消息")
    val mentions: Map<String,String> by lazy {
        buildMap {
            for (item in parts("textElement")) {
                if (prop(item,"atType").toIntOrNull() in listOf(null,0)) continue
                val uid = listOf("atUid","atNtUin","atNtUid").map { prop(item,it) }
                    .firstOrNull { number.matches(it) || it.startsWith("u_") } ?: continue
                put(uid,prop(item,"content").ifBlank { uid })
            }
        }
    }
    fun valid(): Boolean = account.isNotBlank() && engine.earlyConfigured(feature) && shell.sessionActive() && shell.currentAccount() == account &&
        str("peerUid") == peer && str("senderUin") == sender && str("chatType") == type.toString() &&
        str("msgId") == id && str("msgSeq") == sequence

    fun checkCurrent() = check(valid()) { "账号、功能或消息已变化，请重新打开菜单" }
    private fun contact(): Any {
        checkCurrent()
        require(type > 0 && peer.isNotBlank()) { "找不到原会话" }
        return host.contact(type,peer,null)
    }
    fun rights(): Set<GroupAction> {
        checkCurrent()
        if (!avatar || !known) return emptySet()
        if (!group) return if (sender == account) setOf(GroupAction.RECALL) else emptySet()
        val owner = runCatching { host.groupRole(peer,account,true) }.getOrDefault(false)
        val admin = owner || runCatching { host.groupRole(peer,account,false) }.getOrDefault(false)
        val protected = if (admin) runCatching { host.groupRole(peer,sender,false) }.getOrNull() else null
        val muted = if (admin) runCatching { host.groupMuted(peer) }.getOrNull() else null
        checkCurrent()
        return GroupRights(owner,admin,sender == account,protected,muted).allowed()
    }
    fun manage(action: GroupAction, value: String): String {
        check(action in rights()) { "当前群身份或状态已变化，请重新打开菜单" }
        checkCurrent()
        when (action) {
            GroupAction.MUTE -> {
                val seconds = value.toLongOrNull()
                require(seconds != null && seconds in 1..2592000) { "禁言时间为 1～2592000 秒" }
                host.mute(peer,sender,seconds)
            }
            GroupAction.UNMUTE -> host.mute(peer,sender,0)
            GroupAction.KICK -> host.kick(peer,sender,value == "reject")
            GroupAction.MUTE_ALL,GroupAction.UNMUTE_ALL -> host.muteAll(peer,action == GroupAction.MUTE_ALL)
            GroupAction.PROMOTE,GroupAction.DEMOTE -> host.groupAdmin(peer,sender,action == GroupAction.PROMOTE)
            GroupAction.TITLE -> {
                require(value.length <= 18) { "头衔最多 18 字" }
                host.groupTitle(peer,sender,value)
            }
            GroupAction.RENAME -> {
                require(value.isNotBlank() && value.length <= 60) { "请填 1～60 字" }
                host.groupCard(peer,sender,value)
            }
            GroupAction.RECALL -> host.recallAwait(contact(),id.toLong())
        }
        return "已提交" + action.label
    }
    fun originalText(): String { checkCurrent(); return JSONObject(h.describe(record)).toString(2) }
    fun draft() = engine.messages.draft(account,record) ?: text
    fun edit(text: String): String {
        checkCurrent()
        require(this.text.isNotEmpty()) { "请选择文字消息" }
        return if (!engine.messages.edit(account,record,text)) "已保存，消息重新显示时生效"
            else if (text.isEmpty()) "已恢复原文" else "已修改本机显示"
    }
    fun updateCaption(value: String) {
        checkCurrent()
        engine.settings.save("media.imageDisplay",mapOf("caption" to value))
        engine.settings.toggle("media.imageDisplay",true)
        engine.refresh()
    }
    fun react(count: Int) {
        require(group && !tim && count in 1..20) { "请在 QQ 群聊中输入 1～20 的回应数量" }
        var sent = 0
        try {
            (1..100).shuffled().take(count).forEach {
                checkCurrent(); host.emoji(record,it,1); sent++
                if (sent < count) Thread.sleep(150)
            }
        } catch (_: Exception) { error("已完成 $sent 个回应，请检查群消息") }
    }
    fun sendCard(value: String) { JSONObject(value); host.card(contact(),value) }
    fun voice() {
        require(group) { "请选择群聊语音" }
        val ptt = parts("pttElement").firstOrNull() ?: error("请选择语音消息")
        engine.messages.voice.send(host,peer,prop(ptt,"md5HexStr"),account,::checkCurrent)
    }
    fun audio() {
        val video = parts("videoElement").firstOrNull() ?: error("请选择视频消息")
        val hash = prop(video,"videoMd5")
        val folder = if (tim) "Tim" else "MobileQQ"
        val source = listOf("filePath","videoPath").map { File(prop(video,it)) }.firstOrNull { it.isFile && it.length()>0 }
            ?: run {
                require(hash.matches(Regex("[a-fA-F0-9]{32}"))) { "此视频尚未缓存" }
                val base = shell.context().getExternalFilesDir(null)?.parentFile
                File(base,"Tencent/$folder/shortvideo/$hash/$hash.mp4")
            }
        check(source.isFile && source.length() > 0) { "请先观看视频完成缓存" }
        host.videoVoiceAwait(contact(),source)
    }
    fun pictureLink(): String {
        checkCurrent()
        val url = host.pictureUrl(picture())
        require(url.startsWith("https://") || url.startsWith("http://")) { "未获取图片链接" }
        return url
    }
    fun originalPicture() = host.original(record,picture())
    fun sendPicture(image: File) = host.sendPicture(contact(),image)
    fun forward(destinations: List<Pair<Int,String>>, active: () -> Boolean, progress: (Int) -> Unit) {
        require(destinations.isNotEmpty() && destinations.distinct().size == destinations.size)
        val service = selectionHost(active)
        for (batch in destinations.chunked(10)) {
            val targets = batch.mapTo(arrayListOf()) { (type,uid) ->
                require(type in 1..2 && number.matches(uid))
                service.contact(type,uid,null)
            }
            service.forward(record,targets,true,progress)
        }
    }
    fun repeatMessage() = host.repeat(record,true)
    fun poke() = engine.messages.poke(host,record)
    fun delete() = host.delete(record)
    fun mention(value: String) = host.sendAwait(contact(),"[atUin=$sender] $value")
    fun ai() = host.aiChat(peer,str("peerName"))
    fun toggleCompose() = engine.messages.toggleCompose()
}
