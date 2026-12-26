package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.ShellRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

/** All schedule arithmetic uses China time, independently of the device timezone. */
object TimerSchedule {
    const val targetLimit=10000
    val zone:ZoneId=ZoneId.of("Asia/Shanghai")
    private val clock=DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT)
    fun next(task:JSONObject,after:Long):Long {
        val time=LocalTime.parse(task.getString("time"),clock)
        val now=Instant.ofEpochMilli(after).atZone(zone)
        return when(task.getString("repeat")) {
            "once"->LocalDate.parse(task.getString("date")).atTime(time).atZone(zone).toInstant().toEpochMilli().let { if(it>after)it else 0 }
            "daily"->now.toLocalDate().atTime(time).atZone(zone).let { if(it.toInstant().toEpochMilli()>after)it else it.plusDays(1) }.toInstant().toEpochMilli()
            "weekly"->{
                val days=task.getJSONArray("weekdays")
                (0..7).map { now.toLocalDate().plusDays(it.toLong()) }.filter { date->(0 until days.length()).any { days.getInt(it)==date.dayOfWeek.value } }
                    .map { it.atTime(time).atZone(zone).toInstant().toEpochMilli() }.first { it>after }
            }
            else->error("请选择单次、每天或每周")
        }
    }
    fun validated(input:JSONObject):JSONObject {
        val row=JSONObject()
        val title=input.optString("title").trim();require(title.length in 1..60) { "任务名称需要 1～60 字" }
        val taskType=input.optString("taskType","message");require(taskType in setOf("message","checkin","like","scriptrun")) { "请选择群打卡、发消息、资料点赞或执行脚本" }
        val text=if(taskType=="message")input.getString("message") else ""
        require(taskType!="message" || text.isNotBlank() && text.length<=10000) { "消息需要 1～10000 字" }
        val script=taskType=="scriptrun"
        val scriptId=if(script)input.getString("scriptId") else ""
        if(script) {
            ScriptPackage.validateId(scriptId)
            val fingerprint=input.optString("scriptRevision")
            require(fingerprint.isEmpty() || fingerprint.matches(Regex("[a-f0-9]{64}"))) { "脚本版本无效" }
            row.put("scriptRevision",fingerprint)
        }
        val type=if(script)"" else input.getString("targetType");require(script || type in setOf("group","friend")) { "请选择群聊或好友" }
        require(taskType!="checkin" || type=="group") { "群打卡只能选择群聊" }
        require(taskType!="like" || type=="friend") { "资料点赞只能选择 QQ 好友或填写 QQ 号" }
        val targets=if(script)JSONArray() else input.getJSONArray("targets");require(script || targets.length() in 1..targetLimit) { "请选择 1～${targetLimit} 个接收对象" }
        val clean=JSONArray();val ids=HashSet<String>()
        for(i in 0 until targets.length()) {
            val target=targets.getJSONObject(i);val id=target.getString("id")
            require(id.matches(Regex("[1-9][0-9]{4,19}")) && ids.add(id)) { "接收对象号码无效或重复" }
            clean.put(JSONObject().put("id",id).put("name",target.optString("name",id).take(120)))
        }
        val repeat=input.getString("repeat");require(repeat in setOf("once","daily","weekly")) { "重复方式无效" }
        val time=input.getString("time");require(time.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))) { "时间请填写 00:00～23:59" };LocalTime.parse(time,clock)
        val days=JSONArray()
        if(repeat=="weekly") {
            val source=input.getJSONArray("weekdays");val seen=sortedSetOf<Int>()
            for(i in 0 until source.length()){val day=source.getInt(i);require(day in 1..7);seen.add(day)}
            require(seen.isNotEmpty()) { "请选择至少一天" };seen.forEach { days.put(it) }
        }
        val date=if(repeat=="once")LocalDate.parse(input.getString("date")).toString() else ""
        return row.put("title",title).put("taskType",taskType).put("message",text).put("targetType",type).put("targets",clean).put("repeat",repeat).put("time",time).put("date",date).put("weekdays",days)
            .put("scriptId",scriptId).put("scriptLabel",if(script)input.optString("scriptLabel",scriptId).take(120) else "")
    }
}

