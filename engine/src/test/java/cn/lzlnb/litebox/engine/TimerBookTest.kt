package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.ShellRuntime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.util.concurrent.Executors

class TimerBookTest {
    private class Sections:ShellRuntime.Configuration {
        val timers=mutableMapOf<String,String>()
        var beforeCommit:(()->Unit)?=null
        override fun readSection(field:String,account:String):String {
            check(field=="timers")
            return timers[account] ?: "[]"
        }
        override fun writeSection(field:String,account:String,expected:String,value:String) {
            beforeCommit?.invoke()
            check(expected==readSection(field,account)) { "配置已更新" }
            timers[account]=value
        }
    }
    private fun at(value:String)=LocalDateTime.parse(value).atZone(TimerSchedule.zone).toInstant().toEpochMilli()
    private fun task(repeat:String="daily")=JSONObject().put("title","原文任务").put("message","第一行\n  空格与表情 😀 [atUin=10001]").put("targetType","group").put("targets",JSONArray().put(JSONObject().put("id","123456").put("name","测试群"))).put("repeat",repeat).put("time","09:30").put("date","2026-11-03").put("weekdays",JSONArray().put(1).put(3)).put("enabled",true)
    private fun book()=TimerBook(Sections(),"123456")
    private fun rejects(block:()->Unit){try{block();fail("Expected rejection")}catch(expected:IllegalArgumentException){}catch(expected:IllegalStateException){}}
    @Test fun threeTaskTypesAndLegacyMessageCompatibility() {
        assertEquals("message",TimerSchedule.validated(task()).getString("taskType"))
        for(type in listOf("checkin","like")) {
            val input=task().put("taskType",type).put("targetType",if(type=="checkin")"group" else "friend");input.remove("message")
            val clean=TimerSchedule.validated(input);assertEquals(type,clean.getString("taskType"));assertEquals("",clean.getString("message"))
            rejects{TimerSchedule.validated(input.put("targetType",if(type=="checkin")"friend" else "group"))}
        }
        rejects{TimerSchedule.validated(task().put("taskType","unknown"))}
    }
    @Test fun chinaTimeOnceDailyWeekly() {
        assertEquals(at("2026-11-02T09:30"),TimerSchedule.next(task(),at("2026-11-02T09:29")))
        assertEquals(at("2026-11-03T09:30"),TimerSchedule.next(task(),at("2026-11-02T09:30")))
        assertEquals(at("2026-11-04T09:30"),TimerSchedule.next(task("weekly"),at("2026-11-02T10:00")))
        assertEquals(at("2026-11-09T09:30"),TimerSchedule.next(task("weekly"),at("2026-11-04T09:30")))
        assertEquals(0L,TimerSchedule.next(task("once"),at("2026-11-03T09:30")))
        rejects{TimerSchedule.validated(task().put("time","24:00"))};rejects{TimerSchedule.validated(task("weekly").put("weekdays",JSONArray()))}
    }
    @Test fun bulkRecipientsPreserveEveryChoiceAndRejectDuplicatesOrOversize() {
        val targets=JSONArray();for(i in 100000..100119)targets.put(JSONObject().put("id",i.toString()).put("name","群 $i"))
        val input=task().put("targets",targets).put("enabled",false)
        val saved=book().save(input,at("2026-12-07T09:00"))
        assertEquals(120,saved.getJSONArray("targets").length())
        assertEquals("100119",saved.getJSONArray("targets").getJSONObject(119).getString("id"))
        targets.put(targets.getJSONObject(0));rejects { TimerSchedule.validated(input) }
        val tooMany=JSONArray();repeat(TimerSchedule.targetLimit+1){tooMany.put(JSONObject().put("id",(100000+it).toString()))}
        rejects { TimerSchedule.validated(task().put("targets",tooMany)) }
    }
    @Test fun scriptTasksPreserveSelectionSchedulesAndPausedBackups() {
        val input=task("weekly").put("taskType","scriptrun").put("scriptId","每日提醒").put("scriptLabel","我的提醒脚本")
        input.remove("targets");input.remove("targetType");input.remove("message")
        val row=book().save(input,at("2026-11-02T09:00"))
        assertEquals("每日提醒",row.getString("scriptId"))
        assertEquals("我的提醒脚本",row.getString("scriptLabel"))
        assertEquals(0,row.getJSONArray("targets").length())
        assertEquals("",row.getString("targetType"))
        assertEquals(at("2026-11-02T09:30"),row.getLong("nextAt"))
        val restored=ConfigArchive.timers(JSONArray().put(row)).getJSONObject(0)
        assertEquals("每日提醒",restored.getString("scriptId"))
        assertFalse(restored.getBoolean("enabled"))
        assertEquals(0L,restored.getLong("nextAt"))
        for(id in listOf("","../escape","a/b","a\\b"," hidden",".hidden")) {
            rejects { TimerSchedule.validated(JSONObject(input.toString()).put("scriptId",id)) }
        }
        val message=TimerSchedule.validated(task().put("scriptId","old-script").put("scriptLabel","旧选择"))
        assertEquals("",message.getString("scriptId"))
    }
    @Test fun claimsAreDurableConcurrentAndNeverRetry() {
        val book=book();val row=book.save(task(),at("2026-11-02T09:00"));val id=row.getString("id");val at=row.getLong("nextAt")
        val pool=Executors.newFixedThreadPool(6)
        try {
            val claims=(1..12).map { pool.submit<Boolean>{book.claim(id,1,at,at)!=null} }.count { it.get() }
            assertEquals(1,claims)
        } finally {pool.shutdownNow()}
        assertNull(book.claim(id,1,at,at+1000));assertEquals(at("2026-11-03T09:30"),book.list().getJSONObject(0).getLong("nextAt"))
        book.finish(id,1,at,"未确认，不重试");assertTrue(book.list().getJSONObject(0).getString("result").contains("不重试"))
    }
    @Test fun manualRunsPreserveSchedulesAndPausedState() {
        for(repeat in listOf("once","daily","weekly"))for(enabled in listOf(false,true)) {
            val book=book();val now=at("2026-11-02T09:00")
            val saved=book.save(task(repeat).put("enabled",enabled),now)
            val id=saved.getString("id");val claimed=book.claimNow(id,1,now)
            assertEquals(2L,claimed.getLong("revision"));assertEquals(enabled,claimed.getBoolean("enabled"))
            assertEquals(saved.getLong("nextAt"),claimed.getLong("nextAt"));assertEquals(0L,claimed.getLong("lastClaim"))
            assertTrue(book.valid(id,2,true));assertEquals(enabled,book.valid(id,2))
            rejects { book.claimNow(id,1,now) }
            book.finish(id,2,claimed.getLong("lastManualClaim"),"手动执行完成",true)
            val finished=book.list().getJSONObject(0)
            assertEquals("手动执行完成",finished.getString("result"));assertEquals(enabled,finished.getBoolean("enabled"))
            assertEquals(saved.getLong("nextAt"),finished.getLong("nextAt"))
            if(enabled)assertNotNull(book.claim(id,2,saved.getLong("nextAt"),saved.getLong("nextAt")))
        }
    }
    @Test fun concurrentManualClaimsPersistBeforeExecutionAndEditsStopThem() {
        val book=book();val now=at("2026-11-02T09:00");val saved=book.save(task().put("enabled",false),now);val id=saved.getString("id")
        val pool=Executors.newFixedThreadPool(6)
        try {
            val claims=(1..12).map { pool.submit<Boolean>{try{book.claimNow(id,1,now);true}catch(expected:IllegalArgumentException){false}} }.count { it.get() }
            assertEquals(1,claims)
        } finally {pool.shutdownNow()}
        val claimed=book.list().getJSONObject(0);assertTrue(claimed.getString("result").startsWith("执行中"))
        book.recover(now+60000);assertFalse(book.list().getJSONObject(0).getBoolean("enabled"))
        book.toggle(id,2,false,now);assertFalse(book.valid(id,2,true))
        book.finish(id,2,claimed.getLong("lastManualClaim"),"不应覆盖暂停",true)
        assertTrue(book.list().getJSONObject(0).getString("result").startsWith("任务已暂停"))
        val next=book.claimNow(id,3,now);assertTrue(next.getLong("lastManualClaim")>claimed.getLong("lastManualClaim"))
        book.delete(id,4);assertFalse(book.valid(id,4,true))
    }
    @Test fun restartAndPauseSkipOldTasksWithoutBurst() {
        val book=book();book.save(task("once"),at("2026-11-03T09:00"));book.recover(at("2026-11-03T10:00"));assertFalse(book.list().getJSONObject(0).getBoolean("enabled"))
        val repeating=book.save(task(),at("2026-11-02T09:00"));book.recover(at("2026-11-08T12:00"));val row=book.list().getJSONObject(1)
        assertEquals(at("2026-11-09T09:30"),row.getLong("nextAt"));assertNull(book.claim(repeating.getString("id"),1,at("2026-11-02T09:30"),at("2026-11-08T12:00")))
    }
    @Test fun lateDeliveryDoesNotSendAndEditsInvalidateInFlight() {
        val book=book();val row=book.save(task(),at("2026-11-02T09:00"));val id=row.getString("id");val due=row.getLong("nextAt")
        assertNull(book.claim(id,1,due,due+121000));assertTrue(book.list().getJSONObject(0).getString("result").contains("跳过"))
        assertTrue(book.valid(id,1));val changed=book.toggle(id,1,false,due);assertFalse(book.valid(id,1))
        rejects{book.toggle(id,1,true,due)};rejects{book.save(changed.put("revision",1),due)}
        book.delete(id,2);assertFalse(book.valid(id,2));book.finish(id,1,due,"不应复活");assertEquals(0,book.list().length())
    }
    @Test fun verbatimAccountIsolationAndCorruptSectionPreservation() {
        val storage=Sections();val book=TimerBook(storage,"123456");val input=task().put("enabled",false)
        book.save(input,at("2026-11-02T09:00"));assertEquals(input.getString("message"),TimerBook(storage,"123456").list().getJSONObject(0).getString("message"))
        assertEquals(0,TimerBook(storage,"234567").list().length())
        storage.timers["123456"]="{broken"
        try{book.save(input,0);fail("Corrupt tasks accepted")}catch(expected:org.json.JSONException){}
        assertEquals("{broken",storage.timers["123456"])
    }
    @Test fun concurrentChangeCannotBeOverwrittenByAClaim() {
        val storage=Sections();val book=TimerBook(storage,"123456")
        val saved=book.save(task(),at("2026-11-02T09:00"));val due=saved.getLong("nextAt")
        storage.beforeCommit={storage.timers["123456"]="[]"}
        rejects { book.claim(saved.getString("id"),1,due,due) }
        assertEquals(0,book.list().length())
    }
}
