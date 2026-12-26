package cn.lzlnb.litebox.engine

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** QQ owns the persisted row and its rendering; this index only prevents duplicate inserts. */
internal class RecallLocalTips(private val engine:BusinessEngine) {
    private val h=engine.utils
    private val shell=engine.shell
    private val host=HostServices(shell) { check(shell.sessionActive()) }
    private val worker=java.util.concurrent.Executors.newSingleThreadExecutor { r->Thread(r,"LiteBox-RecallTips").apply { isDaemon=true } }
    private val pending=HashMap<String,MutableList<(Boolean)->Unit>>()
    private var scope=""
    private var index=JSONObject()
    private var file:AtomicFile?=null
    private fun guard(account:String,root:String) {
        check(shell.sessionActive() && shell.currentAccount()==account && shell.moduleDirectory().canonicalPath==root && engine.enabled("message.messageRevoke"))
    }
    private fun number(record:Any,name:String)=(h.get(record,name) as? Number)?.toLong() ?: 0L
    fun original(record:Any):Boolean {
        val elements=h.get(record,"elements") as? List<*> ?: return false
        return elements.isNotEmpty() && elements.all { it!=null && h.get(it,"grayTipElement")==null }
    }
    private fun load(account:String,root:String) {
        if(scope=="$root:$account")return
        val target=AtomicFile(File(root,"records/recall-tips-$account.json"))
        val restored=JSONObject()
        if(target.baseFile.exists() || File(target.baseFile.path+".bak").exists()) {
            val bytes=target.readFully();require(bytes.size<=1024*1024)
            val saved=JSONObject(bytes.toString(Charsets.UTF_8));require(saved.getInt("schema")==1)
            val entries=saved.getJSONObject("entries");require(entries.length()<=4096)
            for(key in entries.keys()) {
                val item=entries.getJSONObject(key)
                require(key.length<=180 && item.optLong("id")!=0L && item.optString("state") in setOf("claimed","stored","failed"))
                restored.put(key,item)
            }
        }
        scope="$root:$account";index=restored;file=target
    }
    private fun save() {
        require(index.length()<=4096) // Never evict an old claim and silently insert its row again.
        val bytes=JSONObject().put("schema",1).put("entries",index).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=1024*1024)
        val target=file!!;val stream=target.startWrite()
        try { stream.write(bytes);target.finishWrite(stream) } catch(error:Throwable) { target.failWrite(stream);throw error }
    }
    fun offer(record:Any,notice:JSONObject,create:Boolean,complete:(Boolean)->Unit) {
        if(!original(record)){complete(true);return} // Native gray rows can use the source sequence too.
        val label=notice.getString("text");val items=notice.getJSONArray("items").toString()
        val account=shell.currentAccount();require(account.matches(Regex("[0-9]{5,20}")))
        val root=shell.moduleDirectory().canonicalPath
        val type=number(record,"chatType").toInt();val peer=h.get(record,"peerUid").toString()
        val source=number(record,"msgId");val seq=number(record,"msgSeq");val time=number(record,"msgTime");val client=number(record,"clientSeq")
        require(type in setOf(1,2,4) && RecallPayload.identity(peer).isNotEmpty() && source!=0L && seq>0 && time>0 && client>=0 && client<Long.MAX_VALUE && label.isNotBlank() && label.length<=2048)
        val key="$type:$peer:$source:$seq";val pendingKey="$root:$account:$key"
        synchronized(pending) {
            pending[pendingKey]?.let { if(it.size<32)it.add(complete)else complete(false);return }
            if(pending.size>=64) { complete(false);return }
            pending[pendingKey]=arrayListOf(complete)
        }
        worker.execute {
            var stored=false
            try { stored=insert(account,root,key,type,peer,seq,client,time,label,items,create) }
            catch(_:Throwable) { /* An uncertain result keeps its durable claim for reconciliation. */ }
            finally {
                val callbacks=synchronized(pending) { pending.remove(pendingKey)?.toList() ?: emptyList() }
                callbacks.forEach { runCatching { it(stored) } }
            }
        }
    }
    private fun insert(account:String,root:String,key:String,type:Int,peer:String,seq:Long,client:Long,time:Long,label:String,items:String,create:Boolean):Boolean {
        guard(account,root);load(account,root)
        var entry=index.optJSONObject(key)
        if(entry?.optString("state")=="stored")return true
        if(entry?.optString("state")=="failed" || entry==null && !create)return false
        val service=h.invoke(h.invoke(host.runtime(),"getRuntimeService",h.type("com.tencent.qqnt.kernel.api.IKernelService"),"")!!,"getMsgService")!!
        val contact=host.contact(type,peer,"")
        if(entry==null) {
            require(index.length()<4096)
            val generate=h.method(service.javaClass,"",java.lang.Long::class.java,Int::class.javaPrimitiveType)
            val id=(h.call(generate,service,type) as Number).toLong();require(id!=0L)
            entry=JSONObject().put("id",id).put("state","claimed")
            index.put(key,entry)
            try { save() } catch(error:Throwable) { index.remove(key);throw error } // Claim reaches disk before the host mutation.
        } else {
            val query=h.method(service.javaClass,"getMsgsByMsgId",Void.TYPE,contact.javaClass,ArrayList::class.java,h.type("com.tencent.qqnt.kernel.nativeinterface.IMsgOperateCallback"))
            val done=CountDownLatch(1);var code=-1;var rows:List<*>?=null
            val cb=h.proxy(h.parameters(query).last()) { name,args->if(name=="onResult") { code=(args[0] as Number).toInt();rows=args.getOrNull(2) as? List<*>;done.countDown() };null }
            guard(account,root);h.call(query,service,contact,arrayListOf(entry.getLong("id")),cb)
            check(done.await(5,TimeUnit.SECONDS) && code==0 && rows!=null);guard(account,root)
            if(rows!!.any { it!=null && number(it,"msgId")==entry.getLong("id") }) { entry.put("state","stored");save();return true }
            if(!create)return false
        }
        guard(account,root)
        val elementType=h.type("com.tencent.qqnt.kernelpublic.nativeinterface.JsonGrayElement")
        val infoType=h.type("com.tencent.qqnt.kernel.nativeinterface.JsonGrayMsgInfo")
        val callbackType=h.type("com.tencent.qqnt.kernel.nativeinterface.IAddJsonGrayTipMsgCallback")
        val element=h.create(h.constructor(elementType));h.set(element,"busiId",1009L)
        h.set(element,"jsonStr",JSONObject().put("align","center").put("liteboxRecall",key).put("items",JSONArray(items)).toString())
        h.set(element,"recentAbstract",label);h.set(element,"isServer",false)
        val id=entry.getLong("id")
        val info=h.create(h.constructor(infoType,Long::class.javaPrimitiveType,Long::class.javaPrimitiveType,Long::class.javaPrimitiveType,Long::class.javaPrimitiveType,Long::class.javaPrimitiveType),id,seq,client+1,time,0L)
        // The wrapper's obfuscated method name changes; the complete signature does not.
        val add=h.method(service.javaClass,"",Void.TYPE,contact.javaClass,elementType,infoType,Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType,callbackType)
        val done=CountDownLatch(1);var code=-1;var inserted=0L
        val cb=h.proxy(callbackType) { name,args->if(name=="onResult") { code=(args[0] as Number).toInt();inserted=(args[1] as Number).toLong();done.countDown() };null }
        guard(account,root);h.call(add,service,contact,element,info,true,false,cb)
        check(done.await(5,TimeUnit.SECONDS));guard(account,root)
        check(code!=0 || inserted!=0L)
        entry.put("state",if(code==0)"stored" else "failed")
        if(code==0 && inserted!=0L)entry.put("id",inserted)
        save()
        return code==0
    }
}
