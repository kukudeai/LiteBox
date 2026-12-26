package cn.lzlnb.litebox.engine

import android.content.Context
import android.widget.EditText
import org.json.JSONObject
import cn.lzlnb.litebox.api.ShellRuntime

internal class ChatTools(private val engine: BusinessEngine) {
    private val h=engine.utils
    private val shell=engine.shell
    private val bool=Boolean::class.javaPrimitiveType!!
    private val long=Long::class.javaPrimitiveType!!
    private fun config(id:String)=engine.options[id] ?: JSONObject()
    private fun named(owner:String,name:String)=h.unique(h.named(h.type(owner),name))
    private fun constant(id:String,owner:String,name:String,value:Boolean)=engine.install(id) {
        val m=h.unique(h.named(h.type(owner),name).filter { h.returns(it)==bool })
        engine.hook(id,m) { it.result(value) }
    }
    fun install() {
        constant("ui.oldSettings","com.tencent.mobileqq.setting.api.impl.SettingApiImpl","needUseNewStyle",false)
        val sidebar=runCatching {
            h.method(h.type("com.tencent.mobileqq.qqsettingme.QQSettingMe"),"",h.type("com.tencent.mobileqq.qqsettingme.BaseQQSettingMeView"),bool)
        }.getOrNull()
        if(sidebar==null)engine.markUnsupported("ui.oldSidebar","当前 QQ 已移除旧版侧边栏入口，无法恢复")
        else engine.install("ui.oldSidebar") { engine.hook("ui.oldSidebar",sidebar) { it.arguments()[0]=false } }
        engine.install("profile.editboxTip") {
            val m=h.method(android.widget.TextView::class.java,"onAttachedToWindow",Void.TYPE)
            engine.hook("profile.editboxTip",m,true,matches={ it.receiver() is EditText }) {
                val view=it.receiver() as? EditText ?: return@hook
                val id=view.resources.getIdentifier("input","id",shell.hostPackage())
                if(id!=0 && view.id==id)view.hint=engine.options["profile.editboxTip"]?.optString("bjkts","") ?: ""
            }
        }
        engine.install("message.charAntiStutter") {
            // Sanitize before TextView shapes the text; no Unicode string expansion or post-layout fix.
            val c=h.type("com.tencent.qqnt.aio.widget.AIOMsgTextView")
            val m=h.method(android.widget.TextView::class.java,"setText",Void.TYPE,CharSequence::class.java,android.widget.TextView.BufferType::class.java)
            engine.hook("message.charAntiStutter",m,matches={ call ->
                val text=call.arguments()[0] as? CharSequence
                text!=null && text.length>=500 && c.isInstance(call.receiver()) && text.any { it.code in 0x600..0x6ff }
            }) { call->call.arguments()[0]="[该消息可能为卡屏]" }
        }
        engine.install("profile.customHomeLevel") {
            val m=named("com.tencent.mobileqq.profilecard.processor.DefaultProfileBusinessProcessor","onProcessProfileCard")
            require(h.parameters(m).size>=2)
            engine.hook("profile.customHomeLevel",m,true) { call ->
                val card=call.arguments()[1] ?: return@hook
                if(h.get(card,"uin").toString()==shell.currentAccount())config("profile.customHomeLevel").optString("djxx").toIntOrNull()?.let { h.set(card,"iQQLevel",it) }
            }
        }

        originalImage()
        downloads()
        menu()
        engine.install("ui.chatBarPurify") { installShortcutPurify(h) }
    }

