package cn.lzlnb.litebox.engine

import android.view.View
import cn.lzlnb.litebox.api.HookAccess
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object HostUiMethods {
    // QQ changes the name of the recipient binder frequently. Never guess between two matches.
    fun recipientBinder(access:HookAccess,owner:Class<*>):Method = access.unique(access.named(owner,"").filter { method ->
        val params=access.parameters(method)
        access.returns(method)==Void.TYPE && !Modifier.isStatic(access.modifiers(method)) &&
            params.size==2 && params[0]==List::class.java && params[1]==List::class.java
    })

    fun titleClass(host:String)=if(host=="com.tencent.tim")"com.tencent.tim.aio.widget.TimAIOTitleRelativeLayout" else "com.tencent.mobileqq.aio.widget.AIOTitleRelativeLayout"
    fun panelBinder(access:HookAccess,owner:Class<*>):Method = access.unique(access.named(owner,"").filter { method ->
        val parameters=access.parameters(method)
        access.returns(method)==Void.TYPE && access.modifiers(method) and Modifier.STATIC==0 &&
            access.modifiers(method) and Modifier.PUBLIC!=0 &&
            parameters.size==2 && parameters[1]==Int::class.javaPrimitiveType &&
            runCatching { access.fieldType(access.field(parameters[0],"itemView"))==View::class.java }.getOrDefault(false)
    })

    fun hostView(access:HookAccess,owner:Class<*>):Method {
        try { return access.method(owner,"getHostView",View::class.java) }
        catch(_:NoSuchMethodException) { }
        var current:Class<*>?=owner
        while(current!=null && current!=Any::class.java) {
            val type=current
            val candidates=runCatching { access.named(type,"") }.getOrDefault(emptyList()).filter {
                access.returns(it)==View::class.java && access.parameters(it).isEmpty() &&
                    access.modifiers(it) and (Modifier.STATIC or Modifier.ABSTRACT)==0
            }
            if(candidates.size==1)return candidates.single()
            current=current.superclass
        }
        throw NoSuchMethodException("Host view accessor unavailable: ${owner.name}")
    }
}
