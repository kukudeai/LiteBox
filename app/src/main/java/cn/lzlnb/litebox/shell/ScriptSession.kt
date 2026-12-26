package cn.lzlnb.litebox.shell

import android.app.Activity
import android.os.Handler
import android.os.Looper
import bsh.Interpreter
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.engine.HostServices
import cn.lzlnb.litebox.engine.ScriptMessage
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class ScriptSession(
    val manager: LocalScripts, val id: String, val account: String, owner: Activity?,
    private val directory: File, private val guard: () -> Unit
) {
    private val library = manager.library
    private val activity = WeakReference(owner)
    private val interpreter = Interpreter()
    private val main = Handler(Looper.getMainLooper())
    private val lock = ReentrantLock()
    private val menus = linkedMapOf<String, String>()
    private val categories = linkedMapOf<String,String>()
    private val colors = linkedMapOf<String,String>()
    private val host by lazy { HostServices(checkNotNull(manager.shell), ::checkActive) }
    @Volatile private var closed = false
    private var depth = 0
    private fun checkActive() {
        check(!closed) { "脚本已停止" }
        guard()
    }

    fun start(source: String) = lock.withLock {
        checkActive()
        val context = manager.app
        interpreter.setCallbackErrorHandler { failure -> manager.failure(id, failure) }
        interpreter.set("scriptId", id)
        interpreter.set("myUin", account)
        interpreter.set("scriptUtils", this)
        interpreter.set("sendInstance", this)
        interpreter.set("qunInstance", this)
        interpreter.set("context", context)
        interpreter.set("activity", activity.get())
        interpreter.set("loader", context.classLoader)
        interpreter.set("hookEnv", ScriptEnvironment(context, context.classLoader, library.root.path, context.packageName))
        interpreter.evalSource(ScriptBootstrap.source, interpreter.nameSpace, "LiteBox")
        interpreter.evalSource(source, interpreter.nameSpace, "main.java")
        checkActive()
    }

    fun invoke(name: String, vararg args: Any?): Any? = lock.withLock {
        checkActive()
        if (!interpreter.nameSpace.hasDeclaredMethod(name, args.size)) return null
        if (name != "onMsg") return interpreter.invokeMethodIfExists(name, *args)
        val message = ScriptMessage(args[0]!!, manager.shell!!.hooks(), host)
        val existed = interpreter.nameSpace.hasDeclaredVariable("msg")
        val previous = if (existed) interpreter.get("msg") else null
        interpreter.set("msg", message)
        try { interpreter.invokeMethodIfExists(name, message) }
        finally { if (existed) interpreter.set("msg", previous) else interpreter.unset("msg") }
    }

    // A send callback must never wait behind an interpreter that is awaiting a host result.
    fun sending(contact: Any, elements: Any): Boolean {
        if (lock.isHeldByCurrentThread || !lock.tryLock()) return false
        return try { invoke("onSendMsg",contact,elements) == true } finally { lock.unlock() }
    }

    fun close(notify: Boolean) = lock.withLock {
        try { if (notify && !closed) invoke("onUnload") }
        finally { closed = true; clearItems() }
    }

    fun getAppPath() = library.root.path + "/"
    fun getScriptPath() = directory.path + "/"
    fun getQQPath() = manager.app.getExternalFilesDir(null)?.path.orEmpty()
    fun getPackageName() = manager.app.packageName
    fun isTim() = getPackageName() == "com.tencent.tim"
    fun getCurrentTimestamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(Date())
    fun getCurrentTimeMillis() = System.currentTimeMillis()
    fun sleep(millis: Long) { checkActive(); check(!isMainThread()); Thread.sleep(millis); checkActive() }
    fun format(pattern: String, vararg args: Any?) = String.format(pattern,*args)
    fun isMainThread() = Looper.myLooper() == Looper.getMainLooper()
    fun getThreadActivity(): Activity? = manager.foreground() ?: activity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
    fun showToast(message: Any?) = showToast(message, 0)
    fun showToast(message: Any?, duration: Int) {
        checkActive()
        val owner = getThreadActivity() ?: return
        main.post { if (!owner.isFinishing && !owner.isDestroyed) ModuleUi.notice(owner, message.toString().take(320), duration) }
    }
    private fun <T> ui(block: () -> T): T {
        checkActive()
        if (isMainThread()) return block()
        val task = FutureTask<T> { checkActive(); block() }
        check(main.post(task))
        try { return task.get(8,TimeUnit.SECONDS) }
        finally { main.removeCallbacks(task); task.cancel(false) }
    }
    fun runOnMainThread(code: Runnable): Boolean = ui { code.run(); true }
    fun runOnMainThread(code: String): Any? = ui { interpreter.evalSource(code, interpreter.nameSpace, "main thread") }

    private fun file(path: String): File {
        checkActive()
        val f = (if (File(path).isAbsolute) File(path) else File(directory, path)).canonicalFile
        require(f.toPath().startsWith(directory.canonicalFile.toPath()) && f != directory) { "只能访问当前脚本目录" }
        return f
    }
    fun readFile(path: String): String = file(path).also { require(it.length() <= 8*1024*1024) }.readText()
    fun fileExists(path: String) = file(path).exists()
    private fun writable(path: String) = file(path).also {
        require(it.name !in setOf("main.java","info.prop") && it.extension !in setOf("java","bsh"))
    }
    fun writeFile(path: String, value: String) { atomicWrite(writable(path), value) }
    fun deleteFile(path: String) = writable(path).let { it.isFile && it.delete() }
    fun copyFile(from: String, to: String) = file(from).copyTo(writable(to), overwrite = true).isFile
    fun loadScript(path: String): Any? {
        require(depth < 12)
        val script = file(path)
        require(script.extension in setOf("java","bsh") && script.length() <= 1024*1024)
        depth++
        return try { interpreter.evalSource(script.readText(), interpreter.nameSpace, script.name) }
        finally { depth-- }
    }
    fun writeLog(message: String) { checkActive(); library.writeLog(id,message) }
    fun debug(message: String) = writeLog(message)
    fun info(message: String) = writeLog(message)
    fun error(message: String) = writeLog(message)
    fun setData(key: String, value: Any?) { checkActive(); library.data(id,account,key,true,value) }
    fun getData(key: String): Any? { checkActive(); return library.data(id,account,key,false) }
    fun getString(key: String, defaultValue: String) = getData(key)?.toString() ?: defaultValue
    fun getInt(key: String, defaultValue: Int) = getData(key)?.toString()?.toIntOrNull() ?: defaultValue

    @Synchronized private fun menu(kind: String, title: String, function: String): String {
        checkActive()
        require(title.isNotBlank() && function.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*")))
        val key = "$kind:$title"
        menus[key] = function
        return key
    }
    fun addItem(title: String, function: String) = menu("chat",title,function)
    fun addMessageMenuItem(title: String, function: String) = menu("message",title,function)
    @Synchronized fun removeItem(title: String) = menus.remove("chat:$title") != null
    @Synchronized fun removeMessageMenuItem(title: String) = menus.remove("message:$title") != null
    @Synchronized fun clearItems() { menus.clear(); categories.clear(); colors.clear() }
    fun addAvatarItem(title: String, function: String) = addAvatarItem(title,function,"脚本功能")
    @Synchronized fun addAvatarItem(title: String, function: String, category: String): String {
        val key = menu("avatar",title,function)
        categories[key] = category.ifBlank { "脚本功能" }
        return key
    }
    @Synchronized fun removeAvatarItem(title: String): Boolean {
        val key = "avatar:$title"
        categories.remove(key)
        colors.remove(key)
        return menus.remove(key) != null
    }
    @Synchronized fun setAvatarItemColor(key: String, color: String) {
        checkActive()
        val resolved = key.removePrefix("script:$id:").let { if (it.startsWith("avatar:")) it else "avatar:$it" }
        if (resolved !in menus) return
        if (color.isEmpty()) colors.remove(resolved) else {
            android.graphics.Color.parseColor(color)
            colors[resolved] = color
        }
    }
    fun setAvatarItemColors(values: Map<String,String>) = values.forEach { (k,v) -> setAvatarItemColor(k,v) }
    fun getAvatarItems(): List<Map<String,Any>> { checkActive(); return manager.avatarItems() }
    @Synchronized fun avatarRows(): List<Map<String,Any>> = items("avatar").map { key ->
        mapOf("key" to "script:$id:$key", "name" to key.substringAfter(':'), "category" to categories.getValue(key),
            "color" to colors[key].orEmpty(), "visible" to true, "available" to true)
    }
    fun clickAvatar(key: String, record: Any, sender: String, group: String, type: Int) = lock.withLock {
        val callback = synchronized(this) { menus[key] } ?: throw IllegalStateException("菜单已移除")
        invoke(callback,record,sender,group,type)
    }
    fun clearAllItems() = clearItems()
    @Synchronized fun getItemFunction(title: String) = menus["chat:$title"]
    @Synchronized fun items(kind: String) = menus.keys.filter { it.startsWith("$kind:") }
    fun click(key: String, record: Any?, dialog: Any, current: Any?) = lock.withLock {
        val callback = synchronized(this) { menus[key] } ?: throw IllegalStateException("菜单已移除")
        if (record != null) return invoke(callback, record)
        val contact = checkNotNull(current)
        val h = manager.shell!!.hooks()
        val type = (h.get(contact,"chatType") as Number).toInt()
        val peer = h.get(contact,"peerUid").toString()
        val group = if (type == 2) peer else ""
        val uin = if (type == 2) "" else if (peer.startsWith("u_")) host.convertId(peer) else peer
        if (interpreter.nameSpace.hasDeclaredMethod(callback,4)) invoke(callback, group, uin, type, dialog)
        else invoke(callback, group, uin, type)
    }

    fun getCurrentContact(): Any { checkActive(); return checkNotNull(manager.contact(account)) { "请进入聊天后重试" } }
    fun getEditText() = ui { host.edit() }
    fun getContact(type: Int, peer: String, guild: String?) = host.contact(type,peer,guild)
    fun sendMsg(contact: Any, text: String): Boolean {
        checkActive()
        return if (isMainThread()) host.send(contact,text) else host.sendAwait(contact,text)
    }
    fun sendReplyMsg(contact: Any, id: Long, text: String) = host.reply(contact,id,text)
    fun Card(contact: Any, text: String) = host.card(contact,text)
    fun send_Video(contact: Any, path: String) = host.video(contact,file(path).path)
    fun recallMessage(contact: Any, ids: Any): Boolean {
        val list = ArrayList<Long>()
        when (ids) {
            is Number -> list.add(ids.toLong())
            is List<*> -> ids.forEach { require(it is Number); list.add(it.toLong()) }
            else -> throw IllegalArgumentException("消息 ID 应为数字或列表")
        }
        return host.recall(contact,list)
    }
    fun getPicUrl(pic: Any) = host.pictureUrl(pic)
    fun cvUinUid(id: String) = host.convertId(id)
    fun getFriendList() = host.friends()
    fun getGroupList() = host.groups()
    fun getTroopMemberList(group: String, fromServer: Boolean) = host.members(group,fromServer)
    fun muteGroupMember(group: String, uin: String, duration: Long) = host.mute(group,uin,duration)
    fun muteGroupAll(group: String, mute: Boolean) = host.muteAll(group,mute)
    fun isGroupOwner(group: String, uin: String) = host.groupRole(group,uin,true)
    fun isGroupManager(group: String, uin: String) = host.groupRole(group,uin,false)
    fun isGroupAdmin(group: String, uin: String) = isGroupManager(group,uin) && !isGroupOwner(group,uin)
    fun sendZan(uin: String, count: Int) = host.zan(uin,count)
    fun replyWithEmoji(message: Any, id: Int, type: Int) = host.emoji(if (message is ScriptMessage) message.msg else message,id,type)
}