    private fun menu() = engine.install("message.longPressMessage") {
            val c=h.type("com.tencent.qqnt.aio.menu.ui.QQCustomMenuExpandableLayout");val method=h.unique(h.named(c,"setMenu").filter { val p=h.parameters(it);p.size==1 || (p.size==2 && p[1]==android.view.View::class.java) });val itemType=h.type("com.tencent.mobileqq.aio.msg.AIOMsgItem")
            // Discovery runs on the worker. Do not make the first long press pay
            // for loading the class converter and generating its host adapter.
            runCatching { h.prepareScriptMenu() }
            h.hook(method, { call ->
                val tools = engine.enabled("message.longPressMessage")
                val scripts = engine.scriptEvents?.takeIf { it.hasMessageMenu() }
                if (!tools && scripts == null) return@hook
                val model=call.arguments()[0];val field=h.fieldOfType(model.javaClass,List::class.java)
                val original=h.read(field,model) as List<*>
                // QQ casts this List field back to CopyOnWriteArrayList in the menu model.
                val replacement:MutableList<Any> = when(original.javaClass) {
                    java.util.concurrent.CopyOnWriteArrayList::class.java -> java.util.concurrent.CopyOnWriteArrayList()
                    ArrayList::class.java -> ArrayList()
                    else -> return@hook
                }
                val list=original.filterNotNull().filterNot { h.isScriptMenuItem(it) }
                if(list.isNotEmpty()) {
                    val template=list[0];val item=h.read(h.fieldOfType(template.javaClass,itemType),template);val record=h.invoke(item,"getMsgRecord")!!
                    val account=shell.currentAccount()
                    if (account.isBlank()) return@hook
                    if (tools) {
                        val itemAction=h.scriptMenuItem(template,item,"消息工具",66779) {
                            if (engine.enabled("message.longPressMessage") && shell.currentAccount() == account)
                                engine.messages.open(record, false, account)
                        }
                        replacement.add(itemAction)
                    }
                    if (scripts != null) replacement.add(h.scriptMenuItem(template,item,"脚本菜单",66778) {
                        if (shell.currentAccount() == account && scripts.hasMessageMenu()) scripts.openMenu(record)
                    })
                    replacement.addAll(list)
                    h.write(field,model,replacement)
                }
            },null)
    }
    private fun installShortcutPurify(h:cn.lzlnb.litebox.api.HookAccess) {
        val binders=shortcutBinders(h,h.type("com.tencent.qqnt.aio.shortcutbar.PanelIconLinearLayout"))
        val saved=java.util.WeakHashMap<android.view.View,Triple<Int,Int,Float>>()
        val before=ShellRuntime.HookCallback { call->
            val panel=call.receiver() as? android.view.ViewGroup ?: return@HookCallback
            // Restore our previous override before QQ applies its current host state.
            for(i in 0 until panel.childCount) {
                val view=panel.getChildAt(i);val previous=saved.remove(view) ?: continue
                val params=view.layoutParams as? android.widget.LinearLayout.LayoutParams ?: continue
                view.visibility=previous.first;params.width=previous.second;params.weight=previous.third;view.layoutParams=params
            }
        }
        val after=ShellRuntime.HookCallback { call->
            if(call.error()!=null)return@HookCallback
            val panel=call.receiver() as? android.view.ViewGroup ?: return@HookCallback
            if(!engine.enabled("ui.chatBarPurify"))return@HookCallback
            val hidden=config("ui.chatBarPurify").optString("hiddenIds").split('|').mapNotNull { it.trim().toIntOrNull() }.toSet()
            // Both binder arg0 values are chatType. QQ puts each button ID on
            // the actual child tag, independently of chat type or its drawable.
            for(i in 0 until panel.childCount) {
                val view=panel.getChildAt(i);val id=view.tag as? Int ?: continue
                if(id !in hidden)continue
                val params=view.layoutParams as? android.widget.LinearLayout.LayoutParams ?: continue
                saved[view]=Triple(view.visibility,params.width,params.weight)
                view.visibility=android.view.View.GONE;params.width=0;params.weight=0f;view.layoutParams=params
            }
        }
        for(bind in binders)h.hook(bind,before,after)
    }
    private fun shortcutBinders(h:cn.lzlnb.litebox.api.HookAccess,owner:Class<*>):List<java.lang.reflect.Method> {
        val methods=h.named(owner,"").filter { m->
            val p=h.parameters(m)
            h.returns(m)==Void.TYPE && p.size in 2..3 && p[0]==Int::class.javaPrimitiveType && p[1]==String::class.java &&
                (p.size==2 || p[2].name.startsWith("com.tencent.qqnt.aio.shortcutbar."))
        }
        // QQ's three-argument render and two-argument update paths do not call
        // each other. Hook both, but require uniqueness within each ABI shape.
        if(methods.isEmpty())throw NoSuchMethodException("Shortcut render/update binder missing")
        return listOf(2,3).mapNotNull { count->methods.filter { h.parameters(it).size==count }.takeIf { it.isNotEmpty() }?.let { h.unique(it) } }
    }
    private fun originalImage()=engine.install("media.sendOriginalImage") {
        val id="media.sendOriginalImage";val c=h.type("com.tencent.mobileqq.aio.panel.photo.PhotoPanelVB")
        val api=h.type("com.tencent.mobileqq.aio.panel.photo.a")
        val select=h.method(api,"",Void.TYPE,bool)
        val bind=h.method(c,"bindViewAndData",Void.TYPE)
        val checked=h.unique(h.named(c,"").filter { method->
            h.returns(method)==Void.TYPE && (h.modifiers(method) and 8)!=0 && h.parameters(method).contentEquals(arrayOf(c,android.widget.CompoundButton::class.java,bool))
        })
        val syncing=ThreadLocal<Boolean>()
        fun selectOriginal(target:Any) {
            if(syncing.get()==true)return
            syncing.set(true);try { h.call(select,target,true) } finally { syncing.remove() }
        }
        engine.hook(id,h.method(c,"",bool)) { it.result(true) }
        // Keep the checkbox and QQ's own size/restriction callback consistent
        // with the existing forced-original send events. No send is triggered here.
        engine.hook(id,bind,true) { call->if(call.error()==null)selectOriginal(call.receiver()) }
        engine.hook(id,checked) { call->call.arguments()[2]=true;selectOriginal(call.arguments()[0]) }
        val media=h.type("com.tencent.qqnt.qbasealbum.model.LocalMediaInfo")
        val event=listOf("g","i").mapNotNull { name->runCatching { h.constructor(h.type("com.tencent.mobileqq.aio.panel.photo.$name\$h"),media,bool) }.getOrNull() }.single()
        engine.hook(id,event) { it.arguments()[1]=true }
        val toggle=h.constructor(h.type(h.owner(event).name.substringBeforeLast('$')+"\$g"),bool)
        engine.hook(id,toggle) { it.arguments()[0]=true }
    }
    private fun downloads()=engine.install("file.groupFileDownloadCount") {
        val id="file.groupFileDownloadCount"
        val info=h.owner(h.strings("com.tencent.mobileqq.troop.data","TroopFileInfo{TAG='TroopFileInfo"))
        // In 9.1.70 the marker lives in another helper on the same row holder.
        val owners=h.findStrings("com.tencent.mobileqq.troop","group_file_inner_reddot_tim").map { h.owner(it) }.distinct()
        val bind=h.unique(owners.mapNotNull { owner->runCatching { h.method(owner,"",Void.TYPE,long,Context::class.java,h.type("com.tencent.mobileqq.app.QQAppInterface"),bool) }.getOrNull() })
        val data=h.fieldOfType(h.owner(bind),info)
        // QQ declares these fields as TextView even when the inflated widget is
        // DatingCommentTextView; identify the size label from its current text.
        val texts=h.fieldsOfType(h.owner(bind),android.widget.TextView::class.java)+runCatching { h.fieldsOfType(h.owner(bind),h.type("com.tencent.mobileqq.dating.widget.DatingCommentTextView")) }.getOrDefault(emptyList())
        check(texts.isNotEmpty())
        val size=h.method(h.type("com.tencent.mobileqq.troop.utils.TroopFileUtils"),"",String::class.java,long)
        val api=runCatching { h.type("com.tencent.mobileqq.troop.file.api.impl.TroopFileApiImpl") }.getOrNull()
        if(api!=null)for(name in listOf("isInExpComposeTroopFileB","shouldJumpComposeTroopFile"))
            for(m in runCatching { h.named(api,name).filter { h.returns(it)==bool } }.getOrDefault(emptyList()))engine.hook(id,m) { it.result(false) }
        engine.hook(id,bind,true) { call ->
            val row=h.read(data,call.receiver()) ?: return@hook
            // QQ keeps these semantic labels even when its member names are obfuscated.
            fun number(key:String)=Regex("(?:^|[, {])"+Regex.escape(key)+"=['\"]?([0-9]+)").find(row.toString())?.groupValues?.get(1)?.toLongOrNull()
            val bytes=number("uint64_file_size") ?: return@hook;val count=number("uint32_download_times") ?: return@hook
            val label=h.call(size,null,bytes).toString();if(label.isBlank())return@hook
            val receiver=call.receiver()
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching {
                if(!engine.enabled(id) || h.read(data,receiver)!==row)return@runCatching
                val candidates=texts.mapNotNull { h.read(it,receiver) as? android.widget.TextView }.distinct().filter { it.text.toString().contains(label) }
                val view=candidates.singleOrNull() ?: return@runCatching
                val value=view.text;val match=Regex(Regex.escape(label)+"(?: · [0-9]+次下载)?").find(value) ?: return@runCatching
                view.text=android.text.SpannableStringBuilder(value).replace(match.range.first,match.range.last+1,"$label · ${count}次下载")
            } },50)
        }
    }
}
