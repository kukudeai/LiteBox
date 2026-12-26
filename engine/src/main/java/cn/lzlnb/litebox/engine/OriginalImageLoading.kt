package cn.lzlnb.litebox.engine

import android.content.Context
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Select originals at the AIO item boundary, before QQ builds its matching download callbacks. */
internal class OriginalImageLoading(private val engine:BusinessEngine) {
    private val worker=ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,ArrayBlockingQueue(32),{ task->
        Thread(task,"LiteBox-OriginalImages").apply { isDaemon=true }
    },ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }
    private val submitted=LinkedHashMap<String,Boolean>()
    fun install()=engine.install("media.useOriginalImage") {
        val h=engine.utils
        val item=h.type("com.tencent.mobileqq.aio.msg.PicMsgItem")
        val size=h.type("com.tencent.mobileqq.aio.msglist.holder.base.PicSize")
        val original=h.getStatic(size,"PIC_DOWNLOAD_ORI") ?: error("原图尺寸不可用")
        val selected=h.fieldOfType(item,size)
        val requested=h.method(item,"",size)
        val pair=h.type("kotlin.Pair")
        val cached=h.method(item,"",pair,Long::class.javaPrimitiveType!!,ArrayList::class.java)
        // QQ 9.1.70 also has a private helper with this signature; use the public cache entry.
        val path=h.unique(h.named(h.owner(cached),"").filter {
            h.returns(it)==String::class.java && (h.modifiers(it) and 9)==1 &&
                h.parameters(it).contentEquals(arrayOf(Long::class.javaPrimitiveType!!,size))
        })
        val pairConstructor=h.constructor(pair,Any::class.java,Any::class.java)
        val record=h.type("com.tencent.qqnt.kernel.nativeinterface.MsgRecord")
        val get=h.method(item,"getMsgRecord",record)
        val configure=h.method(item,"",Void.TYPE,Context::class.java)
        engine.hook("media.useOriginalImage",requested) { call->call.result(original) }
        // Restore the legacy selection, including hosts whose renderer reads the field directly.
        engine.hook("media.useOriginalImage",configure,true) { call->
            if(call.error()!=null)return@hook
            h.write(selected,call.receiver(),original)
            runCatching { h.call(get,call.receiver())?.let { enqueue(it) } }
        }
        engine.hook("media.useOriginalImage",cached,true) { call->
            // This method is inherited from a shared media base on current QQ.
            if(call.error()!=null || !item.isInstance(call.receiver()))return@hook
            // Keep QQ's thumbnail result when the original is missing or not yet usable.
            // Never mutate candidate lists, Libra options, request types or completion listeners.
            runCatching {
                val local=h.call(path,call.receiver(),call.arguments()[0],original) as? String
                if(!local.isNullOrBlank() && File(local).let { it.isFile && it.length()>0 && it.canRead() })
                    call.result(h.create(pairConstructor,original,local))
            }
        }
    }
    private fun enqueue(record:Any) {
        val h=engine.utils;val shell=engine.shell
        val account=shell.currentAccount();val root=shell.moduleDirectory().canonicalFile
        if(account.isBlank())return
        fun guard() { check(shell.sessionActive() && engine.enabled("media.useOriginalImage") && shell.currentAccount()==account && shell.moduleDirectory().canonicalFile==root) }
        guard()
        val key=account+":"+root.path+":"+h.get(record,"chatType")+":"+h.get(record,"peerUid")+":"+h.get(record,"msgId")
        synchronized(submitted) {
            if(submitted.containsKey(key))return
            if(submitted.size>=256)submitted.remove(submitted.keys.first())
            submitted[key]=true
        }
        try { worker.execute {
            runCatching {
                guard()
                val host=HostServices(shell,guard=::guard)
                host.prefetchOriginals(record)
            }
        } } catch(_:java.util.concurrent.RejectedExecutionException) { synchronized(submitted) { submitted.remove(key) } }
    }
}
