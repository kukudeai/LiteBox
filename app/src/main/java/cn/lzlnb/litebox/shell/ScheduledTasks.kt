package cn.lzlnb.litebox.shell

import android.app.Activity
import android.os.Handler
import android.os.Looper
import cn.lzlnb.litebox.api.ModuleUi
import cn.lzlnb.litebox.api.ShellRuntime
import cn.lzlnb.litebox.engine.HostServices
import cn.lzlnb.litebox.engine.TimerBook
import cn.lzlnb.litebox.engine.TimerSchedule
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Scheduling and edits are serialized. A separate worker can be stopped between targets. */
internal class ScheduledTasks(
    private val scripts: LocalScripts,
    private val alarm: ShellRuntime.Scheduler = SessionScheduler(scripts.app) { scripts.available() },
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val main = Handler(Looper.getMainLooper())
    private val control = Executors.newSingleThreadScheduledExecutor { r -> Thread(r,"LiteBox-Schedule").apply { isDaemon = true } }
    private val jobs = Executors.newSingleThreadExecutor { r -> Thread(r,"LiteBox-Delivery").apply { isDaemon = true } }
    private val files = TimerFiles(scripts.library.root)
    @Volatile private var owner = ""
    @Volatile private var generation = 0L
    private var nextAt = 0L
    private var book: TimerBook? = null
    @Volatile var busy = false
        private set
    @Volatile var problem = ""
        private set
    val exact get() = runCatching { alarm.exact() }.getOrDefault(false)
    private val number = Regex("[1-9][0-9]{4,19}")

    fun start() {
        // Account changes may happen without an Activity transition. No task file is polled.
        control.scheduleWithFixedDelay({ observe() },0,10,TimeUnit.SECONDS)
    }
    fun refresh() { control.execute { observe() } }
    private fun observe() {
        try {
            scripts.reconcile()
            val now = clock()
            val account = scripts.account().takeIf { scripts.available() && number.matches(it) }.orEmpty()
            if (owner != account || account.isNotEmpty() && book == null) {
                alarm.cancel()
                generation++
                owner = account
                nextAt = 0
                book = null
                if (account.isEmpty()) return
                val fresh = TimerBook(files, account)
                fresh.recover(now)
                book = fresh
                plan()
            } else if (!busy && nextAt > 0 && nextAt <= now) {
                dispatch()
            }
        } catch (error: Throwable) {
            problem = "任务暂不可用，请检查本地配置（" + error.javaClass.simpleName + "）"
            alarm.cancel()
            book = null
            nextAt = 0
        }
    }

    private fun plan() {
        alarm.cancel()
        nextAt = 0
        val store = book ?: return
        if (busy || !scripts.valid(owner)) return
        val rows = store.list()
        val next = (0 until rows.length()).map { rows.getJSONObject(it) }
            .filter { it.optBoolean("enabled") && it.optLong("nextAt") > 0 }.minOfOrNull { it.getLong("nextAt") }
        problem = ""
        if (next == null) return
        nextAt = next
        val epoch = generation
        try {
            alarm.schedule(maxOf(next,clock()+50)) {
                control.execute {
                    if (generation == epoch && nextAt == next) {
                        if (clock() >= next) observe() else runCatching { plan() }
                    }
                }
            }
        } catch (failure: Exception) {
            problem = "系统闹钟不可用，仅在宿主运行时尝试调度"
        }
    }

    private fun dispatch() {
        val store = book ?: return
        if (busy || !scripts.valid(owner)) return
        val now = clock()
        val rows = store.list()
        val due = (0 until rows.length()).map { rows.getJSONObject(it) }.filter {
            it.optBoolean("enabled") && it.optLong("nextAt") in 1..now
        }.minByOrNull { it.getLong("nextAt") }
        val row = due?.let { store.claim(it.getString("id"),it.getLong("revision"),it.getLong("nextAt"),now) }
        if (row == null) plan() else deliver(store,row,false)
    }

    fun query(activity: Activity, account: String, done: (JSONArray) -> Unit, edit: (TimerBook) -> Unit = {}) {
        control.execute {
            val result = runCatching {
                observe()
                check(account.isNotEmpty() && account == owner && scripts.valid(account)) { "请登录原账号并开启模块" }
                val store = checkNotNull(book) { problem.ifBlank { "暂时无法读取任务" } }
                edit(store)
                plan()
                store.list()
            }
            main.post {
                if (activity.isDestroyed || activity.isFinishing) return@post
                if (scripts.account() != account) return@post ModuleUi.notice(activity,"账号已改变，请重新打开",1)
                result.onSuccess(done).onFailure {
                    val detail = if (it is java.time.DateTimeException) "请检查日期和时间"
                        else if (it is IllegalArgumentException || it is IllegalStateException)
                            it.message?.take(120) ?: "操作失败" else "操作未完成，请检查任务配置"
                    ModuleUi.notice(activity,detail,1)
                }
            }
        }
    }

    private fun requireScript(row: JSONObject) {
        if (row.optString("taskType") != "scriptrun") return
        require(row.optString("scriptRevision") == scripts.library.revision(row.getString("scriptId"))) {
            "脚本已变化，请检查脚本后重新编辑任务"
        }
    }
    fun save(store: TimerBook, task: JSONObject) {
        if (task.getString("taskType") == "scriptrun") {
            val id = task.getString("scriptId")
            task.put("scriptRevision", scripts.library.revision(id)).put("scriptLabel",id)
        }
        store.save(task,clock())
    }
    fun toggle(store: TimerBook, row: JSONObject) {
        val enable = !row.getBoolean("enabled")
        if (enable) requireScript(row)
        store.toggle(row.getString("id"),row.getLong("revision"),enable,clock())
    }
    fun runNow(store: TimerBook, row: JSONObject) {
        check(!busy) { "已有任务正在执行" }
        requireScript(row)
        val claimed = store.claimNow(row.getString("id"),row.getLong("revision"),clock())
        deliver(store,claimed,true)
    }

    private fun deliver(store: TimerBook, row: JSONObject, manual: Boolean) {
        val qq = owner
        val epoch = generation
        val id = row.getString("id")
        val revision = row.getLong("revision")
        val claim = row.getLong(if (manual) "lastManualClaim" else "lastClaim")
        busy = true
        nextAt = 0
        alarm.cancel()
        jobs.execute {
            fun guard() {
                check(epoch == generation && owner == qq && scripts.valid(qq) && store.valid(id,revision,manual)) {
                    "账号、任务或模块状态已变化"
                }
            }
            val detail = try {
                guard()
                if (row.optString("taskType") == "scriptrun") {
                    requireScript(row)
                    scripts.runScheduled(qq,row.getString("scriptId"),row.getString("scriptRevision"),::guard)
                    "脚本已执行"
                } else {
                    val host = HostServices(checkNotNull(scripts.shell),::guard)
                    val targets = row.getJSONArray("targets")
                    var confirmed = 0
                    var submitted = 0
                    var unknown = 0
                    for (i in 0 until targets.length()) {
                        guard()
                        val target = targets.getJSONObject(i).getString("id")
                        try {
                            when (row.getString("taskType")) {
                                "message" -> {
                                    val contact = host.contact(if (row.getString("targetType") == "group") 2 else 1,target,null)
                                    guard()
                                    host.sendAwait(contact,row.getString("message"))
                                    confirmed++
                                }
                                "checkin" -> { host.groupClockIn(target,qq); submitted++ }
                                "like" -> { Thread.sleep(500); guard(); host.zan(target,20); submitted++ }
                                else -> error("未知任务类型")
                            }
                        } catch (_: Exception) { unknown++ }
                    }
                    "已确认 $confirmed 个，已提交 $submitted 个，失败或未确认 $unknown 个，未自动重试"
                }
            } catch (_: Throwable) {
                "执行已停止或结果未确认，请检查账号、脚本版本和记录，不会自动重试"
            }
            control.execute {
                try { store.finish(id,revision,claim,detail,manual) }
                catch (_: Throwable) { problem = "结果保存失败，不会自动重试" }
                finally { busy = false; observe(); runCatching { plan() }.onFailure { book = null } }
            }
        }
    }
}
