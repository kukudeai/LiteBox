package cn.lzlnb.litebox.engine

import android.os.Looper
import cn.lzlnb.litebox.api.HookAccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Observe QQ's own original download; never change an AIO request, cache entry or display callback. */
internal class OriginalPictureDownload(private val h:HookAccess,private val service:()->Any,private val guard:()->Unit,private val label:String="原图") {
    fun await(record:Any,element:Any,ready:()->Boolean):String? {
        check(Looper.myLooper()!=Looper.getMainLooper()) { "图片下载不能阻塞主线程" }
        guard()
        val msgId=(h.get(record,"msgId") as Number).toLong()
        val elementId=(h.get(element,"elementId") as Number).toLong()
        val chatType=(h.get(record,"chatType") as Number).toInt()
        val peerUid=h.get(record,"peerUid").toString()
        val requestType=h.type("com.tencent.qqnt.kernel.nativeinterface.RichMediaElementGetReq")
        val request=h.create(h.constructor(requestType))
        h.set(request,"msgId",msgId);h.set(request,"elementId",elementId)
        h.set(request,"chatType",chatType);h.set(request,"peerUid",peerUid)
        h.set(request,"downloadType",1);h.set(request,"thumbSize",0)
        h.set(request,"downSourceType",1);h.set(request,"triggerType",1)
        val target=service()
        val listenerType=h.type("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener")
        val add=h.method(target.javaClass,"addMsgListener",Void.TYPE,listenerType)
        val remove=h.method(target.javaClass,"removeMsgListener",Void.TYPE,listenerType)
        val submit=h.method(target.javaClass,"getRichMediaElement",Void.TYPE,requestType)
        val done=CountDownLatch(1)
        val finished=AtomicBoolean(false)
        val path=AtomicReference("")
        val error=AtomicReference("")
        val listener=h.proxy(listenerType) { name,args->
            if(name=="onRichMediaDownloadComplete" && args.firstOrNull()!=null) {
                val event=args[0]!!
                runCatching {
                    if((h.get(event,"msgId") as Number).toLong()!=msgId ||
                        (h.get(event,"msgElementId") as Number).toLong()!=elementId ||
                        (h.get(event,"fileDownType") as Number).toInt()!=1)return@runCatching
                    val eventChat=h.get(event,"chatType") as? Number
                    if(eventChat!=null && eventChat.toInt()!=0 && eventChat.toInt()!=chatType)return@runCatching
                    val eventRecord=h.get(event,"msgRecord")
                    if(eventRecord!=null) {
                        val eventPeer=(h.get(eventRecord,"peerUid") as? String).orEmpty()
                        val eventType=(h.get(eventRecord,"chatType") as Number).toInt()
                        if(eventPeer.isNotBlank() && eventPeer!=peerUid || eventType!=0 && eventType!=chatType)return@runCatching
                    }
                    // The spelling is QQ's stable ABI: trasferStatus, without the first 'n'.
                    val status=(h.get(event,"trasferStatus") as Number).toInt()
                    if(status !in setOf(4,5,6))return@runCatching
                    val resultPath=(h.get(event,"filePath") as? String).orEmpty()
                    val failure=if(status==4 && resultPath.isNotBlank())"" else
                        "QQ ${label}下载失败（${h.get(event,"fileErrCode")}/${h.get(event,"fileSrvErrCode")}），未发送"
                    if(finished.compareAndSet(false,true)) {
                        path.set(resultPath);error.set(failure);done.countDown()
                    }
                }
            }
            null
        }
        guard()
        try {
            // Subscribe first: QQ can complete a cache hit synchronously inside the request.
            h.call(add,target,listener)
            guard()
            // A concurrent prefetch may have completed between the initial local check and subscription.
            if(ready())return null
            h.call(submit,target,request)
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60)
            var nextLocalCheck=System.nanoTime()+TimeUnit.SECONDS.toNanos(1)
            while(!done.await(250,TimeUnit.MILLISECONDS)) {
                guard()
                if(System.nanoTime()>=nextLocalCheck) {
                    if(ready())return null
                    nextLocalCheck=System.nanoTime()+TimeUnit.SECONDS.toNanos(1)
                }
                check(System.nanoTime()<deadline) { "${label}下载超时，未发送；请检查网络后重试" }
            }
            guard()
            check(error.get().isEmpty()) { error.get() }
            return path.get()
        } finally {
            // Cleanup must also run after account/session invalidation or timeout.
            finished.set(true)
            runCatching { h.call(remove,target,listener) }
        }
    }
}
