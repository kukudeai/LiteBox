package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Dialog
import android.text.Editable
import android.text.TextWatcher
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.engine.MessageTarget
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

internal class ForwardPage(
    private val a: Activity, private val target: MessageTarget, private val worker: Executor
) {
    private val page = NativePage(a)
    private val active = AtomicBoolean(true)
    private val choices = linkedMapOf<Pair<Int,String>,String>()
    private val contacts = linkedMapOf<Pair<Int,String>,String>()
    private var loading = true
    private var error = ""
    private var submitting = false
    private var limit = 60
    private lateinit var window: Dialog

    fun open() {
        page.heading("消息转发","按群名、昵称或号码搜索。返回可停止尚未提交的转发。")
        val query = page.input("搜索好友和群聊","")
        val info = page.label("正在读取联系人",13,ModuleUi.MUTED)
        ModuleUi.add(page.content,info,10)
        lateinit var render: () -> Unit
        page.action("确认对象",true) {
            if (submitting) return@action
            if (choices.isEmpty()) return@action ModuleUi.notice(a,"请先选择接收对象",1)
            if (!target.valid()) return@action ModuleUi.notice(a,"账号或消息已变化",1)
            val snapshot = LinkedHashMap(choices)
            val labels = snapshot.entries.joinToString("\n") { (key,label) ->
                (if (key.first == 1) "好友 " else "群聊 ") + label + "  ·  " + key.second
            }
            page.confirm("向 " + snapshot.size + " 个对象转发？",labels,"确认转发") {
                if (submitting || !active.get() || !target.valid()) return@confirm
                submitting = true
                render()
                try {
                    worker.execute {
                        var sent = 0
                        val result = runCatching {
                            target.forward(snapshot.keys.toList(),active::get) { sent += it }
                        }
                        a.runOnUiThread {
                            if (!active.get() || a.isDestroyed) return@runOnUiThread
                            val message = if (result.isSuccess) "已向 $sent 个对象转发" else
                                "已确认 $sent 个，其余未确认或未提交。请核对记录，未自动重发"
                            window.dismiss()
                            if (target.valid()) ModuleUi.notice(a,message,1)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    submitting = false
                    render()
                    ModuleUi.notice(a,"队列繁忙，未提交",1)
                }
            }
        }
        val list = page.panel()
        fun selectionSummary() = listOf("已选 " + choices.size + " 个",
            if (loading) "正在读取联系人" else "",error).filter(String::isNotEmpty).joinToString("  ·  ")
        render = {
            list.removeAllViews()
            val keyword = query.text.toString().trim()
            val filtered = contacts.filter { it.key.second.contains(keyword) || it.value.contains(keyword,true) }
            info.text = when {
                submitting -> "转发中，返回可取消剩余批次"
                else -> selectionSummary()
            }
            if (!submitting) {
                for ((id,label) in filtered.entries.take(limit)) {
                    val detail = (if (id.first == 1) "好友 " else "群聊 ") + id.second
                    page.toggle(list,label,detail,id in choices) { checked ->
                        if (checked) choices[id] = label else choices.remove(id)
                        info.text = selectionSummary()
                    }
                }
                if (filtered.size > limit) page.item(list,"显示更多") { limit += 60; render() }
                if (filtered.isEmpty() && !loading) page.item(list,"没有匹配的联系人",end = "")
            }
        }
        query.addTextChangedListener(object: TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { limit = 60; render() }
        })
        window = page.dialog()
        window.setOnDismissListener { active.set(false) }
        try {
            worker.execute {
                val host = target.selectionHost(active::get)
                for (kind in listOf(2,1)) {
                    if (!active.get()) break
                    val rows = runCatching {
                        (if (kind == 2) host.groups() else host.friends()).associate { row ->
                            val id = (row["group"] ?: row["uin"]).toString()
                            val title = row["groupName"] ?: row["remark"]?.takeIf { it.toString().isNotBlank() } ?: row["nick"] ?: id
                            (kind to id) to title.toString()
                        }.filterKeys { it.second.matches(Regex("[1-9][0-9]{4,19}")) }
                    }
                    a.runOnUiThread {
                        if (!active.get() || a.isDestroyed) return@runOnUiThread
                        if (!target.valid()) { window.dismiss(); return@runOnUiThread }
                        if (kind == 1) loading = false
                        rows.onSuccess { contacts.putAll(it) }.onFailure { error += if (kind == 1) "好友读取失败" else "群聊读取失败 " }
                        render()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            loading = false
            error = "暂时无法读取，请稍后重试"
            render()
        }
    }
}
