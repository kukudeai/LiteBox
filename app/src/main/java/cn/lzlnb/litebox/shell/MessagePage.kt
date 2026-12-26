package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.engine.GroupAction
import cn.lzlnb.litebox.engine.MessageAction
import cn.lzlnb.litebox.engine.MessageTarget
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.DateFormat
import java.util.Base64
import java.util.Date
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class MessagePage(private val a: Activity, private val target: MessageTarget, private val scripts: LocalScripts) {
    companion object {
        private val workers = ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,ArrayBlockingQueue(8),
            { job -> Thread(job,"LiteBox-Message").apply { isDaemon = true } }).apply { allowCoreThreadTimeOut(true) }
    }
    private val page = NativePage(a)
    private lateinit var window: Dialog
    private var busy = false
    private val who get() = target.name + "  ·  QQ " + target.sender
    private val destination get() = if (target.group) "群 " + target.peer else "原聊天"
    private fun alive() = !a.isDestroyed && !a.isFinishing && window.isShowing
    private fun notice(value: String) { if (alive() && value.isNotBlank()) ModuleUi.notice(a,value,1) }
    private fun fail(error: Throwable) {
        notice(when (error) {
            is IllegalArgumentException, is IllegalStateException -> error.message?.take(120) ?: "请检查输入和消息类型"
            is java.util.concurrent.RejectedExecutionException -> "当前任务繁忙，请稍后再试"
            is java.io.IOException -> "媒体暂不可用，请先检查原图或本地缓存"
            else -> "当前版本或消息暂不支持该操作，请检查实际结果"
        })
    }
    private fun safe(action: () -> Unit) {
        try { target.checkCurrent(); action() } catch (error: Exception) { fail(error) }
    }
    private fun <T> work(job: () -> T, done: (T) -> Unit) = runJob(job,{},done)
    private fun <T> runJob(job: () -> T, discard: (T) -> Unit, done: (T) -> Unit) {
        if (busy) return notice("正在处理，请稍候")
        busy = true
        try {
            workers.execute {
                val result = runCatching { target.checkCurrent(); job() }
                a.runOnUiThread {
                    busy = false
                    if (!alive() || !target.valid()) {
                        result.onSuccess(discard)
                        notice("账号、功能或消息已变化，请重新打开菜单")
                    } else safe { result.onSuccess(done).onFailure(::fail) }
                }
            }
        } catch (error: Exception) { busy = false; fail(error) }
    }
    private fun submit(success: String = "已提交", action: () -> Unit) = work(action) { notice(success) }
    private fun ask(title: String, detail: String, button: String = "确认执行", action: () -> Unit) =
        page.confirm(title,detail,button) { safe(action) }
    private fun form(title: String, label: String, initial: String, detail: String, submit: String,
                     multiline: Boolean = false, action: (String) -> Unit) {
        val form = NativePage(a)
        form.heading(title,detail)
        val input = form.input(label,initial,multiline)
        lateinit var dialog: Dialog
        form.action(submit,true) { safe {
            action(input.text.toString())
            dialog.dismiss()
        } }
        dialog = form.dialog()
    }
    private fun copy(text: String) {
        target.checkCurrent()
        require(text.isNotBlank()) { "没有可复制的内容" }
        a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LiteBox",text.take(64000)))
        notice(if (text.length > 64000) "已复制前 64000 个字符" else "已复制")
    }
    private fun document(title: String, text: String) {
        val view = NativePage(a)
        view.heading(title,"本机查看。分享前请检查个人信息。")
        view.action("复制",true) { safe { copy(text) } }
        ModuleUi.add(view.content,view.label(text.take(128000),13).apply { setTextIsSelectable(true) },12)
        view.dialog()
    }
    private fun openHost(url: String) {
        target.checkCurrent()
        a.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)).setPackage(target.hostPackage))
    }
    private fun web(url: String) {
        val prefix = URLEncoder.encode(Base64.getEncoder().encodeToString(url.toByteArray()),"UTF-8")
        openHost("mqqapi://forward/url?url_prefix=$prefix")
    }
    private fun profile(uin: String) {
        require(uin.matches(Regex("[1-9][0-9]{4,19}"))) { "没有可用的 QQ 号" }
        openHost("mqqapi://card/show_pslcard?src_type=internal&version=1&" +
            if (target.group) "card_type=troopmemberfromhb&uin=$uin&troopuin=" + target.peer else "source=sharecard&uin=$uin")
    }
    private fun row(panel: LinearLayout, title: String, detail: String = "", run: () -> Unit) {
        page.item(panel,title,detail) { safe(run) }
    }
    fun open() {
        val sent = if (target.timestamp > 0) DateFormat.getDateTimeInstance().format(Date(target.timestamp)) else ""
        page.heading(if (target.avatar) "头像菜单" else "消息工具",
            listOf(if (target.known) who else "",destination,sent).filter(String::isNotBlank).joinToString("  ·  "))
        if (target.avatar) avatar() else {
            for ((title,actions) in MessageAction.entries.groupBy { it.section }) {
                page.section(title)
                val block = page.panel()
                for (item in actions) row(block,item.label) { action(item) }
            }
        }
        if (target.text.isNotBlank() || target.card.isNotBlank()) {
            page.section("快捷复制")
            val block = page.panel()
            if (target.text.isNotBlank()) row(block,"复制文字") { copy(target.text) }
            if (target.card.isNotBlank()) row(block,"复制卡片内容") { copy(target.card) }
        }
        if (target.avatar && target.known) {
            for ((category,items) in scripts.avatarItems().groupBy { it["category"].toString() }) {
                page.section(category)
                val block = page.panel()
                for (item in items) {
                    val callback = scripts.avatarCallback(item.getValue("key").toString(),target)
                    val color = item.getValue("color").toString()
                    val end = page.item(block,item.getValue("name").toString()) { safe { callback(a) } }
                    if (color.isNotBlank()) end.setTextColor(android.graphics.Color.parseColor(color))
                }
            }
        }
        window = page.dialog()
        if (target.avatar && target.known) {
            scripts.avatarDialog(true,target)
            window.setOnDismissListener { scripts.avatarDialog(false,target) }
        }
    }
    private fun action(item: MessageAction) {
        val sender = target.sender
        when (item) {
            MessageAction.EDIT -> {
                require(target.text.isNotEmpty()) { "请选择文字消息" }
                form(item.label,"文字",target.draft(),"仅修改当前进程的本机显示。清空保存恢复原文。","保存本地显示",true) {
                    notice(target.edit(it))
                }
            }
            MessageAction.REACT -> {
                require(target.group && !target.tim) { "仅适用于 QQ 群消息" }
                form(item.label,"回应数量","1","向选中的群消息添加 1～20 个随机表情。","确认回应") {
                    val count = it.trim().toIntOrNull()
                    require(count != null && count in 1..20) { "数量需为 1～20" }
                    submit("已完成 $count 个回应") { target.react(count) }
                }
            }
            MessageAction.ONLINE -> openHost("mqqapi://openhalfscreenweb/?height=1080&url=https://lzlnb.cn/sp.html")
            MessageAction.AUDIO -> ask(item.label,"从已缓存的视频提取音轨并作为语音发送到$destination。","提取并发送") {
                submit("已提交语音") { target.audio() }
            }
            MessageAction.VIDEO -> { require(target.known); openHost("mqqapi://qcircle/openmainpage?uin=$sender") }
            MessageAction.CAPTION -> form(item.label,"图片描述",target.caption,"保存后启用自定义图片摘要，影响以后发送的图片。","保存并启用") {
                target.updateCaption(it); notice("已保存图片摘要")
            }
            MessageAction.LINK -> copy(target.pictureLink())
            MessageAction.DRESS -> { require(target.known); web("https://zb.vip.qq.com/v2/pages/aioDressPage?fromPage=1&targetUin=$sender") }
            MessageAction.PIXELS -> work(target::originalPicture) { image(it) }
            MessageAction.UPLOAD, MessageAction.CLONE -> {
                val clone = item == MessageAction.CLONE
                if (clone) require(target.known) { "没有有效的发送者" }
                ask(item.label,(if (clone) "用 $who 的头像" else "用选中的原图") + "替换当前账号头像。","确认替换") {
                    submit("已向宿主提交头像更新") {
                        val image = if (clone) downloadPortrait(sender) else target.originalPicture()
                        try { target.host.avatar(image.path) } finally { if (clone) image.delete() }
                    }
                }
            }
            MessageAction.CARD -> {
                require(target.card.isNotBlank()) { "请选择卡片消息" }
                form(item.label,"卡片 JSON",target.card,"编辑后可发送到$destination。","检查并发送",true) { json ->
                    org.json.JSONObject(json)
                    ask("发送卡片？","将发送到$destination。","确认发送") { submit { target.sendCard(json) } }
                }
            }
            MessageAction.RAW -> work(target::originalText) { document(item.label,it) }
            MessageAction.VOICE -> {
                require(target.group) { "仅支持群聊语音" }
                ask(item.label,"以声聊样式发送到$destination。","确认发送") { submit { target.voice() } }
            }
            MessageAction.FORWARD -> ForwardPage(a,target,workers).open()
        }
    }

    private fun avatar() {
        val info = page.panel()
        row(info,"原始消息") { action(MessageAction.RAW) }
        if (target.card.isNotBlank()) row(info,"卡片代码") { action(MessageAction.CARD) }
        if (!target.known) return
        val sender = target.sender
        row(info,"复制 QQ 号") { copy(sender) }
        row(info,"复制昵称") { copy(target.name) }
        row(info,"查看资料") { profile(sender) }
        row(info,"互动记录") { web("https://ti.qq.com/friends/recall?uin=$sender") }
        page.section("常用操作")
        val tools = page.panel()
        fun repeat(label: String, job: () -> Unit) {
            val value = page.item(tools,label,"长按设置次数") {
                safe { ask(label,"对 $who 的这条消息执行一次$label。") { submit { job() } } }
            }
            (value.parent as android.view.View).setOnLongClickListener {
                safe { form("连续$label","次数","1","在$destination 执行，最多 20 次。","开始$label") {
                    val count = it.trim().toIntOrNull()
                    require(count != null && count in 1..20) { "次数需为 1～20" }
                    submit { kotlin.repeat(count) { n -> target.checkCurrent(); job(); if (n+1 < count) Thread.sleep(400) } }
                } }
                true
            }
        }
        repeat("复读") { target.repeatMessage() }
        repeat("拍拍") { target.poke() }
        row(tools,"点赞") { ask("资料点赞","向 $who 提交 20 次点赞。") { submit { target.host.zan(sender,20) } } }
        if (target.group) {
            if (sender != target.account) row(tools,"私聊") { openHost("mqqapi://im/chat?src_type=web&uin=$sender&chat_type=c2c") }
            row(tools,"艾特") { form("艾特","附加文字","","向$destination 发送并提及 $who。","发送艾特",true) {
                require(it.length <= 10000); submit { target.mention(it) }
            } }
            if (target.mentions.isNotEmpty()) row(tools,"艾特对象") {
                val list = NativePage(a)
                list.heading("艾特对象","点击查看群成员资料")
                val block = list.panel()
                target.mentions.forEach { (uid,name) -> row(block,name) {
                    if (uid.startsWith("u_")) work({ target.host.convertId(uid) },::profile) else profile(uid)
                } }
                list.dialog()
            }
            row(tools,"AI 声聊") { target.ai() }
        }
        if (target.supportsCompose) row(tools,"切换图文","选图后先插入输入框，编辑文字后再发送") {
            notice(if (target.toggleCompose()) "图文已开启" else "图文已关闭")
        }
        row(tools,"删除消息","仅删除本机记录") {
            ask("删除消息？","对方仍然可见。","确认删除") { submit { target.delete() } }
        }
        for ((section,actions) in target.rights().groupBy {
            when (it) {
                GroupAction.PROMOTE,GroupAction.DEMOTE,GroupAction.TITLE -> "群主功能"
                GroupAction.RECALL -> "消息操作"
                else -> "群管理"
            }
        }) {
            page.section(section)
            val panel = page.panel()
            for (item in actions) row(panel,item.label) { manage(item) }
        }
    }
    private fun manage(action: GroupAction) {
        val detail = "$destination  ·  $who"
        fun perform(value: String = "") = work({ target.manage(action,value) },::notice)
        when (action) {
            GroupAction.MUTE -> form("禁言","时长（秒）","600","$detail，最长 30 天。","确认禁言") { perform(it.trim()) }
            GroupAction.KICK -> {
                val dialog = NativePage(a)
                dialog.heading("踢出成员",detail)
                var reject = false
                dialog.toggle(dialog.panel(),"拒绝再次加入","",false) { reject = it }
                lateinit var alert: Dialog
                dialog.action("确认踢出",true) { alert.dismiss(); perform(if (reject) "reject" else "") }
                alert = dialog.dialog()
            }
            GroupAction.RENAME -> form(action.label,"群名片",target.name,detail,"保存群名片") { perform(it) }
            GroupAction.TITLE -> form("设置头衔","头衔","","$detail，最多 18 字。","保存头衔") { perform(it) }
            GroupAction.MUTE_ALL,GroupAction.UNMUTE_ALL -> ask(action.label,"将影响$destination 的全部成员。") { perform() }
            else -> ask(action.label,detail) { perform() }
        }
    }

    private fun downloadPortrait(sender: String): File {
        val output = File.createTempFile("portrait-", ".jpg", a.cacheDir)
        val connection = URL("https://q1.qlogo.cn/g?b=qq&nk=$sender&s=640").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            check(connection.responseCode == 200 && connection.contentType?.startsWith("image/") == true) { "头像暂不可用" }
            connection.inputStream.use { input -> output.outputStream().use { out ->
                val bytes = ByteArray(16384)
                while (true) {
                    target.checkCurrent()
                    val n = input.read(bytes)
                    if (n < 0) break
                    require(out.channel.size()+n <= 8*1024*1024) { "头像文件过大" }
                    out.write(bytes,0,n)
                }
            } }
            return output
        } catch (error: Throwable) { output.delete(); throw error }
        finally { connection.disconnect() }
    }
    private fun image(source: File) {
        val view = NativePage(a)
        view.heading("图片加解","请使用原图和相同的数字密钥。保存为 PNG 可以保留像素。")
        val preview = android.widget.ImageView(a).apply { adjustViewBounds = true; maxHeight = view.dp(220) }
        ModuleUi.add(view.content,preview,12)
        val key = view.input("数字密钥","114514")
        var current = source
        var pending = false
        lateinit var dialog: Dialog
        fun refresh() {
            val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(current.path,options)
            while (maxOf(options.outWidth,options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 720)
                options.inSampleSize = options.inSampleSize.coerceAtLeast(1)*2
            options.inJustDecodeBounds = false
            preview.setImageBitmap(android.graphics.BitmapFactory.decodeFile(current.path,options))
        }
        refresh()
        for (encrypt in listOf(true,false)) view.action(if (encrypt) "加密" else "解密",encrypt) {
            safe {
                val code = key.text.toString().toIntOrNull() ?: error("请输入整数密钥")
                val input = current
                runJob({
                    val output = File.createTempFile("litebox-", ".png",a.cacheDir)
                    try { ImageCipher.transform(input.path,output.path,code,encrypt); output }
                    catch (e: Throwable) { output.delete(); throw e }
                },{ it.delete() }) { file ->
                    if (!dialog.isShowing) file.delete() else {
                        if (current != source) current.delete()
                        current = file
                        refresh()
                    }
                }
            }
        }
        view.action("保存 PNG") {
            safe {
                require(current != source) { "请先加密或解密图片" }
                view.document(true,"LiteBox.png") { uri ->
                    val image = current
                    submit("已保存 PNG") {
                        checkNotNull(a.contentResolver.openOutputStream(uri,"wt")).use { out -> image.inputStream().use { it.copyTo(out) } }
                    }
                }
            }
        }
        view.action("发送到原聊天") {
            ask("发送到$destination？","将发送当前预览图片。","确认发送") {
                val image = current
                if (busy) return@ask notice("正在处理，请稍候")
                pending = true
                work({ try { target.sendPicture(image) } finally {
                    a.runOnUiThread { pending = false; if (!dialog.isShowing && image != source) image.delete() }
                } }) { notice("已发送") }
                if (!busy) pending = false
            }
        }
        dialog = view.dialog()
        dialog.setOnDismissListener { if (current != source && !pending) current.delete() }
    }
}
