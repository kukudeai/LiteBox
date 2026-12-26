package cn.lzlnb.litebox.engine

import android.app.Activity
import android.content.Intent
import android.view.View
import cn.lzlnb.litebox.api.ShellRuntime
import java.util.WeakHashMap

interface ScriptEvents {
    fun listening(): Boolean
    fun receive(account: String, record: Any)
    fun sending(account: String, contact: Any, elements: Any): Boolean
    fun chatChanged(account: String, entered: Boolean, peer: String, name: String, type: Int)
    fun contactChanged(account: String, type: Int, peer: String, guild: String?)
    fun currentChat(): Any? = null
    fun hasMessageMenu(): Boolean
    fun hasChatMenu(): Boolean
    fun openMenu(record: Any?)
    fun adapter(id: String, ready: Boolean)
}

internal class ScriptBindings(private val engine: BusinessEngine) {
    private val h = engine.utils
    private val shell = engine.shell
    private val events get() = engine.scriptEvents
    private fun bind(id: String, block: () -> Unit) {
        h.begin()
        try {
            block()
            h.commit()
            events?.adapter(id, true)
        } catch (error: Throwable) {
            h.rollback()
            events?.adapter(id, false)
            engine.diagnostic("scripts.$id", "宿主入口不可用", error)
        }
    }

    fun install() {
        val seen = object : LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 2048
        }
        val receive = ShellRuntime.HookCallback { call ->
            val sink = events ?: return@HookCallback
            if (call.error() != null || !sink.listening()) return@HookCallback
            val account = shell.currentAccount()
            if (account.isEmpty()) return@HookCallback
            val input = call.arguments().firstOrNull() ?: return@HookCallback
            val records = if (input is List<*>) input else listOf(input)
            for (record in records) if (record != null) runCatching {
                val key = listOf(account, h.get(record, "chatType"), h.get(record, "peerUid"),
                    h.get(record, "msgId"), h.get(record, "msgSeq")).joinToString(":")
                if (synchronized(seen) { seen.put(key, true) == null }) sink.receive(account, record)
            }
        }
        bind("消息列表") {
            val type = h.type("com.tencent.qqnt.msg.api.impl.MsgUtilApiImpl")
            h.hook(h.method(type,"transformMrListToMsgItemList",ArrayList::class.java,ArrayList::class.java),null,receive)
        }
        bind("消息转换") {
            val method = h.unique(h.findSignature("com.tencent.qqnt.msg",ArrayList::class.java,ArrayList::class.java).filter {
                h.modifiers(it) and 8 != 0 && h.owner(it).name.substringBeforeLast('.') == "com.tencent.qqnt.msg"
            })
            h.hook(method, null, receive)
        }
        bind("单条消息") {
            val record = h.type("com.tencent.qqnt.kernel.nativeinterface.MsgRecord")
            val method = h.unique(h.named(h.type("com.tencent.qqnt.msg.api.impl.MsgUtilApiImpl"),"transformToIMsgRecord").filter {
                h.parameters(it).contentEquals(arrayOf(record)) && h.returns(it) != Void.TYPE
            })
            h.hook(method, null, receive)
            val core = runCatching {
                h.unique(h.findSignature("com.tencent.qqnt.msg",h.returns(method),record).filter {
                    h.owner(it).name.substringBeforeLast('.') == "com.tencent.qqnt.msg" && h.modifiers(it) and (8 or 1024) == 0
                })
            }.getOrNull()
            if (core != null && core != method) h.hook(core, null, receive)
        }
        bind("发送事件") {
            val service = h.type("com.tencent.qqnt.kernel.api.impl.MsgService")
            val send = h.unique(h.named(service, "sendMsg").filter {
                val p = h.parameters(it)
                p.size >= 3 && p[0] == Long::class.javaPrimitiveType && List::class.java.isAssignableFrom(p[2])
            })
            h.hook(send, { call ->
                val listener = events ?: return@hook
                if (listener.listening() && listener.sending(shell.currentAccount(),
                        call.arguments()[1] ?: return@hook, call.arguments()[2] ?: return@hook)) call.result(null)
            }, null)
        }
        for ((owner, name, entered) in listOf(
            Triple("SplashActivity","openAIO",true), Triple("SplashActivity","openMainFragment",false),
            Triple("ChatActivity","doOnCreate",true), Triple("ChatActivity","doOnBackPressed",false)
        )) bind(name) {
            val method = h.unique(h.named(h.type("com.tencent.mobileqq.activity.$owner"), name))
            h.hook(method, null, { call ->
                if (call.error() != null) return@hook
                val intent = call.arguments().filterIsInstance<Intent>().firstOrNull()
                    ?: (call.receiver() as? Activity)?.intent ?: return@hook
                val peer = intent.getStringExtra("key_peerId") ?: intent.getLongExtra("key_peerUin",0).toString()
                events?.chatChanged(shell.currentAccount(), entered, peer, intent.getStringExtra("key_chat_name").orEmpty(),
                    intent.getIntExtra("key_chat_type",0))
            })
        }
        bind("会话对象") {
            val type = h.type("com.tencent.aio.data.AIOContact")
            val ctor = h.constructor(type, Int::class.javaPrimitiveType, String::class.java, String::class.java, String::class.java)
            h.hook(ctor,null,{ call ->
                if (call.error() == null) {
                    val args = call.arguments()
                    events?.contactChanged(shell.currentAccount(), args[0] as Int, args[1] as? String ?: return@hook, args[2] as? String)
                }
            })
        }
        bind("聊天标题") {
            val type = h.type(HostUiMethods.titleClass(shell.hostPackage()))
            val clicks = WeakHashMap<View,Long>()
            val method = h.method(type,"performClick",Boolean::class.javaPrimitiveType)
            h.hook(method, { call ->
                val title = call.receiver() as? View ?: return@hook
                if (!type.isInstance(title) || events?.hasChatMenu() != true) return@hook
                val previous = clicks.remove(title)
                if (previous != null) {
                    call.result(true)
                    events?.openMenu(null)
                } else {
                    // Preserve the regular title action when a second tap never arrives.
                    val token = android.os.SystemClock.elapsedRealtimeNanos()
                    clicks[title] = token
                    if (title.postDelayed({
                        if (clicks[title] == token) {
                            clicks.remove(title)
                            if (title.isAttachedToWindow && title.isShown)
                                runCatching { h.invokeOriginal(method,title,emptyArray()) }
                        }
                    }, 400)) call.result(true) else clicks.remove(title)
                }
            }, null)
        }
    }
}
