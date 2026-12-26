package cn.lzlnb.litebox.engine

import android.view.View
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.WeakHashMap

internal class MessageBindings(private val engine: BusinessEngine) {
    private val shell = engine.shell
    private val h = engine.utils
    private fun enabled(id: String) = engine.enabled(id)
    private val id = "profile.avatarFunction"
    private val poking = ThreadLocal<Boolean>()
    private val selected = java.util.concurrent.ConcurrentHashMap<String,File>()
    @Volatile private var composingFor = ""
    @Volatile var composeReady = false
        private set
    val voice = GroupVoice(shell)

    private fun optional(name: String, action: () -> Unit): Boolean {
        h.begin()
        return try { action(); h.commit(); true }
        catch (error: Throwable) { h.rollback(); engine.diagnostic(name,"此入口不可用",error); false }
    }
    fun install() {
        val click = optional("avatar.click", ::installClick)
        val double = optional("avatar.double", ::installDouble)
        val gray = optional("avatar.gray", ::installGray)
        engine.adapterStatus(id,click || double || gray)
        optional("avatar.compose", ::installCompose)
        optional("message.edit", ::installText)
        optional("message.voice", voice::install)
    }
    fun open(record: Any, avatar: Boolean, account: String) {
        val target = MessageTarget(engine,record,avatar,account)
        target.checkCurrent()
        checkNotNull(engine.openMessage)(target)
    }
    private fun show(record: Any) = open(record,true,shell.currentAccount())
    fun poke(host: HostServices, record: Any) {
        poking.set(true)
        try { host.poke(record) } finally { poking.remove() }
    }
    private fun active(trigger: String): Boolean {
        if (!engine.earlyConfigured(id) || !shell.sessionActive()) return false
        return engine.options[id]?.optBoolean(trigger,true) == true
    }
    private fun context() = shell.currentAccount() + ":" + shell.moduleDirectory().path
    private fun composing() = composeReady && enabled(id) && composingFor == context()
    fun toggleCompose(): Boolean {
        selected.clear()
        composingFor = if (composing()) "" else context()
        return composing()
    }
    fun draft(account: String, record: Any): String? = textKey(account,record)?.let(edits::get)
    fun edit(account: String, record: Any, text: String): Boolean {
        val redraw = checkNotNull(redrawText) { "当前版本未适配修改文本" }
        val key = checkNotNull(textKey(account,record)) { "消息尚未就绪" }
        require(text.length <= 10000) { "文本不能超过 10000 字" }
        if (text.isEmpty()) edits.remove(key) else edits[key] = text
        return redraw(key)
    }
    private data class TextKey(val account:String,val root:File,val chatType:Int,val peer:String,val id:Long,val sequence:Long)
    private val edits=java.util.Collections.synchronizedMap(object:LinkedHashMap<TextKey,String>() {
        override fun removeEldestEntry(entry:MutableMap.MutableEntry<TextKey,String>?)=size>256
    })
    private class TextBinding(val key:TextKey,item:Any) { val item=WeakReference(item) }
    @Volatile private var redrawText:((TextKey)->Boolean)?=null
    private fun textKey(account:String,record:Any):TextKey? {
        val peer=(h.get(record,"peerUid") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val id=(h.get(record,"msgId") as Number).toLong()
        val sequence=if(id==0L)(h.get(record,"msgSeq") as Number).toLong() else 0L
        if(id==0L && sequence<=0L)return null
        return TextKey(account,shell.moduleDirectory(),(h.get(record,"chatType") as Number).toInt(),peer,id,sequence)
    }

    private fun installText() {
        val owner=h.type("com.tencent.mobileqq.aio.msg.TextMsgContent")
        val item=h.type("com.tencent.mobileqq.aio.msg.AIOMsgItem")
        val recordOf=h.unique(h.named(item,"getMsgRecord").filter { h.parameters(it).isEmpty() })
        // The bubble receives the final text after QQ chooses between several formatted versions.
        val render=h.unique(h.named(owner,"").filter {
            val p=h.parameters(it)
            !Modifier.isStatic(h.modifiers(it)) && h.returns(it)==Void.TYPE && p.size==4 &&
                item.isAssignableFrom(p[0]) && p[1]==Float::class.javaPrimitiveType &&
                p[2]==CharSequence::class.java && p[3]==android.graphics.drawable.Drawable::class.java
        })
        val textItem=h.parameters(render)[0]
        val bind=h.unique(h.invoking("com.tencent.mobileqq.aio.msg",render).filter {
            h.owner(it)==owner && !Modifier.isStatic(h.modifiers(it)) && h.returns(it)==Void.TYPE &&
                h.parameters(it).contentEquals(arrayOf(textItem))
        })
        // Views and message items are owned by the host. A recycled bubble replaces its previous binding.
        val bindings=WeakHashMap<Any,TextBinding>()
        h.hook(render,{ call->
            val content=call.receiver() ?: return@hook
            synchronized(bindings) { bindings.remove(content) }
            if (!enabled("message.longPressMessage")) return@hook
            val current=call.arguments()[0] ?: return@hook
            val account=shell.currentAccount()
            if(account.isEmpty())return@hook
            val record=h.call(recordOf,current) ?: return@hook
            val key=textKey(account,record) ?: return@hook
            synchronized(bindings) { bindings[content]=TextBinding(key,current) }
            val value=edits[key] ?: return@hook
            if(enabled("message.longPressMessage"))
                call.arguments()[2]=value
        },null)
        runCatching { h.deoptimize(bind) }
        redrawText={ key->
            // Re-enter QQ's binder so clearing restores the original spans, font and links.
            val rows=synchronized(bindings) { bindings.filterValues { it.key==key } }
            var refreshed=false
            for((content,row) in rows) {
                val current=row.item.get() ?: continue
                runCatching {
                    val record=h.call(recordOf,current) ?: return@runCatching
                    if(textKey(key.account,record)!=key || synchronized(bindings) { bindings[content]!==row })return@runCatching
                    h.call(bind,content,current)
                    val rebound=synchronized(bindings) { bindings[content] }
                    if(rebound!==row && rebound?.key==key)refreshed=true
                }
            }
            refreshed
        }
    }
    private fun linkedGray(view:View?,event:android.view.MotionEvent?=null):Boolean {
        val text=(view as? android.widget.TextView)?.text as? android.text.Spanned ?: return false
        val links=text.getSpans(0,text.length,android.text.style.ClickableSpan::class.java)
        if(links.isEmpty())return false
        if(event==null)return true
        val layout=view.layout ?: return true
        val x=(event.x-view.totalPaddingLeft+view.scrollX).toInt()
        val y=(event.y-view.totalPaddingTop+view.scrollY).toInt()
        val clip=android.graphics.Region(0,0,layout.width,layout.height)
        val path=android.graphics.Path()
        val region=android.graphics.Region()
        return links.any { link->
            path.reset()
            layout.getSelectionPath(text.getSpanStart(link),text.getSpanEnd(link),path)
            region.setPath(path,clip)
            region.contains(x,y)
        }
    }
    private fun installClick() {
        val component=h.type("com.tencent.mobileqq.aio.msglist.holder.component.avatar.AIOAvatarContentComponent")
        val itemType=h.type("com.tencent.mobileqq.aio.msg.AIOMsgItem")
        // The scope also contains an accessibility binder with void(View). Anchor
        // the profile-click dispatcher, then filter its (component, View) shape.
        val anchored=h.findStrings("com.tencent.mobileqq.aio.msglist.holder.component.avatar","touin").filter {
            h.owner(it)==component && h.returns(it)==Void.TYPE && h.parameters(it).contentEquals(arrayOf(component,View::class.java))
        }
        // 9.1.70 has no touin literal: its concrete listener captures the
        // component. The other void(View) candidate is not this listener.
        val listener=anchored.isEmpty()
        val method=if(!listener)h.unique(anchored) else h.unique(h.findSignature("com.tencent.mobileqq.aio.msglist.holder.component.avatar",Void.TYPE,View::class.java).filter {
            View.OnClickListener::class.java.isAssignableFrom(h.owner(it)) && h.fieldsOfType(h.owner(it),component).size==1
        })
        val captured=if(listener)h.fieldOfType(h.owner(method),component) else null
        val item=h.fieldOfType(component,itemType)
        h.hook(method,{ call->
            if (!active("djtx")) return@hook
            runCatching {
                val owner=if(captured!=null)h.read(captured,call.receiver()) else call.arguments()[0]
                val record=h.invoke(h.read(item,owner),"getMsgRecord")!!
                if(active("djtx")) { show(record);call.result(null) }
            }.onFailure { engine.diagnostic("avatar","打开头像菜单失败",it) }
        },null)
    }
    private fun installDouble() {
        val type=h.type("com.tencent.qqnt.aio.adapter.api.impl.PaiYiPaiApiImpl")
        val method=h.unique(h.named(type,"sendDoubleClickReq").filter { h.parameters(it).firstOrNull()?.name=="com.tencent.qqnt.kernel.nativeinterface.MsgRecord" && h.returns(it)==Void.TYPE })
        h.hook(method,{ call->if(active("sjtx") && poking.get()!=true)runCatching { show(call.arguments()[0]);call.result(null) } },null)
    }
    private fun installGray() {
        val type=h.type("com.tencent.mobileqq.aio.msglist.holder.component.graptips.common.CommonGrayTipsComponent")
        val record=h.type("com.tencent.mobileqq.aio.msg.GrayTipsMsgItem")
        val getters=h.named(type,"").filter { h.parameters(it).isEmpty() && h.returns(it)==h.type("com.tencent.qqnt.aio.widget.AIOMsgTextView") }
        // 9.1.70 has a public forwarding getter and a private lazy getter;
        // later releases keep only the private getter.
        val publicGetters=getters.filter { java.lang.reflect.Modifier.isPublic(h.modifiers(it)) }
        val getter=h.unique(publicGetters.ifEmpty { getters })
        val bind=h.unique(h.findStrings("com.tencent.mobileqq.aio.msglist.holder.component.graptips.common","msgItem","payloads").filter { h.owner(it)==type && h.returns(it)==Void.TYPE })
        // Wrap only bound gray-tip views. A hook on View.dispatchTouchEvent ran for
        // every touched view in QQ, including every move while scrolling the chat.
        val bound=java.util.WeakHashMap<View,java.lang.ref.WeakReference<GrayGesture>>()
        val field=h.fieldsOfType(type,record).singleOrNull()
        h.hook(bind,null,{ call->
            val view=h.call(getter,call.receiver()) as? View ?: return@hook
            val item=call.arguments().firstOrNull(record::isInstance) ?: field?.let { h.read(it,call.receiver()) }
            val listeners=h.get(view,"mListenerInfo")
            val touch=listeners?.let { h.get(it,"mOnTouchListener") as? View.OnTouchListener }
            val click=listeners?.let { h.get(it,"mOnClickListener") as? View.OnClickListener }
            val binding=bound[view]?.get() ?: GrayGesture().also { bound[view]=java.lang.ref.WeakReference(it) }
            if(touch!==binding)binding.touch=touch
            if(click!==binding)binding.click=click
            binding.record=java.lang.ref.WeakReference(item);binding.pressed=false
            val clickable=view.isClickable
            view.setOnTouchListener(binding);view.setOnClickListener(binding)
            // setOnClickListener makes a non-clickable host view clickable.
            // Our touch listener handles enabled gray tips without changing that flag.
            view.isClickable=clickable
        })
    }
    private inner class GrayGesture:View.OnTouchListener,View.OnClickListener {
        var record=java.lang.ref.WeakReference<Any>(null)
        var touch:View.OnTouchListener?=null
        var click:View.OnClickListener?=null
        var pressed=false
        private var moved=false
        private var x=0f
        private var y=0f
        private fun show(item:Any) { runCatching { this@MessageBindings.show(h.invoke(item,"getMsgRecord")!!) }.onFailure { engine.diagnostic("avatar","打开灰字菜单失败",it) } }
        override fun onClick(view:View) {
            val item=record.get()
            if(item!=null && active("hzdj") && !linkedGray(view))show(item) else click?.onClick(view)
        }
        override fun onTouch(view:View,event:android.view.MotionEvent):Boolean {
            val item=record.get()
            if(item==null || !active("hzdj")) { pressed=false;return touch?.onTouch(view,event) ?: false }
            if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN) {
                pressed=!linkedGray(view,event);moved=false;x=event.x;y=event.y
            }
            if(!pressed)return touch?.onTouch(view,event) ?: false
            val slop=android.view.ViewConfiguration.get(view.context).scaledTouchSlop
            if(kotlin.math.abs(event.x-x)>slop || kotlin.math.abs(event.y-y)>slop || event.pointerCount>1)moved=true
            if(event.actionMasked==android.view.MotionEvent.ACTION_UP || event.actionMasked==android.view.MotionEvent.ACTION_CANCEL) {
                pressed=false
                if(event.actionMasked==android.view.MotionEvent.ACTION_UP && !moved && !linkedGray(view,event)) {
                    // A link elsewhere in this label must not receive this tap.
                    if (linkedGray(view)) show(item) else view.performClick()
                }
            }
            return true
        }
    }
    private fun installCompose() {
        val type=h.type("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService\$CppProxy")
        val send=h.unique(h.named(type,"sendMsg").filter { h.parameters(it).let { p->p.size>=3 && List::class.java.isAssignableFrom(p[2]) } })
        h.hook(send,{ call->if(composing())runCatching {
            val target=call.arguments()[1] ?: return@runCatching
            fun sameChat():Boolean {
                val current=engine.scriptEvents?.currentChat() ?: return false
                return h.get(target,"chatType")==h.get(current,"chatType") && h.get(target,"peerUid")==h.get(current,"peerUid")
            }
            if(!sameChat())return@runCatching
            val original=call.arguments()[2] as? List<*> ?: return@runCatching
            val host=HostServices(shell) { check(composing() && shell.currentAccount().isNotBlank()) }
            if(original.size==1 && original[0]!=null && (h.get(original[0],"elementType") as Number).toInt()==2) {
                val pic=h.get(original[0],"picElement") ?: return@runCatching
                val path=h.get(pic,"sourcePath").toString();require(java.io.File(path).isFile && ']' !in path && '\n' !in path && '\r' !in path)
                val edit=host.edit() ?: return@runCatching
                if(!edit.isAttachedToWindow || !edit.isShown)return@runCatching
                val account=shell.currentAccount();val captured=context()
                val insert=Runnable { if(composing() && context()==captured && shell.currentAccount()==account && sameChat() && host.edit()===edit) {
                    val start=edit.selectionStart.coerceIn(0,edit.text.length)
                    val end=edit.selectionEnd.coerceIn(start,edit.text.length)
                    selected[path] = File(path)
                    edit.text.replace(start,end,"[pic=$path]")
                } }
                if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()) { insert.run();call.result(null) }
                else if(android.os.Handler(android.os.Looper.getMainLooper()).post(insert))call.result(null)
            } else {
                val replacement=ArrayList<Any>()
                for(item in original.filterNotNull()) {
                    val text=runCatching { h.get(item,"textElement") }.getOrNull()
                    if(text!=null && (h.get(text,"atType") as Number).toInt()==0 && h.get(text,"content").toString().contains("[pic="))replacement.addAll(host.compose(h.get(text,"content").toString(),selected)) else replacement.add(item)
                }
                if(replacement.size!=original.size || replacement.indices.any { replacement[it]!==original[it] })call.arguments()[2]=replacement
            }
        } },null)
        composeReady=true
    }
}
