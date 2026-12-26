package cn.lzlnb.litebox.engine

import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import java.lang.reflect.Method

/** Legacy live predicates plus QQ's local frame rebuild for an already created tab. */
internal class FriendFeed(private val engine:BusinessEngine) {
    private val id="ui.forceShowFriendFeed"
    private val h=engine.utils
    private val shell=engine.shell
    private val main=Handler(Looper.getMainLooper())
    private var frame:WeakReference<Any>?=null
    private var frameRoot=""
    private var applied=0
    private var accountMethod:Method?=null
    private var rebuildMethod:Method?=null

    fun install()=engine.install(id) {
        val qzone=h.unique(h.named(h.type("com.tencent.qzonehub.api.impl.QZoneApiProxyImpl"),"needShowQzoneFrame").filter { h.returns(it)==Boolean::class.javaPrimitiveType })
        val style=h.unique(h.named(h.type("com.tencent.mobileqq.leba.impl.LebaUIStyleSettingApiImpl"),"getLebaStyleUserSetting").filter { h.returns(it)==Int::class.javaPrimitiveType || h.returns(it)==Integer::class.java })
        engine.hook(id,qzone) { it.result(true) }
        engine.hook(id,style) { it.result(engine.options[id]?.optInt("style",1) ?: 1) }
        if(shell.hostPackage()=="com.tencent.mobileqq") {
            val type=h.type("com.tencent.mobileqq.app.FrameFragment")
            accountMethod=h.method(type,"getUin",String::class.java)
            rebuildMethod=h.unique(h.named(h.type("com.tencent.mobileqq.activity.home.ITabFrameController"),"setFrames").filter {
                h.parameters(it).contentEquals(arrayOf(type,Boolean::class.javaPrimitiveType,Int::class.javaPrimitiveType))
            })
            // Tracking stays active while the feature is off. A later toggle uses
            // the existing frame and does not wait for a new QQ process.
            h.hook(h.method(type,"onResume",Void.TYPE),null,{ call->runCatching {
                if(call.error()==null) {
                    val owner=call.receiver()
                    val root=shell.moduleDirectory().canonicalPath
                    if(frame?.get()!==owner || frameRoot!=root) { frame=WeakReference(owner);frameRoot=root;applied=0 }
                    refresh()
                }
            } })
        }
    }

    fun refresh() {
        if(Looper.myLooper()!=main.looper) { main.post { refresh() };return }
        val owner=frame?.get() ?: return
        val account=shell.currentAccount()
        if(!shell.sessionActive() || account.isEmpty())return
        runCatching {
            if(shell.moduleDirectory().canonicalPath!=frameRoot)return@runCatching
            val getAccount=accountMethod ?: return@runCatching
            val rebuild=rebuildMethod ?: return@runCatching
            if(h.call(getAccount,owner)!=account)return@runCatching
            val next=if(engine.enabled(id))engine.options[id]?.optInt("style",1) ?: 1 else 0
            if(next==applied)return@runCatching
            val root=shell.moduleDirectory().canonicalPath
            val guard={
                check(shell.sessionActive() && shell.currentAccount()==account && shell.moduleDirectory().canonicalPath==root && h.call(getAccount,owner)==account)
            }
            val host=HostServices(shell,guard=guard)
            val controller=host.route("com.tencent.mobileqq.activity.home.ITabFrameController")
            guard()
            val current=if(engine.enabled(id))engine.options[id]?.optInt("style",1) ?: 1 else 0
            if(current!=next)return@runCatching
            // This is QQ's own local LebaSettingController refresh operation.
            // Re-evaluate our predicates without writing QQ's online style setting.
            h.call(rebuild,controller,owner,false,3)
            applied=next
        }
    }
}
