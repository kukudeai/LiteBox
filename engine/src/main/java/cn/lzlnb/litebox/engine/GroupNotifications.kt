package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.HookAccess
import org.json.JSONObject
import java.lang.reflect.Modifier

internal class GroupNotifications(private val engine: BusinessEngine) {
    companion object {
        const val ID = "security.blockNotification"
        private const val MODEL = "com.tencent.qqnt.kernel.nativeinterface."
    }

    fun install() {
        val hooks = engine.utils
        val runtime = hooks.type("mqq.app.AppRuntime")
        val recent = hooks.type(MODEL + "RecentContactInfo")
        val push = try {
            hooks.type(MODEL + "MsgNotifyItem")
        } catch (_: ClassNotFoundException) {
            null
        }
        val tracker = hooks.type("com.tencent.qqnt.notification.trace.INotifyTracker")
        val gates = hooks.findStrings(
            "com.tencent.mobileqq.app.notification",
            "Notifiable check, global dnd",
            "Notifiable check, newMsgNotification disable",
            "Notifiable check, is mute"
        ).filter { method ->
            val p = hooks.parameters(method)
            hooks.returns(method) == Boolean::class.javaPrimitiveType && !Modifier.isStatic(hooks.modifiers(method)) &&
                p.size == 4 && p[0] == runtime && p[2] == Boolean::class.javaPrimitiveType &&
                p[3].isInterface && p[3].isAssignableFrom(tracker)
        }
        val recentGate = hooks.unique(gates.filter { hooks.parameters(it)[1] == recent })
        val pushGate = push?.let { type -> hooks.unique(gates.filter { hooks.parameters(it)[1] == type }) }
        val filter = GroupNotificationFilter(hooks)
        hooks.requireFields(recent, "chatType", "peerUid", "peerUin", "msgSeq", "abstractContent", "listOfSpecificEventTypeInfosInMsgBox")
        hooks.requireFields(hooks.type(MODEL + "SpecificEventTypeInfoInMsgBox"), "eventTypeInMsgBox", "msgInfos")
        hooks.requireFields(hooks.type(MODEL + "MsgBoxNecessaryMsgInfo"), "msgSeq")
        hooks.requireFields(hooks.type(MODEL + "MsgRecord"), "chatType", "peerUid", "peerUin", "msgSeq", "msgType", "subMsgType", "atType")
        if (push != null) {
            hooks.requireFields(push, "msgInfo", "recallInfo")
            hooks.requireFields(hooks.fieldType(hooks.field(push, "msgInfo")), "chatType", "peerUid", "peerUin", "msgSeq")
            hooks.requireFields(hooks.fieldType(hooks.field(push, "recallInfo")), "isRecallNotify")
        }
        val snapshot = if (push == null) null else recentSnapshots(recent, filter)

        // QQ has already updated its notification counters and checked its own settings here.
        for (gate in listOfNotNull(recentGate, pushGate)) {
            engine.hook(ID, gate, after = true) { call ->
                if (call.error() != null || call.result() != true) return@hook
                val data = call.arguments()[1] ?: return@hook
                val config = engine.options[ID] ?: return@hook
                val account = engine.shell.currentAccount()
                val blocked = if (gate == recentGate) {
                    filter.blocksRecent(account, data, config)
                } else {
                    filter.blocksPush(account, data, config) {
                        // This getter only reads QQ's current in-memory snapshot, including at cold attach.
                        runCatching { snapshot?.invoke(call.arguments()[0]) }.getOrNull()
                    }
                }
                if (blocked && engine.shell.currentAccount() == account) call.result(false)
            }
        }
        // The host can convert the same batch more than once. The filter merges
        // flags by account, group and sequence, without retaining message objects.
        val mapper = hooks.method(hooks.type("com.tencent.qqnt.msg.api.impl.MsgUtilApiImpl"),
            "transformMrListToMsgItemList", ArrayList::class.java, ArrayList::class.java)
        val core = runCatching {
            hooks.unique(hooks.findSignature("com.tencent.qqnt.msg", ArrayList::class.java, ArrayList::class.java).filter {
                Modifier.isStatic(hooks.modifiers(it)) && hooks.owner(it).name.substringBeforeLast('.') == "com.tencent.qqnt.msg"
            })
        }.getOrNull()
        for (method in listOfNotNull(mapper, core)) engine.hook(ID, method, after = true) { call ->
            if (call.error() != null) return@hook
            val records = call.arguments().firstOrNull() as? List<*> ?: return@hook
            val account = engine.shell.currentAccount()
            if (account.isBlank()) return@hook
            for (record in records.filterNotNull()) runCatching { filter.observeRecord(account, record) }
        }
    }

