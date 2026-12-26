package cn.lzlnb.litebox.engine

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.LinearLayout
import java.lang.ref.WeakReference
import org.json.JSONObject

internal class RecallFeatures(private val engine:BusinessEngine) {
    private val h=engine.utils
    private val shell=engine.shell
    private val id="message.messageRevoke"
    private val recalls=object:LinkedHashMap<String,JSONObject>() { override fun removeEldestEntry(entry:MutableMap.MutableEntry<String,JSONObject>?)=size>4096 }
    private val names=RecallNames(engine)
    private val localTips=RecallLocalTips(engine)
    private val host=HostServices(shell) { check(shell.sessionActive() && engine.enabled(id)) }
    private class Binding(row:ViewGroup,column:LinearLayout,val signature:String,val recall:JSONObject,val notice:JSONObject,val outgoing:Boolean,val config:JSONObject,val account:String,val root:String,val group:String) {
        val owner=WeakReference(row)
        val column=WeakReference(column)
        var label:WeakReference<TextView>?=null
        var result=-1
    }
    private val bindings=java.util.WeakHashMap<ViewGroup,Binding>()
    @Volatile private var journalScope=""
    private val waitingRows=java.util.WeakHashMap<ViewGroup,()->Unit>()
    private var loading=false
    private var journal:android.util.AtomicFile?=null
    private val writer=java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r->Thread(r,"LiteBox-RecallLog").apply { isDaemon=true } }
    private var scheduled=false
    private val writes=LinkedHashMap<String,Pair<android.util.AtomicFile,String>>()
    private fun clear(row:ViewGroup) {
        bindings.remove(row)?.label?.get()?.let { (it.parent as? ViewGroup)?.removeView(it) }
    }
    private fun showBadge(binding:Binding) {
        val column=binding.column.get() ?: return
        if(binding.label?.get()?.parent===column)return
        binding.label=RecallBadge.attach(column,binding.notice.getString("text"),binding.outgoing,binding.config)?.let { label->
            val uin=RecallPayload.identity(binding.notice.optString("uin")).takeIf { it.all(Char::isDigit) }.orEmpty()
            if(uin.isNotEmpty())label.setOnClickListener { runCatching {
                check(bindings[binding.owner.get()]===binding && label.parent===column && shell.sessionActive() && engine.enabled(id) && shell.currentAccount()==binding.account && shell.moduleDirectory().canonicalPath==binding.root)
                val activity=host.activity() ?: return@runCatching
                val uri=android.net.Uri.Builder().scheme("mqqapi").authority("card").appendPath("show_pslcard")
                    .appendQueryParameter("src_type","internal").appendQueryParameter("version","1").appendQueryParameter("uin",uin)
                if(binding.group.isNotEmpty())uri.appendQueryParameter("card_type","troopmemberfromhb").appendQueryParameter("troopuin",binding.group)
                else uri.appendQueryParameter("source","sharecard")
                activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,uri.build()).setPackage(shell.hostPackage()))
            } }
            WeakReference(label)
        }
    }
    private fun validAccount(account:String)=account.length in 5..20 && account.all { it in '0'..'9' }
    private fun loadJournal()=synchronized(recalls) {
        val account=shell.currentAccount();if(!validAccount(account))return@synchronized
        val root=shell.moduleDirectory();val scope=root.path+":"+account
        if(scope==journalScope)return@synchronized
        journalScope="";recalls.clear();journal=android.util.AtomicFile(java.io.File(root,"records/recalls-$account.json"))
        runCatching {
            val data=journal!!.readFully();require(data.size<=1024*1024)
            val entries=JSONObject(data.toString(Charsets.UTF_8));require(entries.length()<=4096)
            entries.keys().forEach { key->if(key.startsWith("$account:") && key.length<=180)RecallPayload.stored(entries.get(key))?.let { recalls[key]=it } }
        }
        journalScope=scope
    }
    // Only the main thread manages waiters. A recycled row replaces its previous retry.
    private fun awaitJournal(row:ViewGroup,retry:()->Unit) {
        waitingRows[row]=retry
        if(loading)return
        loading=true
        writer.execute {
            val ready=runCatching {
                if(!engine.enabled(id))false else { loadJournal();true }
            }.getOrDefault(false)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                loading=false
                val pending=waitingRows.values.toList()
                waitingRows.clear()
                if(ready && shell.sessionActive())pending.forEach { retry->runCatching { retry() } }
            }
        }
    }
    private fun saveJournal()=synchronized(recalls) {
        val file=journal ?: return@synchronized
        val json=JSONObject();var bytes=2
        recalls.forEach { (key,value)->json.put(key,value);bytes+=JSONObject.quote(key).toByteArray(Charsets.UTF_8).size+value.toString().toByteArray(Charsets.UTF_8).size+2 }
        // Keep the journal readable under the same bound even with long UID keys.
        val keys=json.keys().asSequence().toList().iterator()
        while(bytes>1024*1024 && keys.hasNext()) { val key=keys.next();bytes-=JSONObject.quote(key).toByteArray(Charsets.UTF_8).size+json.get(key).toString().toByteArray(Charsets.UTF_8).size+2;json.remove(key) }
        writes[file.baseFile.path]=file to json.toString()
        if(scheduled)return@synchronized;scheduled=true
        writer.schedule({
            val batch=synchronized(recalls) { scheduled=false;writes.values.toList().also { writes.clear() } }
            for((target,data) in batch)runCatching { val stream=target.startWrite();try{stream.write(data.toByteArray());target.finishWrite(stream)}catch(e:Throwable){target.failWrite(stream);throw e} }
        },500,java.util.concurrent.TimeUnit.MILLISECONDS)
    }
    fun install()=engine.install(id) {
        val push=h.unique(h.named(h.type("com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession\$CppProxy"),"onMsfPush").filter { h.parameters(it).let { p->p.size>=2 && p[0]==String::class.java && p[1]==ByteArray::class.java } })
        engine.hook(id,push) { call ->
            if(call.arguments()[0]!="trpc.msg.olpush.OlPushService.MsgPush")return@hook
            val original=call.arguments()[1] as? ByteArray ?: return@hook
            // Unknown payloads are left untouched; malformed network data must not disable the hook.
            runCatching {
                val bytes=if(original.size>=4 && java.nio.ByteBuffer.wrap(original).int==original.size) original.copyOfRange(4,original.size) else original;val events=RecallPayload.events(bytes)
                if(events.isEmpty())return@runCatching
                val modified=ProtoWire.replace(bytes,listOf(1,2,2),1)
                loadJournal()
                val account=shell.currentAccount();require(validAccount(account))
                synchronized(recalls) {
                    require(journalScope.endsWith(":"+account) && shell.currentAccount()==account)
                    var changed=false
                    for(event in events) {
                        val key=account+":"+event.peer+":"+event.seq
                        val existing=recalls[key]
                        val presentation=if(existing!=null)existing.optString("presentation","badge") else engine.options[id]?.optString("mode","badge") ?: "badge"
                        event.record.put("presentation",if(presentation=="local")"local" else "badge")
                        if(recalls[key]?.toString()!=event.record.toString()){recalls[key]=event.record;changed=true}
                    }
                    if(changed)saveJournal()
                }
                call.arguments()[1]=if(bytes.size==original.size)modified else java.nio.ByteBuffer.allocate(modified.size+4).putInt(modified.size+4).put(modified).array()
            }
        }
        val c=h.type("com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB")
        // 9.1.70 exposes handleUIState only as a synthetic bridge; hook the
        // concrete typed state handler so bridge filtering cannot lose it.
        val bind=runCatching { h.unique(h.named(c,"handleUIState").filter { h.returns(it)==Void.TYPE && h.parameters(it).size==1 }) }
            .getOrElse { h.method(c,"",Void.TYPE,h.type("com.tencent.qqnt.aio.holder.IMsgItemMviUIState")) }
        val item=h.fieldOfType(c,h.type("com.tencent.mobileqq.aio.msg.AIOMsgItem"))
        // QQ stores several View fields along the holder hierarchy; its accessor owns the host view.
        val view=HostUiMethods.hostView(h,c)
        // Resolve the content component by return type: QQ changes its accessor name.
        // Its host is the vertical content column, separate from avatar/name/time.
        val content=h.type("com.tencent.mobileqq.aio.msglist.holder.component.BaseContentComponent")
        val contentOf=h.method(c,"",content)
        val contentView=HostUiMethods.hostView(h,content)
        // Reuse a stable footer on repeated state notifications. Only recycling,
        // changed settings/recall identity, or disabling removes an existing view.
        fun render(holder:Any):Unit { runCatching {
            val container=h.call(view,holder) as? ViewGroup ?: return@runCatching
            waitingRows.remove(container)
            if(!engine.earlyConfigured(id)){clear(container);return@runCatching}
            val account=shell.currentAccount()
            if(!validAccount(account)){clear(container);return@runCatching}
            val directory=shell.moduleDirectory()
            val scope=directory.path+":"+account
            if(scope!=journalScope) {
                clear(container)
                if(!engine.enabled(id))return@runCatching
                val owner=WeakReference(holder)
                awaitJournal(container) { owner.get()?.let { current->
                    val row=h.call(view,current) as? ViewGroup
                    if(row?.isAttachedToWindow==true && shell.sessionActive())render(current)
                } }
                return@runCatching
            }
            val record=h.invoke(h.read(item,holder),"getMsgRecord")
            if(record==null){clear(container);return@runCatching}
            val key=account+":"+h.get(record,"peerUid")+":"+h.get(record,"msgSeq")
            val recall=synchronized(recalls) { if(journalScope==scope)recalls[key] else null }
            if(recall==null || !engine.enabled(id) || !localTips.original(record)){clear(container);return@runCatching}
            val config=JSONObject((engine.options[id] ?: JSONObject()).toString()).also { it.remove("mode") }
            val column=h.call(contentView,h.call(contentOf,holder)) as? LinearLayout
            if(column==null){clear(container);return@runCatching}
            val root=directory.canonicalPath
            val settings=config.toString()
            val signature="$root:$key:${h.get(record,"chatType")}:${h.get(record,"msgId")}:$settings"
            val previous=bindings[container]
            if(previous!=null && previous.signature==signature && previous.recall===recall && previous.column.get()===column) {
                if(previous.result==0)showBadge(previous)
                return@runCatching
            }
            clear(container)
            val outgoing=runCatching { h.get(record,"senderUin").toString()==account }.getOrDefault(false)
            val binding=Binding(container,column,signature,recall,names.notice(recall,record),outgoing,config,account,root,if(recall.optBoolean("group"))RecallPayload.identity(h.get(record,"peerUid").toString()).takeIf { it.all(Char::isDigit) }.orEmpty() else "")
            bindings[container]=binding
            // Resolve persistence once for this binding; repeated binds neither
            // queue more work nor remove/recreate the visible footer.
            val complete:(Boolean)->Unit={ stored->binding.owner.get()?.post { runCatching {
                val row=binding.owner.get()
                if(row!=null && bindings[row]===binding && engine.enabled(id) && shell.sessionActive() && shell.currentAccount()==account && shell.moduleDirectory().canonicalPath==root && JSONObject((engine.options[id] ?: JSONObject()).toString()).also { it.remove("mode") }.toString()==settings) {
                    binding.result=if(stored)1 else 0
                    if(!stored)showBadge(binding)
                }
            } };Unit }
            try { localTips.offer(record,binding.notice,recall.optString("presentation","badge")=="local",complete) } catch(_:Throwable) { complete(false) }
        } }
        h.hook(bind,null,{ call->render(call.receiver()) })
    }
}
