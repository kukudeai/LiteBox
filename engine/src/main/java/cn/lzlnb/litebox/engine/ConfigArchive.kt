package cn.lzlnb.litebox.engine

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Validates the current module backup payload. Persistence belongs to the shell. */
object ConfigArchive {
    fun timers(input:JSONArray):JSONArray {
        require(input.length()<=100) { "最多导入 100 个定时任务" };val result=JSONArray()
        for(i in 0 until input.length())result.put(TimerSchedule.validated(input.getJSONObject(i)).put("id",UUID.randomUUID().toString()).put("revision",1).put("enabled",false).put("nextAt",0).put("lastClaim",0).put("result","导入后已暂停，请检查接收对象和时间后手动启用"))
        require(result.toString().toByteArray().size<=4*1024*1024);return result
    }
}
