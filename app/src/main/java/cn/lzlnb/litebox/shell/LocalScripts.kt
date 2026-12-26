package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.api.ShellRuntime
import cn.lzlnb.litebox.engine.HostServices
import cn.lzlnb.litebox.engine.LocalSettings
import cn.lzlnb.litebox.engine.ScriptEvents
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class LocalScripts(
    val app: Application, val settings: LocalSettings, val shell: ShellRuntime? = null
) : ScriptEvents, Application.ActivityLifecycleCallbacks {
    val library = ScriptLibrary(app)
    private val loaded = ConcurrentHashMap<String, ScriptSession>()
    private val errors = ConcurrentHashMap<String, String>()
    val adapters = ConcurrentHashMap<String, Boolean>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,ArrayBlockingQueue(256),
        { action -> Thread(action, "LiteBox-Scripts").apply { isDaemon = true } })
    private var activity = WeakReference<Activity>(null)
    @Volatile private var activeChat: Pair<String,Any>? = null
    @Volatile private var current = ""
    @Volatile private var generation = 0L
    private val sendingNow = ThreadLocal<Boolean>()
    val timers by lazy { ScheduledTasks(this) }

    fun start() {
        app.registerActivityLifecycleCallbacks(this)
        shell?.let { LocalDocuments.bind(it.hooks()) }
        timers.start()
    }
    fun account(): String = shell?.currentAccount().orEmpty()
    fun available() = settings.master && shell?.sessionActive() != false
    fun valid(qq: String) = available() && account() == qq && (qq.isNotBlank() || shell == null)
    fun foreground(): Activity? = activity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
    fun contact(qq: String): Any? = activeChat?.takeIf { it.first == qq && valid(qq) }?.second
    fun names() = library.names()
    fun read(name: String) = library.read(name)
    fun running(name: String) = loaded[name]?.account == account()
    fun reason(name: String) = errors[name].orEmpty()
    private fun autoKey(qq: String, name: String) = "$qq/$name"
    fun auto(name: String) = library.startup.contains(autoKey(account(), name))

    fun setAuto(qq: String, name: String, enable: Boolean) {
        require(qq.isNotBlank() && account() == qq) { "请重新确认当前账号" }
        val key = autoKey(qq,name)
        val revision = if (enable) library.revision(name) else null
        library.startup.edit().putString(key,revision).apply()
    }

    @Synchronized fun reconcile() {
        val next = if (available()) account() else ""
        if (next == current) return
        generation++
        current = next
        activeChat = null
        val expected = generation
        val previous = loaded.values.toList()
        loaded.clear()
        submit {
            previous.forEach { it.close(false) }
            if (next.isBlank() || expected != generation) return@submit
            for (name in names()) {
                if (!valid(next) || expected != generation) break
                val revision = library.startup.getString(autoKey(next, name), null) ?: continue
                runCatching { loadNow(name, next, revision) }.onFailure { failure(name, it) }
            }
        }
    }

    fun save(name: String, source: String) {
        require(!loaded.containsKey(name)) { "请先停止正在运行的脚本" }
        library.save(name, source)
        errors.remove(name)
    }
    fun remove(name: String) {
        require(!loaded.containsKey(name)) { "请先停止正在运行的脚本" }
        library.delete(name)
        errors.remove(name)
    }

    fun failure(name: String, error: Throwable) {
        val line = (error as? bsh.EvalError)?.errorLineNumber ?: -1
        val detail = if (line > 0) "第 " + line + " 行 · " else ""
        val message = detail + error.javaClass.simpleName
        errors[name] = message
        runCatching { library.writeLog(name, message) }
    }
    private fun submit(block: () -> Unit): Boolean = try {
        worker.execute { runCatching(block) }
        true
    } catch (_: java.util.concurrent.RejectedExecutionException) { false }

    fun request(a: Activity, name: String, done: (String) -> Unit, action: () -> String) {
        val qq = account()
        if (!submit {
            val message = runCatching {
                check(qq == account()) { "账号已切换" }
                action()
            }.getOrElse {
                if (name.isNotEmpty() && name in names()) failure(name,it)
                if (it is IllegalArgumentException || it is IllegalStateException) it.message?.take(100) ?: "操作失败"
                else "操作失败（" + it.javaClass.simpleName + "）"
            }
            main.post { if (!a.isDestroyed && !a.isFinishing) done(message) }
        }) done("脚本队列繁忙")
    }

    private fun create(name: String, qq: String, owner: Activity?, directory: File, extra: () -> Unit): ScriptSession {
        val expected = generation
        return ScriptSession(this,name,qq,owner,directory) {
            check(expected == generation && valid(qq)) { "账号或模块状态已改变" }
            extra()
        }
    }
    fun execute(activity: Activity, source: String, name: String = "临时脚本", done: (String) -> Unit) {
        val qq = account()
        request(activity,name,done) {
            check(valid(qq)) { "请先登录并开启模块" }
            val folder = library.folder(name)
            val script = create(name,qq,activity,folder) {}
            try { script.start(source); errors.remove(name); "已运行" }
            finally { script.close(false) }
        }
    }
    fun runScheduled(qq: String, name: String, revision: String, guard: () -> Unit) {
        worker.submit {
            guard()
            require(revision.isNotEmpty() && library.revision(name) == revision) { "脚本已修改，请重新保存任务" }
            val session = create(name,qq,null,library.prepare(name),guard)
            try { session.start(read(name)); guard() }
            catch (error: Throwable) { failure(name,error); throw error }
            finally { session.close(false) }
        }.get()
    }

    fun loadNow(name: String, qq: String, revision: String) {
        check(valid(qq))
        check(revision == library.revision(name)) { "脚本已修改，请重新确认" }
        stop(name)
        val session = create(name,qq,null,library.prepare(name)) {}
        try {
            session.start(read(name))
            synchronized(this) {
                check(valid(qq) && current == qq)
                loaded[name] = session
            }
            errors.remove(name)
        } catch (error: Throwable) {
            session.close(false)
            throw error
        }
    }

    fun stop(name: String) {
        loaded.remove(name)?.let { it.close(valid(it.account)) }
    }

    override fun adapter(id: String, ready: Boolean) { adapters[id] = ready }
    override fun listening() = loaded.isNotEmpty() && available()
    private fun broadcast(qq: String, name: String, vararg args: Any?) {
        if (!listening() || !valid(qq)) return
        val targets = loaded.values.toList()
        submit {
            for (session in targets) {
                if (session.account != qq || !valid(qq) || loaded[session.id] !== session) continue
                runCatching { session.invoke(name, *args) }.onFailure { failure(session.id,it) }
            }
        }
    }
    override fun receive(account: String, record: Any) = broadcast(account,"onMsg",record)
    override fun sending(account: String, contact: Any, elements: Any): Boolean {
        if (sendingNow.get() == true || !valid(account)) return false
        sendingNow.set(true)
        try {
            var consumed = false
            for (script in loaded.values) if (script.account == account) {
                runCatching { if (script.sending(contact,elements)) consumed = true }
                    .onFailure { failure(script.id,it) }
            }
            return consumed && valid(account)
        } finally { sendingNow.remove() }
    }
    override fun contactChanged(account: String, type: Int, peer: String, guild: String?) {
        activeChat = null
        val runtime = shell ?: return
        if (peer.isNotBlank() && peer != "0" && type > 0 && valid(account)) {
            runCatching { activeChat = account to HostServices(runtime) { check(valid(account)) }.contact(type,peer,guild) }
        }
    }
    override fun chatChanged(account: String, entered: Boolean, peer: String, name: String, type: Int) {
        if (!entered) activeChat = null
        else if (peer.isNotBlank() && peer != "0" && type > 0) contactChanged(account,type,peer,null)
        broadcast(account,"onChatChanged",entered,peer,name,type)
    }
    private fun has(kind: String) = listening() && loaded.values.any { it.items(kind).isNotEmpty() && valid(it.account) }
    fun avatarItems(): List<Map<String,Any>> =
        loaded.values.filter { valid(it.account) }.sortedBy { it.id }.flatMap { it.avatarRows() }
    fun avatarDialog(open: Boolean, target: cn.lzlnb.litebox.engine.MessageTarget) {
        if (target.valid()) broadcast(target.account,"onAvatarDialog",open,target.record,
            if (open) avatarItems() else null,target.sender,if (target.group) target.peer else "",target.type)
    }
    fun avatarCallback(key: String, target: cn.lzlnb.litebox.engine.MessageTarget): (Activity) -> Unit {
        val script = loaded.values.single { key.startsWith("script:" + it.id + ":avatar:") }
        val item = key.removePrefix("script:" + script.id + ":")
        return { owner ->
            request(owner,script.id,{ if (it.isNotBlank()) ModuleUi.notice(owner,it,1) }) {
                target.checkCurrent()
                check(script.account == target.account && loaded[script.id] === script) { "脚本已停止或重新加载" }
                script.clickAvatar(item,target.record,target.sender,if (target.group) target.peer else "",target.type)
                ""
            }
        }
    }
    override fun currentChat() = contact(account())
    override fun hasMessageMenu() = has("message")
    override fun hasChatMenu() = has("chat") && activeChat != null
    override fun openMenu(record: Any?) {
        val owner = foreground() ?: return
        val qq = account()
        val peer = contact(qq)
        val kind = if (record == null) "chat" else "message"
        main.post {
            if (foreground() !== owner || !valid(qq)) return@post
            val page = NativePage(owner)
            page.heading("脚本菜单", if (record == null) "当前会话" else "选中的消息")
            lateinit var dialog: Dialog
            for (session in loaded.values.sortedBy { it.id }) {
                val items = session.items(kind)
                if (items.isEmpty() || session.account != qq) continue
                page.section(session.id)
                val panel = page.panel()
                for (key in items) page.item(panel,key.substringAfter(':')) {
                    request(owner,session.id,{ if(it.isNotEmpty()) ModuleUi.notice(owner,it,1) }) {
                        check(loaded[session.id] === session && valid(qq) && contact(qq) === peer) { "会话已变化" }
                        session.click(key,record,dialog,peer)
                        ""
                    }
                }
            }
            dialog = page.dialog()
            if (record == null) broadcast(qq,"onMenuOpen",dialog)
        }
    }
    override fun onActivityResumed(a: Activity) { activity = WeakReference(a); timers.refresh() }
    override fun onActivityPaused(a: Activity) { if (activity.get() === a) activity.clear() }
    override fun onActivityDestroyed(a: Activity) { LocalDocuments.cancel(a) }
    override fun onActivityCreated(a: Activity, state: Bundle?) {}
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, state: Bundle) {}
}
