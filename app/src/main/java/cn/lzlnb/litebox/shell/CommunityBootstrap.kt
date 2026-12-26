package cn.lzlnb.litebox.shell

import android.app.Activity
import android.app.Application
import cn.lzlnb.litebox.api.HostHooks
import cn.lzlnb.litebox.api.ShellRuntime
import cn.lzlnb.litebox.engine.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

internal object CommunityBootstrap {
    private val started = AtomicBoolean()

    @JvmStatic fun start(app: Application, loader: ClassLoader, backend: HookBackend) {
        if (!started.compareAndSet(false, true)) return
        val running = AtomicBoolean(true)
        try {
            val root = File(app.filesDir, "litebox-community")
            val access = Hook_utils(loader, backend,
                HostDiscovery(app, loader, root, "community-"), running::get, app.resources)
            if (app.packageName == "com.miui.screenrecorder") {
                ScreenRecorderHooks.install(app, access)
                return
            }

            val settings = LocalSettings(app, app.packageName)
            val engine = BusinessEngine(LocalHost(app, access, root, running), settings)
            val scripts = LocalScripts(app, settings, engine.shell)
            engine.scriptEvents = scripts
            engine.openMessage = { target ->
                val owner = scripts.foreground() ?: target.host.activity() ?: error("找不到当前页面")
                owner.runOnUiThread {
                    if (target.valid() && !owner.isDestroyed && !owner.isFinishing)
                        runCatching { MessagePage(owner,target,scripts).open() }.onFailure { cn.lzlnb.litebox.api.ModuleUi.notice(owner,"当前消息暂不支持此菜单",1) }
                }
            }
            val show = Consumer<Activity> { activity ->
                if (!activity.isFinishing && !activity.isDestroyed)
                    SettingsPage.open(activity, settings, engine, scripts)
            }
            runCatching { LiteBoxIcon.install(access) }
            HostSettingsEntry(app, loader, show, access, backend::log,
                { listOf(HostSettingsEntry.Row("LiteBox", "社区版 · 本地设置", "home")) },
                { activity, _ -> show.accept(activity) })
            HostPlusEntry(access, show, backend::log).install()
            engine.start()
            scripts.start()
        } catch (failure: Throwable) {
            running.set(false)
            backend.close()
            backend.log("LiteBox Community: " + failure.javaClass.simpleName)
        }
    }
}

private class LocalHost(
    private val app: Application, private val hooks: HostHooks,
    private val root: File, private val running: AtomicBoolean
) : ShellRuntime {
    private val version by lazy { app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty() }

    override fun context() = app
    override fun hostPackage() = app.packageName
    override fun hostVersion() = version
    override fun hooks() = hooks
    override fun moduleDirectory() = root
    override fun sessionActive() = running.get()

    // Only the current numeric ID is used for local history and account changes.
    override fun currentAccount(): String = runCatching {
        val runtime = hooks.invoke(app, "peekAppRuntime") ?: return ""
        if (hooks.invoke(runtime, "isLogin") != true) return ""
        hooks.invoke(runtime, "getAccount")?.toString()
            ?.takeIf { it.length in 5..20 && it.all { c -> c in '0'..'9' } }.orEmpty()
    }.getOrDefault("")
}
