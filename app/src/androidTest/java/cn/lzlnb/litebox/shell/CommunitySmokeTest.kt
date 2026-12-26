package cn.lzlnb.litebox.shell

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import cn.lzlnb.litebox.engine.CommunityCatalog
import cn.lzlnb.litebox.engine.HostDiscovery
import cn.lzlnb.litebox.engine.LocalSettings
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@SdkSuppress(minSdkVersion = 29)
class CommunitySmokeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private fun find(label: String): TextView =
        WindowInspector.getGlobalWindowViews().asReversed().asSequence()
            .flatMap { views(it) }.filterIsInstance<TextView>()
            .firstOrNull { it !is EditText && it.text.toString() == label && it.isShown }
            ?: error("找不到 $label")

    private fun tap(label: String) {
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            var view: View = find(label)
            while (!view.isClickable) view = view.parent as View
            check(view.performClick()) { "无法点击 $label" }
        }
    }

    @Test fun launcherAndCatalog() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            scenario.onActivity {
                assertEquals("cn.lzlnb.litebox", it.packageName)
                assertTrue(find("LiteBox 社区版").getGlobalVisibleRect(Rect()))
            }
            tap("QQ")
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { find("消息防撤回") }
            tap("返回")
            tap("TIM")
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { find("显示聊天头像") }
            tap("返回")
        }
    }

    @Test fun hostSettingsRoundTrip() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            scenario.onActivity {
                val settings = LocalSettings(it, CommunityCatalog.QQ)
                settings.setMaster(true)
                settings.toggle("profile.editboxTip", false)
                SettingsPage.open(it, settings, null, LocalScripts(it.application, settings))
            }
            tap("消息")
            tap("输入框提示")
            tap("设置 · 输入框提示")
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val editor = WindowInspector.getGlobalWindowViews().asReversed().asSequence()
                    .flatMap { views(it) }.filterIsInstance<EditText>().first { it.isShown }
                editor.setText("新提示")
            }
            tap("保存")
            tap("返回")
            tap("模块总开关")
            scenario.onActivity {
                val prefs = LocalSettings(it, CommunityCatalog.QQ)
                assertFalse(prefs.active("profile.editboxTip"))
                assertTrue(prefs.selected("profile.editboxTip"))
                val item = prefs.features.single { spec -> spec.id == "profile.editboxTip" }
                assertEquals("新提示", prefs.options(item).getString("bjkts"))
            }
            tap("模块总开关")
            tap("其他")
            tap("平板模式")
            tap("返回")
            tap("返回")
            scenario.onActivity {
                val prefs = LocalSettings(it, CommunityCatalog.QQ)
                assertTrue(prefs.active("profile.editboxTip"))
                assertTrue(prefs.active("ui.tabletMode"))
                prefs.toggle("ui.tabletMode", false)
            }
        }
    }

    @Test fun scriptRunsOnlyOnRequest() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            val latch = CountDownLatch(1)
            var status = ""
            scenario.onActivity {
                val settings = LocalSettings(it, CommunityCatalog.QQ)
                settings.setMaster(true)
                val scripts = LocalScripts(it.application, settings)
                scripts.save("hello", "if (!getContext().getPackageName().equals(\"cn.lzlnb.litebox\")) throw new Exception(); Toast(\"测试\");")
                assertTrue("hello" in scripts.names())
                scripts.execute(it, scripts.read("hello")) { value -> status = value; latch.countDown() }
                scripts.remove("hello")
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals("已运行", status)
        }
    }

    @Test fun packagedDexKitFindsLocalEntryAndReopensCache() {
        val context = instrumentation.targetContext
        repeat(2) {
            HostDiscovery(context, context.classLoader, context.cacheDir, "test-").use { discovery ->
                val methods = discovery.find("", arrayOf("01   选择作用域"))
                assertTrue(methods.any { it.declaringClass == ModuleInfoActivity::class.java })
            }
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val limit = android.os.SystemClock.elapsedRealtime() + 8000
        while (!condition()) {
            if (android.os.SystemClock.elapsedRealtime() >= limit) fail("等待本地事件超时")
            Thread.sleep(40)
        }
    }

    @Test fun awakeAlarmFiresOnlyOnceAndHonorsReschedule() {
        val scheduler = SessionScheduler(instrumentation.targetContext) { true }
        val done = CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        try {
            scheduler.schedule(System.currentTimeMillis()+180) { calls.addAndGet(10) }
            scheduler.schedule(System.currentTimeMillis()+440) { calls.incrementAndGet(); done.countDown() }
            assertTrue(done.await(6,TimeUnit.SECONDS))
            Thread.sleep(300)
            assertEquals(1,calls.get())
        } finally { scheduler.close() }
    }

    @Test fun legacyDraftAndHelperPackageRoundTrip() {
        val context = instrumentation.targetContext
        val library = ScriptLibrary(context)
        val old = context.getSharedPreferences("litebox_community_scripts",0)
        val id = "草稿迁移"
        val source = "load(\"tools.bsh\");"
        val archive = java.io.File.createTempFile("roundtrip-", ".zip",context.cacheDir)
        try {
            old.edit().putString(id,source).apply()
            assertTrue(id in library.names())
            val dir = library.prepare(id)
            assertFalse(old.contains(id))
            assertEquals(source,library.read(id))
            val helper = java.io.File(dir,"tools.bsh")
            helper.writeText("log(1);")
            val first = library.revision(id)
            helper.writeText("log(2);")
            val second = library.revision(id)
            assertNotEquals(first,second)
            library.data(id,"10009","sample",true,123)
            archive.writeBytes(cn.lzlnb.litebox.engine.ScriptPackage.pack(dir))
            library.delete(id)
            assertEquals(id,library.install(archive))
            assertEquals(second,library.revision(id))
            assertNull(library.data(id,"10009","sample",false))
        } finally {
            library.delete(id)
            archive.delete()
        }
    }

    /** Only local test records are used here. Unexpected host operations fail immediately. */
    private class MessageFixture(a: ModuleInfoActivity) {
        var qq = "54321"
        var owner = true
        var admin = true
        val record = mutableMapOf<String,Any>(
            "senderUin" to "12345", "peerUid" to "123456", "sendNickName" to "测试成员", "chatType" to 2,
            "msgId" to 17L, "msgSeq" to 2L, "elements" to listOf(mapOf("textElement" to mapOf("content" to "本机测试")))
        )
        val settings = LocalSettings(a,CommunityCatalog.QQ).apply {
            setMaster(true)
            toggle("message.longPressMessage",true)
            toggle("profile.avatarFunction",true)
        }
        private val hooks = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(cn.lzlnb.litebox.api.HookAccess::class.java)) { _, method, args ->
                when (method.name) {
                    "get" -> if (args[0] is Map<*,*>) (args[0] as Map<*,*>)[args[1]] else when (args[1]) {
                        "troopowneruin" -> if (owner) qq else "90000"
                        "dwGagTimeStamp" -> 0L
                        else -> null
                    }
                    "type" -> String::class.java
                    "named" -> listOf(if (args[1] == "api") String::class.java.getMethod("equals",Any::class.java)
                        else String::class.java.getMethod("isEmpty"))
                    "unique" -> (args[0] as List<*>).single()
                    "parameters" -> (args[0] as java.lang.reflect.Method).parameterTypes
                    "call" -> this
                    "invoke" -> when (args[1]) {
                        "peekAppRuntime","getRuntimeService","getTroopInfo" -> this
                        "getSortedJoinedValidTroopInfoFromCache" -> listOf(mapOf("troopuin" to "63001","troopname" to "测试群"))
                        "getAllFriend" -> listOf(mapOf("uin" to "63001","nick" to "测试好友"))
                        "isOwnerOrAdmin" -> admin && (args[2] as Array<*>).first() == qq
                        else -> error("未预计的写操作")
                    }
                    else -> error("未预计的宿主调用 " + method.name)
                }
            } as cn.lzlnb.litebox.api.HookAccess
        private val shell = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(cn.lzlnb.litebox.api.ShellRuntime::class.java)) { _, method, _ ->
                when (method.name) {
                    "currentAccount" -> qq
                    "sessionActive" -> true
                    "hostPackage" -> CommunityCatalog.QQ
                    "hooks" -> hooks
                    "moduleDirectory" -> a.filesDir
                    "context" -> a
                    else -> error("未预计的宿主调用 " + method.name)
                }
            } as cn.lzlnb.litebox.api.ShellRuntime
        val engine = cn.lzlnb.litebox.engine.BusinessEngine(shell,settings)
        val scripts = LocalScripts(a.application,settings,shell)
        fun target(avatar: Boolean) = cn.lzlnb.litebox.engine.MessageTarget(engine,record,avatar,qq)
        fun reset() {
            settings.toggle("profile.avatarFunction",false)
            settings.toggle("message.longPressMessage",false)
        }
    }

    @Test fun avatarGesturesSaveIndependently() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var settings: LocalSettings
            val id = "profile.avatarFunction"
            scenario.onActivity { a ->
                settings = LocalSettings(a,CommunityCatalog.QQ)
                settings.setMaster(true)
                settings.save(id,mapOf("djtx" to "true","sjtx" to "true","hzdj" to "true"))
                SettingsPage.open(a,settings,null,LocalScripts(a.application,settings))
            }
            tap("消息")
            tap("设置 · 简洁群管")
            tap("单击头像")
            tap("保存")
            val values = settings.options(settings.features.single { it.id == id })
            assertFalse(values.getBoolean("djtx"))
            assertTrue(values.getBoolean("sjtx"))
            assertTrue(values.getBoolean("hzdj"))
            tap("返回")
            tap("返回")
        }
    }

    @Test fun longPressOffersOriginalToolsAndLocalEditor() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var f: MessageFixture
            scenario.onActivity { a ->
                f = MessageFixture(a)
                MessagePage(a,f.target(false),f.scripts).open()
            }
            instrumentation.runOnMainSync {
                cn.lzlnb.litebox.engine.MessageAction.entries.forEach { find(it.label) }
                find("复制文字")
            }
            tap("修改文本")
            instrumentation.runOnMainSync { find("保存本地显示") }
            tap("返回")
            tap("返回")
            f.reset()
        }
    }

    @Test fun forwardingRetainsGroupAndFriendAcrossSearchWithoutSending() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var f: MessageFixture
            scenario.onActivity { a ->
                f = MessageFixture(a)
                MessagePage(a,f.target(false),f.scripts).open()
            }
            tap("消息转发")
            waitUntil {
                var ready = false
                instrumentation.runOnMainSync { ready = runCatching { find("测试好友"); find("测试群") }.isSuccess }
                ready
            }
            tap("测试群")
            instrumentation.runOnMainSync {
                WindowInspector.getGlobalWindowViews().asReversed().asSequence().flatMap { views(it) }
                    .filterIsInstance<EditText>().first { it.isShown }.setText("好友")
            }
            tap("测试好友")
            tap("确认对象")
            instrumentation.runOnMainSync { find("向 2 个对象转发？"); find("确认转发") }
            tap("返回")
            tap("返回")
            tap("返回")
            f.reset()
        }
    }

    @Test fun avatarRolesAndChangesAreCheckedAgainBeforeSubmit() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var f: MessageFixture
            scenario.onActivity { a ->
                f = MessageFixture(a)
                MessagePage(a,f.target(true),f.scripts).open()
            }
            instrumentation.runOnMainSync {
                listOf("禁言","解禁","踢出","上管","头衔","全体禁言","修改群名片","复读","撤回").forEach { find(it) }
            }
            tap("踢出")
            instrumentation.runOnMainSync { find("确认踢出"); find("拒绝再次加入") }
            tap("返回")
            val menu = f.target(true)
            f.owner = false
            f.admin = false
            assertTrue(menu.rights().isEmpty())
            val error = assertThrows(IllegalStateException::class.java) {
                menu.manage(cn.lzlnb.litebox.engine.GroupAction.KICK,"")
            }
            assertTrue(error.message.orEmpty().contains("群身份"))
            f.qq = "54322"
            assertFalse(menu.valid())
            f.qq = "54321"
            f.record["msgId"] = 20L
            assertFalse(menu.valid())
            tap("返回")
            f.reset()
        }
    }

    @Test fun avatarScriptReceivesSelectedSenderAndGroup() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var f: MessageFixture
            val id = "头像脚本"
            scenario.onActivity { f = MessageFixture(it) }
            val scripts = f.scripts
            scripts.reconcile()
            scripts.save(id,"""
                addAvatarItem("记录类型","recordType","我的菜单");
                setAvatarItemColor("记录类型","#008866");
                onAvatarDialog(open,rec,rows,who,group,type) { setData("open",open); }
                recordType(rec,who,group,type) { setData("selection",who + "/" + group + "/" + type); }
            """.trimIndent())
            scripts.loadNow(id,f.qq,scripts.library.revision(id))
            fun stored(key: String) = scripts.library.data(id,f.qq,key,false)?.toString()
            scenario.onActivity { a -> MessagePage(a,f.target(true),scripts).open() }
            waitUntil { stored("open") == "true" }
            tap("记录类型")
            waitUntil { stored("selection") == "12345/123456/2" }
            tap("返回")
            waitUntil { stored("open") == "false" }
            scripts.stop(id)
            scripts.remove(id)
            f.reset()
        }
    }

    private class ClockAlarm : cn.lzlnb.litebox.api.ShellRuntime.Scheduler {
        @Volatile var task: Runnable? = null
        @Volatile var next = 0L
        override fun schedule(epochMillis: Long, callback: Runnable) { next = epochMillis; task = callback }
        override fun cancel() { task = null; next = 0L }
        override fun exact() = true
    }

    private class Fixture(val a: ModuleInfoActivity, @Volatile var qq: String) {
        val settings = LocalSettings(a,CommunityCatalog.QQ).apply { setMaster(true) }
        val shell = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(cn.lzlnb.litebox.api.ShellRuntime::class.java)) { _, method, _ ->
                when (method.name) {
                    "currentAccount" -> qq
                    "sessionActive" -> true
                    "hostPackage" -> CommunityCatalog.QQ
                    "moduleDirectory" -> java.io.File(a.filesDir,"litebox-community")
                    "context" -> a
                    else -> error("不应调用宿主 " + method.name)
                }
            } as cn.lzlnb.litebox.api.ShellRuntime
        val scripts = LocalScripts(a.application,settings,shell)
        val files = TimerFiles(scripts.library.root)
        val book get() = cn.lzlnb.litebox.engine.TimerBook(files,qq)
        fun stored(id: String, key: String) = scripts.library.data(id,qq,key,false)?.toString()
        fun clear() = files.writeSection("timers",qq,files.readSection("timers",qq),"[]")
    }

    @Test fun loadedCallbacksMenusAutoStartAndSwitching() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var f: Fixture
            scenario.onActivity { f = Fixture(it,"12001") }
            val s = f.scripts
            val id = "事件脚本"
            s.reconcile()
            s.save(id,"""
                setData("loaded", getInt("loaded",0)+1);
                addItem("时间","timeMenu");
                addMsgItem("来源","sourceMenu");
                onChatChanged(inChat, peer, name, type) { setData("chat", name); }
                onSendMsg(contact, elements) { return true; }
                onUnload() { setData("stopped",1); }
            """.trimIndent())
            s.loadNow(id,f.qq,s.library.revision(id))
            assertTrue(s.hasMessageMenu())
            assertTrue(s.sending(f.qq,Any(), arrayListOf<Any>()))
            s.chatChanged(f.qq,false,"0","已离开",0)
            waitUntil { f.stored(id,"chat") == "已离开" }
            s.stop(id)
            assertEquals("1",f.stored(id,"stopped"))
            assertFalse(s.listening())
            s.setAuto(f.qq,id,true)
            f.qq="12002"; s.reconcile()
            assertNull(f.stored(id,"loaded"))
            assertFalse(s.listening())
            f.qq="12001"; s.reconcile()
            waitUntil { s.running(id) }
            assertEquals("2",f.stored(id,"loaded"))
            f.qq="12002"; s.reconcile()
            assertFalse(s.listening())
            s.remove(id)
        }
    }

    @Test fun dueScriptClaimSurvivesReopeningAndNeverRunsTwice() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var f: Fixture
            scenario.onActivity { f = Fixture(it,"13001") }
            f.clear()
            val alarm = ClockAlarm()
            val start = java.time.ZonedDateTime.of(2027,2,1,8,59,0,0,cn.lzlnb.litebox.engine.TimerSchedule.zone)
            val now = java.util.concurrent.atomic.AtomicLong(start.toInstant().toEpochMilli())
            val tasks = ScheduledTasks(f.scripts,alarm,now::get)
            val id = "定时本地计数"
            f.scripts.save(id,"setData(\"count\",getInt(\"count\",0)+1);")
            val row = org.json.JSONObject().put("title","晨间计数").put("taskType","scriptrun")
                .put("scriptId",id).put("repeat","once").put("date","2027-02-01").put("time","09:00").put("enabled",true)
            tasks.save(f.book,row)
            tasks.refresh()
            waitUntil { alarm.task != null }
            assertEquals(now.get()+60000,alarm.next)
            val callback = alarm.task!!
            now.addAndGet(60000)
            callback.run()
            callback.run()
            waitUntil { f.book.list().getJSONObject(0).optString("result") == "脚本已执行" }
            assertEquals("1",f.stored(id,"count"))
            val saved = f.book.list().getJSONObject(0)
            assertFalse(saved.getBoolean("enabled"))
            assertEquals(now.get(),saved.getLong("lastClaim"))
            f.scripts.save(id,"setData(\"count\",500);")
            assertThrows(IllegalArgumentException::class.java) { tasks.runNow(f.book,saved) }
            assertEquals("1",f.stored(id,"count"))
            f.scripts.remove(id)
            f.clear()
        }
    }

    @Test fun scheduleEditorAndOfflineManualRun() {
        ActivityScenario.launch(ModuleInfoActivity::class.java).use { scenario ->
            lateinit var f: Fixture
            val id = "手动计数"
            scenario.onActivity {
                f = Fixture(it,"14001")
                f.clear()
                f.scripts.save(id,"setData(\"manual\",1);")
                SettingsPage.open(it,f.settings,null,f.scripts)
            }
            tap("定时任务")
            fun contains(label: String): Boolean {
                var exists = false
                instrumentation.runOnMainSync { exists = runCatching { find(label) }.isSuccess }
                return exists
            }
            waitUntil { contains("新建任务") }
            tap("新建任务")
            tap("任务类型")
            tap("执行脚本")
            tap("脚本")
            tap(id)
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                WindowInspector.getGlobalWindowViews().asReversed().asSequence().flatMap { views(it) }
                    .filterIsInstance<EditText>().first { it.isShown }.setText("晚间脚本")
            }
            tap("保存任务")
            waitUntil { !contains("保存任务") && contains("晚间脚本") }
            tap("晚间脚本")
            tap("立即执行一次")
            tap("确认执行")
            waitUntil { f.stored(id,"manual") == "1" && !f.scripts.timers.busy }
            assertFalse(f.book.list().getJSONObject(0).getBoolean("enabled"))
            tap("刷新任务")
            waitUntil { !contains("保存任务") && contains("晚间脚本") }
            tap("晚间脚本")
            tap("删除任务")
            tap("确认删除")
            waitUntil { f.book.list().length() == 0 }
            f.scripts.remove(id)
            tap("返回")
            tap("返回")
        }
    }
}