/** Account-scoped claims must be committed before host submission. Uncertain sends never retry. */
class TimerBook(private val configuration:ShellRuntime.Configuration,private val account:String) {
    init { require(account.matches(Regex("[1-9][0-9]{4,19}"))) { "请先登录 QQ" } }
    private class Tasks(val original:String) {
        val rows=JSONArray(original)
        init { require(rows.length()<=100) { "定时任务过多" } }
        fun find(id:String):JSONObject? {
            for(i in 0 until rows.length()) {
                val row=rows.getJSONObject(i)
                if(row.getString("id")==id)return row
            }
            return null
        }
        fun current(id:String,revision:Long,manual:Boolean=false)=find(id)?.takeIf {
            it.getLong("revision")==revision && (manual || it.optBoolean("enabled"))
        }
    }
    private fun read()=Tasks(configuration.readSection("timers",account))
    private fun write(data:Tasks) {
        val next=data.rows.toString()
        require(next.toByteArray().size<=4*1024*1024) { "定时任务总量超过 4 MiB" }
        configuration.writeSection("timers",account,data.original,next)
    }
    fun appendPaused(rows:JSONArray) = synchronized(lock) {
        val data=read()
        val clean=ConfigArchive.timers(rows)
        require(data.rows.length()+clean.length()<=100) { "导入后不能超过 100 项" }
        for(i in 0 until clean.length())data.rows.put(clean.get(i))
        write(data)
    }
    fun list():JSONArray=synchronized(lock) { read().rows }
    private fun edit(id:String,update:(JSONObject)->Unit):JSONObject=synchronized(lock) {
        val data=read();val row=data.find(id) ?: error("任务已删除，请刷新列表")
        update(row);write(data);JSONObject(row.toString())
    }
    fun save(input:JSONObject,now:Long):JSONObject=synchronized(lock) {
        val clean=TimerSchedule.validated(input);val id=input.optString("id");val enabled=input.optBoolean("enabled",false)
        val next=if(enabled)TimerSchedule.next(clean,now) else 0;require(!enabled || next>now) { "单次任务时间已过，请重新选择" }
        if(id.isNotEmpty())edit(id) { row->
            require(row.getLong("revision")==input.getLong("revision")) { "任务已发生变化，请重新打开编辑" }
            if (!clean.has("scriptRevision")) row.remove("scriptRevision")
            clean.keys().forEach { row.put(it,clean.get(it)) };row.put("revision",row.getLong("revision")+1).put("enabled",enabled).put("nextAt",next)
        } else {
            val data=read();val rows=data.rows;require(rows.length()<100) { "最多保存 100 个任务" }
            clean.put("id",UUID.randomUUID().toString()).put("revision",1).put("enabled",enabled).put("nextAt",next).put("lastClaim",0).put("result","");rows.put(clean);write(data);JSONObject(clean.toString())
        }
    }
    fun toggle(id:String,revision:Long,enabled:Boolean,now:Long)=edit(id) { row->
        require(row.getLong("revision")==revision) { "任务已发生变化，请刷新列表" }
        val next=if(enabled)TimerSchedule.next(row,now) else 0;require(!enabled || next>now) { "单次任务时间已过，请编辑后再开启" }
        row.put("revision",revision+1).put("enabled",enabled).put("nextAt",next)
        if(!enabled && (row.optString("result").startsWith("执行中") || row.optString("result").startsWith("上次执行中断")))row.put("result","任务已暂停；已提交的消息请检查聊天记录，不会自动重发")
    }
    fun delete(id:String,revision:Long)=synchronized(lock) {
        val data=read();val rows=data.rows;val found=(0 until rows.length()).firstOrNull { rows.getJSONObject(it).getString("id")==id } ?: error("任务已删除")
        require(rows.getJSONObject(found).getLong("revision")==revision) { "任务已发生变化，请刷新后再删除" };rows.remove(found);write(data)
    }
    fun valid(id:String,revision:Long,manual:Boolean=false)=synchronized(lock) { read().current(id,revision,manual)!=null }
    fun claimNow(id:String,revision:Long,now:Long):JSONObject=edit(id) { row->
        require(row.getLong("revision")==revision) { "任务已发生变化，请刷新列表" }
        row.put("revision",revision+1).put("lastManualClaim",maxOf(now,row.optLong("lastManualClaim")+1)).put("lastAt",now)
            .put("result","执行中；若中断请检查对应记录，不会自动重试")
    }
    /** Startup/pause recovery skips elapsed occurrences; there is no catch-up burst. */
    fun recover(now:Long)=synchronized(lock) {
        val data=read();val rows=data.rows;var changed=false
        for(i in 0 until rows.length()) {val row=rows.getJSONObject(i)
            if (row.optString("result").startsWith("执行中")) {
                row.put("result","上次执行中断，请检查记录，不会自动重试")
                changed=true
            }
            if(row.optBoolean("enabled") && row.optLong("nextAt")<=now) {
                val claimedOnce = row.optLong("nextAt") == 0L && row.optLong("lastClaim") > 0L
                val next=if (claimedOnce) 0L else TimerSchedule.next(row,now)
                row.put("nextAt",next).put("enabled",next>0)
                if(!claimedOnce) row.put("result","错过执行时间，已跳过，未补发")
                changed=true
            }
        };if(changed)write(data)
    }
    fun claim(id:String,revision:Long,at:Long,now:Long):JSONObject?=synchronized(lock) {
        val data=read()
        val row=data.current(id,revision) ?: return@synchronized null
        if(row.optLong("nextAt")!=at || at>now || row.optLong("lastClaim")>=at)return@synchronized null
        val next=TimerSchedule.next(row,maxOf(now,at));row.put("nextAt",next).put("lastClaim",at).put("lastAt",now)
        // Single tasks remain enabled during dispatch, then complete. Claim prevents a restart retry.
        val claimed=now-at<=120000
        row.put("result",if(!claimed)"延迟超过 2 分钟，已跳过，未补发" else "执行中；若中断请检查聊天记录，不会自动重发")
        if(!claimed && next==0L)row.put("enabled",false)
        write(data)
        if(claimed)row else null
    }
    fun finish(id:String,revision:Long,at:Long,detail:String,manual:Boolean=false)=synchronized(lock) {
        val data=read()
        val row=data.current(id,revision,manual) ?: return@synchronized
        if(row.optLong(if(manual)"lastManualClaim" else "lastClaim")!=at)return@synchronized
        row.put("result",detail.take(500))
        if(!manual && row.optLong("nextAt")==0L)row.put("enabled",false)
        write(data)
    }
    companion object {internal val lock=Any()}
}
