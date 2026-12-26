package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.engine.HostServices
import cn.lzlnb.litebox.engine.TimerBook
import cn.lzlnb.litebox.engine.TimerSchedule
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal class TimerPage(private val a: Activity, private val scripts: LocalScripts) {
    private val account = scripts.account()
    private val timers = scripts.timers
    private val page = NativePage(a)
    private lateinit var window: Dialog
    private val types = linkedMapOf("message" to "发消息","checkin" to "群打卡","like" to "资料点赞","scriptrun" to "执行脚本")
    private val targetTypes = linkedMapOf("group" to "群聊","friend" to "好友")
    private val repeats = linkedMapOf("once" to "单次","daily" to "每天","weekly" to "每周")
    private val dateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val time = DateTimeFormatter.ofPattern("HH:mm")
    private fun at(value: Long) = Instant.ofEpochMilli(value).atZone(TimerSchedule.zone).format(dateTime)
    private fun notice(text: String) = ModuleUi.notice(a,text,1)

    fun open() {
        if (!scripts.valid(account) || account.isBlank()) return notice("请登录账号并开启模块")
        val delivery = if (timers.exact) "系统允许精确闹钟" else "系统可能延迟唤醒"
        page.heading("定时任务","北京时间 · 账号尾号 " + account.takeLast(4) + " · " + delivery +
            "。请保持宿主运行，错过的任务不补发。")
        window = page.dialog()
        refresh()
    }

    private fun refresh(change: (TimerBook) -> Unit = {}) {
        if (window.isShowing) timers.query(a,account,{ rows -> if (window.isShowing) render(rows) },change)
    }
    private fun schedule(row: JSONObject): String {
        val description = when (row.getString("repeat")) {
            "weekly" -> "周" + row.getJSONArray("weekdays").join("、")
            "once" -> row.getString("date")
            else -> "每天"
        }
        return description + " " + row.getString("time")
    }
    private fun render(rows: JSONArray) {
        page.clearRows()
        page.action("新建任务",true) { editor(null) }
        page.action("刷新任务") { refresh() }
        if (timers.problem.isNotEmpty()) ModuleUi.add(page.content,page.label(timers.problem,13,ModuleUi.DANGER),12)
        page.section(if (rows.length() == 0) "还没有任务" else "任务列表 · " + rows.length())
        if (rows.length() != 0) {
            val list = page.panel()
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                val result = row.optString("result")
                val state = if (row.optBoolean("enabled")) "已启用" else "已暂停"
                val hint = listOf(types[row.getString("taskType")],schedule(row),result.ifBlank { null })
                    .filterNotNull().joinToString(" · ")
                page.item(list,row.getString("title"),hint,state) { detail(row) }
            }
        }
        page.section("本地备份")
        page.action("导入任务") {
            page.document(false,"") { uri ->
                val source = account
                scripts.request(a,"",{ notice(it); refresh() }) {
                    val bytes = checkNotNull(a.contentResolver.openInputStream(uri)).use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val count = input.read(buf)
                            if (count < 0) break
                            require(out.size() + count <= 4*1024*1024) { "备份超过 4 MiB" }
                            out.write(buf,0,count)
                        }
                        out.toByteArray()
                    }
                    val pending = JSONArray(String(bytes,Charsets.UTF_8))
                    check(scripts.valid(source))
                    TimerBook(TimerFiles(scripts.library.root),source).appendPaused(pending)
                    "已导入 " + pending.length() + " 项，全部暂停"
                }
            }
        }
        if (rows.length() > 0) page.action("导出任务") {
            page.confirm("导出当前账号任务？","文件含消息正文和接收对象，请保存在可信位置。","选择位置") {
                page.document(true,"LiteBox-timers.json") { uri ->
                    scripts.request(a,"",::notice) {
                        check(scripts.valid(account))
                        val data = TimerBook(TimerFiles(scripts.library.root),account).list().toString().toByteArray()
                        checkNotNull(a.contentResolver.openOutputStream(uri,"wt")).use { it.write(data) }
                        "已导出任务"
                    }
                }
            }
        }
    }

    private fun summary(row: JSONObject): String {
        val kind = row.getString("taskType")
        val targets = row.getJSONArray("targets")
        val target = if (kind == "scriptrun") row.getString("scriptId") else {
            val ids = (0 until minOf(6,targets.length())).map { targets.getJSONObject(it).getString("id") }
            targetTypes[row.getString("targetType")] + " " + ids.joinToString("、") +
                if (targets.length() > 6) " 等 " + targets.length() + " 个" else ""
        }
        val body = row.optString("message").take(160)
        return listOfNotNull(types[kind],target, schedule(row),body.ifBlank { null }).joinToString("\n")
    }

    private fun detail(row: JSONObject) {
        val view = NativePage(a)
        val enabled = row.optBoolean("enabled")
        val title = row.getString("title")
        view.heading(title,summary(row))
        val info = view.panel()
        val next = row.optLong("nextAt")
        view.item(info,"下次执行",if (enabled && next > 0) at(next) else if (enabled) "正在执行" else "已暂停","")
        view.item(info,if (row.optLong("lastAt") > 0) "上次执行 · " + at(row.getLong("lastAt")) else "执行记录",
            row.optString("result").ifBlank { "尚未执行" },"")
        lateinit var panel: Dialog
        fun change(action: (TimerBook) -> Unit) {
            panel.dismiss()
            refresh(action)
        }
        view.action("编辑任务",true) { panel.dismiss(); editor(row) }
        view.action(if (enabled) "暂停任务" else "启用任务") {
            if (enabled) change { timers.toggle(it,row) }
            else view.confirm("启用任务？",summary(row),"确认启用") { change { timers.toggle(it,row) } }
        }
        view.action("立即执行一次") {
            view.confirm("立即执行一次？",summary(row) + "\n将实际提交，不改变原有计划。","确认执行") {
                change { timers.runNow(it,row) }
            }
        }
        view.action("删除任务") {
            view.confirm("删除任务？",title,"确认删除") {
                change { it.delete(row.getString("id"),row.getLong("revision")) }
            }
        }
        panel = view.dialog()
    }

    private fun choose(title: String, choices: Map<String,String>, selected: (String) -> Unit) {
        if (choices.isEmpty()) return notice("请先保存本地脚本")
        val sheet = NativePage(a)
        sheet.heading(title,"点按列表项选择")
        val items = sheet.panel()
        lateinit var picker: Dialog
        choices.forEach { (key,text) ->
            sheet.item(items,text) { picker.dismiss(); selected(key) }
        }
        picker = sheet.dialog()
    }

    private fun editor(original: JSONObject?) {
        val next = ZonedDateTime.now(TimerSchedule.zone).plusMinutes(10)
        val form = NativePage(a)
        form.heading(if (original == null) "新建任务" else "编辑任务","所有时间均为北京时间。新任务默认暂停。")
        val title = form.input("任务名称",original?.getString("title").orEmpty())
        var kind = original?.getString("taskType") ?: "message"
        var target = original?.optString("targetType")?.takeIf { it in targetTypes } ?: "group"
        var script = original?.optString("scriptId").orEmpty()
        var repeat = original?.getString("repeat") ?: "daily"
        var enabled = original?.optBoolean("enabled") == true
        val selected = linkedMapOf<String,String>()
        original?.getJSONArray("targets")?.let { items ->
            for (i in 0 until items.length()) {
                val row = items.getJSONObject(i)
                selected[row.getString("id")] = row.getString("name")
            }
        }
        val ids = EditText(a).apply { ModuleUi.styleInput(this); setText(selected.keys.joinToString(",")) }
        val message = EditText(a).apply { ModuleUi.styleInput(this); minLines = 3; setText(original?.optString("message").orEmpty()) }
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        ModuleUi.add(form.content,body,12)
        fun targets() = ids.text.toString().split(Regex("[,，\\s、]+")).filter { it.isNotBlank() }
        fun switchTarget(nextType: String) {
            if (target != nextType) { ids.setText(""); selected.clear(); target = nextType }
        }
        fun renderBody() {
            body.removeAllViews()
            val block = ModuleUi.card(a)
            ModuleUi.add(body,block,0)
            form.item(block,"任务类型",end = types.getValue(kind)) {
                choose("任务类型",types) {
                    kind = it
                    if (it == "checkin") switchTarget("group")
                    if (it == "like") switchTarget("friend")
                    renderBody()
                }
            }
            if (kind == "scriptrun") {
                form.item(block,"脚本",script.ifBlank { "请选择本地脚本" },"选择") {
                    choose("选择脚本",scripts.names().associateWith { it }) { script = it; renderBody() }
                }
                ModuleUi.add(body,form.label("每次执行都会新建解释器，仅运行一次脚本正文。请先确认脚本可信。",13,ModuleUi.MUTED),8)
            } else {
                if (kind == "message") form.item(block,"接收对象",end = targetTypes.getValue(target)) {
                    choose("接收对象",targetTypes) { switchTarget(it); renderBody() }
                }
                form.item(block,if (target == "group") "选择群聊" else "选择好友",end = "多选") {
                    picker(target,targets().toSet()) { choices ->
                        selected.clear(); selected.putAll(choices)
                        ids.setText(choices.keys.joinToString(","))
                    }
                }
                ModuleUi.add(body,form.label((if (target == "group") "群号" else "QQ 号") + "，多个号码用逗号分隔"),12)
                ModuleUi.add(body,ids,8)
                if (kind == "message") {
                    ModuleUi.add(body,form.label("消息正文"),12)
                    ModuleUi.add(body,message,8)
                }
            }
        }
        renderBody()
        val plan = form.panel()
        val timeInput = form.input("执行时间 · HH:mm",original?.getString("time") ?: next.format(time))
        val date = form.input("单次日期 · yyyy-MM-dd",original?.optString("date")?.ifBlank { null } ?: next.toLocalDate().toString())
        val dateLabel = form.content.getChildAt(form.content.indexOfChild(date)-1)
        val days = linkedSetOf<Int>()
        original?.optJSONArray("weekdays")?.let { list -> for(i in 0 until list.length()) days.add(list.getInt(i)) }
        val week = form.panel()
        listOf("周一","周二","周三","周四","周五","周六","周日").forEachIndexed { index,day ->
            form.toggle(week,day,"",index+1 in days) { if(it) days.add(index+1) else days.remove(index+1) }
        }
        fun renderPlan() {
            plan.removeAllViews()
            form.item(plan,"重复方式",end = repeats.getValue(repeat)) {
                choose("重复方式",repeats) { repeat = it; renderPlan() }
            }
            date.visibility = if (repeat == "once") View.VISIBLE else View.GONE
            dateLabel.visibility = date.visibility
            week.visibility = if (repeat == "weekly") View.VISIBLE else View.GONE
        }
        renderPlan()
        form.toggle(form.panel(),"启用任务","开启后将在下一个计划时间执行",enabled) { enabled = it }
        lateinit var sheet: Dialog
        form.action("保存任务",true) {
            val row = JSONObject().put("taskType",kind).put("title",title.text.toString()).put("time",timeInput.text.toString().trim())
                .put("date",date.text.toString().trim()).put("repeat",repeat).put("weekdays",JSONArray(days.toList()))
                .put("targetType",target).put("message",message.text.toString()).put("scriptId",script).put("enabled",enabled)
            if (original != null) row.put("id",original.getString("id")).put("revision",original.getLong("revision"))
            val receivers = JSONArray()
            if (kind != "scriptrun") targets().forEach { receivers.put(JSONObject().put("id",it).put("name",selected[it] ?: it)) }
            row.put("targets",receivers)
            fun save() = timers.query(a,account,{ sheet.dismiss(); render(it) }) { timers.save(it,row) }
            runCatching {
                TimerSchedule.validated(row)
                if (enabled) form.confirm("确认启用计划？",summary(row),"保存并启用",::save) else save()
            }.onFailure { notice(it.message?.take(100) ?: "请检查输入") }
        }
        sheet = form.dialog()
    }

    private fun picker(kind: String, ids: Set<String>, done: (Map<String,String>) -> Unit) {
        val sheet = NativePage(a)
        sheet.heading("选择对象","已勾选的号码在搜索后仍会保留")
        val query = sheet.input("搜索昵称或号码","")
        val list = sheet.panel()
        val choices = ids.associateWith { it }.toMutableMap()
        var rows = emptyMap<String,String>()
        var limit = 60
        lateinit var picker: Dialog
        fun render() {
            list.removeAllViews()
            val keyword = query.text.toString().trim()
            val matches = rows.filter { it.key.contains(keyword) || it.value.contains(keyword,true) }
            if (matches.isEmpty()) sheet.item(list,"没有匹配的对象",end="")
            for ((id,label) in matches.entries.take(limit)) {
                sheet.toggle(list,label,id,id in choices) { if (it) choices[id] = label else choices.remove(id) }
            }
            if (matches.size > limit) sheet.item(list,"显示更多") { limit += 60; render() }
        }
        sheet.item(list,"正在读取宿主联系人…",end="")
        sheet.action("确认选择",true) { picker.dismiss(); done(choices) }
        query.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { limit=60; render() }
        })
        picker = sheet.dialog()
        scripts.request(a,"",{ text -> if(picker.isShowing) { render(); if(text.isNotBlank()) notice(text) } }) {
            val host = HostServices(checkNotNull(scripts.shell)) { check(scripts.valid(account)) }
            rows = (if (kind == "group") host.groups() else host.friends()).associate { row ->
                val id = (row["group"] ?: row["uin"]).toString()
                id to (row["groupName"] ?: row["remark"]?.takeIf { it.toString().isNotBlank() } ?: row["nick"] ?: id).toString()
            }.filterKeys { it.matches(Regex("[1-9][0-9]{4,19}")) }
            ""
        }
    }
}