    private fun recentSnapshots(recent: Class<*>, filter: GroupNotificationFilter): ((Any) -> List<*>?)? {
        val hooks = engine.utils
        // These are additional type sources. A change here leaves the primary notification gates usable.
        try {
            val change = hooks.type(MODEL + "RecentContactListChangedInfo")
            val changed = hooks.field(change, "changedList")
            val listener = hooks.findStrings(
                "com.tencent.qqnt.kernel.api.impl",
                "RecentContactService", "[onRecentContactListChangedV2] changed list is empty"
            ).singleOrNull { method ->
                hooks.returns(method) == Void.TYPE && !Modifier.isStatic(hooks.modifiers(method)) &&
                    hooks.parameters(method).contentEquals(arrayOf(ArrayList::class.java, Int::class.javaPrimitiveType))
            }
            if (listener != null) engine.hook(ID, listener) { call ->
                val account = engine.shell.currentAccount()
                for (batch in call.arguments()[0] as? List<*> ?: return@hook) {
                    if (!change.isInstance(batch)) continue
                    for (entry in hooks.read(changed, batch) as? List<*> ?: continue) {
                        if (entry != null && recent.isInstance(entry)) filter.observeRecent(account, entry)
                    }
                }
            }
            val kernelService = hooks.type("com.tencent.qqnt.kernel.api.IKernelService")
            val service = hooks.unique(hooks.named(kernelService, "getRecentContactService").filter { hooks.parameters(it).isEmpty() })
            val latest = hooks.method(hooks.returns(service), "", change, Int::class.javaPrimitiveType)
            return { runtime ->
                val kernel = hooks.invoke(runtime, "getRuntimeService", kernelService, "")
                val cache = kernel?.let { hooks.call(service, it) }
                val mainList = cache?.let { hooks.call(latest, it, 1) }
                mainList?.let { hooks.read(changed, it) as? List<*> }
            }
        } catch (_: ReflectiveOperationException) {
            return null
        }
    }
}

internal class GroupNotificationFilter(private val hooks: HookAccess) {
    private companion object {
        const val AT_ALL = 1
        const val AT_ME = 2
        const val ANNOUNCEMENT = 8
        const val TODO = 16
        const val FILE = 32
    }

