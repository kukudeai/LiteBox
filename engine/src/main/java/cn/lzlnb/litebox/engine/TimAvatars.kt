package cn.lzlnb.litebox.engine

import android.os.Bundle
import java.lang.reflect.Method

internal class TimAvatars(private val engine:BusinessEngine) {
    private val access=engine.utils
    private val id="ui.timShowAvatar"
    private val properties=ThreadLocal<ArrayList<Any?>>()

    fun install() {
        val item=access.type("com.tencent.mobileqq.aio.msg.AIOMsgItem")
        val data=access.type("com.tencent.aio.data.a.a")
        val avatar=access.type("com.tencent.mobileqq.aio.msglist.holder.component.avatar.AIOAvatarContentComponent")
        val hidden=access.method(avatar,"s2",Boolean::class.javaPrimitiveType!!)
        val showSelf=access.method(avatar,"u2",Boolean::class.javaPrimitiveType!!)
        val visibility=access.method(avatar,"i2",Void.TYPE)
        val bind=access.method(avatar,"S1",Void.TYPE,Int::class.javaPrimitiveType!!,data,List::class.java)
        val single=access.strings("com.tencent.mobileqq.aio.msg","\$this\$isSingle")
        check(access.parameters(single).size==1 && access.returns(single)==Boolean::class.javaPrimitiveType)
        val group=access.parameters(single).single()
        val getProperty=access.unique(access.invoked("com.tencent.mobileqq.aio.msg",hidden).filter {
            access.parameters(it).contentEquals(arrayOf(item)) && !access.returns(it).isPrimitive
        })
        val getGroup=access.method(access.returns(getProperty),"",group)
        val singleGroup=access.constructor(group,Int::class.javaPrimitiveType!!,Int::class.javaPrimitiveType!!)
        val style=access.type("com.tencent.mobileqq.aio.msglist.holder.skin.TimBubbleStyle")
        val selectStyle=access.unique(access.findSignature("com.tencent.mobileqq.aio.utils",style,item))
        val singleStyle=access.getStatic(style,"STYLE_SINGLE_MSG_BUBBLE")
        val row=access.type("com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB")
        val rowBind=access.method(row,"",Void.TYPE,Int::class.javaPrimitiveType!!,data,List::class.java,Bundle::class.java)
        val boundaries=setOf(bind,rowBind)
        for(boundary in boundaries)access.hook(boundary,{ call ->
            val stack=properties.get() ?: ArrayList<Any?>().also(properties::set)
            stack.add(null)
            val message=call.arguments()[1]
            if(engine.enabled(id) && item.isInstance(message))stack[stack.lastIndex]=access.call(getProperty,null,message)
        },{
            properties.get()?.let { stack ->
                if(stack.isNotEmpty())stack.removeAt(stack.lastIndex)
                if(stack.isEmpty())properties.remove()
            }
        })
        engine.hook(id,hidden){it.result(false)}
        engine.hook(id,showSelf){it.result(true)}
        engine.hook(id,selectStyle){it.result(singleStyle)}
        engine.hook(id,getGroup){call ->
            if(properties.get()?.any { it===call.receiver() }==true)call.result(access.create(singleGroup,0,1))
        }
        val callers=linkedSetOf<Method>(visibility,bind,rowBind)
        for(target in listOf(hidden,showSelf,selectStyle,getGroup)) {
            callers.addAll(access.invoking("com.tencent.mobileqq.aio",target))
        }
        check(callers.size<=96) { "TIM avatar caller set is ambiguous" }
        for(caller in callers)check(access.deoptimize(caller)) { "TIM avatar caller cannot be deoptimized" }
    }
}