    private data class MessageKey(val account: String, val group: String, val sequence: Long)
    // Only group identifiers, message sequences and type bits are retained, scoped to this engine.
    private val known = object : LinkedHashMap<MessageKey, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MessageKey, Int>?) = size > 512
    }

    private fun number(value: Any, field: String) = (hooks.get(value, field) as Number).toLong()

    private fun groupId(model: Any): String? {
        if (number(model, "chatType") != 2L) return null
        val uin = number(model, "peerUin")
        val group = if (uin > 0) uin.toString() else hooks.get(model, "peerUid") as? String
        return group?.takeUnless { it.isBlank() || it == "0" }
    }

    private fun key(account: String, model: Any): MessageKey? {
        if (account.isEmpty()) return null
        val group = groupId(model) ?: return null
        val seq = number(model, "msgSeq")
        return if (seq > 0) MessageKey(account, group, seq) else null
    }

    private fun remember(key: MessageKey, kinds: Int) {
        if (kinds != 0) synchronized(known) { known[key] = (known[key] ?: 0) or kinds }
    }

    private fun selected(key: MessageKey, config: JSONObject): Boolean {
        val kinds = synchronized(known) { known[key] } ?: return false
        return (kinds and AT_ALL != 0 && config.optBoolean("blockMentionAll")) ||
            (kinds and AT_ME != 0 && config.optBoolean("blockMentioned")) ||
            (kinds and ANNOUNCEMENT != 0 && config.optBoolean("blockNewAnnouncement")) ||
            (kinds and TODO != 0 && config.optBoolean("blockGroupTodo")) ||
            (kinds and FILE != 0 && config.optBoolean("blockNewFile"))
    }

    fun observeRecord(account: String, record: Any) {
        val key = key(account, record) ?: return
        val at = number(record, "atType").toInt()
        var kinds = if (at and 1 != 0) AT_ALL else 0
        if (at and 4 != 0) kinds = kinds or AT_ME
        val business = when (number(record, "msgType").toInt()) {
            3 -> FILE
            5 -> {
                val elements = hooks.get(record, "elements") as? List<*>
                if (elements.orEmpty().any { it != null && labeledTodo(hooks.get(it, "grayTipElement")) }) TODO else 0
            }
            11 -> if (number(record, "subMsgType").toInt() in 3..4) ANNOUNCEMENT else 0
            else -> 0
        }
        remember(key, kinds or business)
    }

    private fun labeledTodo(gray: Any?): Boolean {
        if (gray == null || number(gray, "subElementType") != 17L) return false
        val json = hooks.get(gray, "jsonGrayTipElement") ?: return false
        if (hooks.get(json, "isServer") != true) return false
        val label = hooks.get(json, "recentAbstract") as? String ?: return false
        // QQ also uses these labels in its chat page. Only inspect a server gray-tip summary here.
        return label == "群待办" || label.startsWith("[群待办]") || label.startsWith("群待办｜")
    }

    private fun eventKind(type: Int) = when (type) {
        1000, 1001, 1002 -> AT_ME
        2000 -> AT_ALL
        2001 -> FILE
        2004, 2005, 20002 -> ANNOUNCEMENT
        else -> 0
    }

    private fun collectRecent(key: MessageKey, recent: Any) {
        var kinds = 0
        val events = hooks.get(recent, "listOfSpecificEventTypeInfosInMsgBox") as? List<*>
        for (event in events.orEmpty()) {
            if (event == null) continue
            val kind = eventKind(number(event, "eventTypeInMsgBox").toInt())
            if (kind == 0) continue
            val messages = hooks.get(event, "msgInfos") as? List<*> ?: continue
            for (message in messages) {
                if (message == null) continue
                val seq = number(message, "msgSeq")
                if (seq == key.sequence) kinds = kinds or kind
                else if (seq > 0) remember(key.copy(sequence = seq), kind)
            }
        }
        if (number(recent, "msgSeq") == key.sequence) {
            val elements = hooks.get(recent, "abstractContent") as? List<*>
            for (element in elements.orEmpty()) {
                if (element == null) continue
                val kind = when (number(element, "elementType").toInt()) {
                    3 -> FILE
                    8 -> if (labeledTodo(hooks.get(element, "grayTiPElement"))) TODO else 0
                    else -> 0
                }
                if (kind == 0) continue
                val elementSeq = (hooks.get(element, "msgSeq") as? Number)?.toLong()
                if (elementSeq == null || elementSeq == 0L || elementSeq == key.sequence) {
                    kinds = kinds or kind
                }
            }
        }
        remember(key, kinds)
    }

    fun observeRecent(account: String, recent: Any) {
        val key = key(account, recent) ?: return
        collectRecent(key, recent)
    }

    fun blocksRecent(account: String, recent: Any, config: JSONObject): Boolean {
        val key = key(account, recent) ?: return false
        collectRecent(key, recent)
        return selected(key, config)
    }

    fun blocksPush(account: String, item: Any, config: JSONObject) = blocksPush(account, item, config, null)

    fun blocksPush(account: String, item: Any, config: JSONObject, snapshot: (() -> List<*>?)?): Boolean {
        val recall = hooks.get(item, "recallInfo")
        if (recall != null && hooks.get(recall, "isRecallNotify") == true) return false
        val info = hooks.get(item, "msgInfo") ?: return false
        val key = key(account, info) ?: return false
        if (selected(key, config)) return true
        val fromCache = snapshot?.invoke()?.firstOrNull { it != null && groupId(it) == key.group } ?: return false
        collectRecent(key, fromCache)
        return selected(key, config)
    }
}
