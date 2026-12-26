package cn.lzlnb.litebox.engine

import android.os.Bundle
import cn.lzlnb.litebox.api.HookAccess
import cn.lzlnb.litebox.api.ShellRuntime
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class TimAvatarsTest {
    open class Data
    class Message(val property:Property):Data()
    class Group(val index:Int,val count:Int)
    class Property(@JvmField val group:Group) { fun group()=group }
    class Helpers {
        companion object {
            @JvmStatic fun single(group:Group)=group.count==1
            @JvmStatic fun property(message:Message)=message.property
            @JvmStatic fun style(message:Message)=Style.MERGED
        }
    }
    enum class Style { STYLE_SINGLE_MSG_BUBBLE, MERGED }
    class Avatar {
        fun s2()=true
        fun u2()=false
        fun i2() {}
        fun S1(position:Int,data:Data,payload:List<Any>) {}
    }
    class Row { fun bind(position:Int,data:Data,payload:List<Any>,bundle:Bundle?) {} }
    private class Call(private val target:Method,private val receiver:Any?,private val values:Array<Any?>):ShellRuntime.HookCall {
        var replaced=false
        var value:Any?=null
        private var failure:Throwable?=null
        override fun member():Member=target
        override fun receiver()=receiver
        override fun arguments()=values
        override fun result()=value
        override fun result(next:Any?) { replaced=true;value=next }
        override fun error()=failure
        override fun error(next:Throwable?) { failure=next }
    }
    private class Fixture {
        val before=mutableMapOf<Member,ShellRuntime.HookCallback>()
        val after=mutableMapOf<Member,ShellRuntime.HookCallback>()
        val deoptimized=mutableSetOf<Member>()
        val engine: BusinessEngine
        val groupGetter=Property::class.java.getMethod("group")
        val propertyGetter=Helpers::class.java.getMethod("property",Message::class.java)
        val styleGetter=Helpers::class.java.getMethod("style",Message::class.java)
        val single=Helpers::class.java.getMethod("single",Group::class.java)
        val bind=Avatar::class.java.getMethod("S1",Int::class.javaPrimitiveType,Data::class.java,List::class.java)
        val rowBind=Row::class.java.getMethod("bind",Int::class.javaPrimitiveType,Data::class.java,List::class.java,Bundle::class.java)
        val types=mapOf(
            "com.tencent.mobileqq.aio.msg.AIOMsgItem" to Message::class.java,
            "com.tencent.aio.data.a.a" to Data::class.java,
            "com.tencent.mobileqq.aio.msglist.holder.component.avatar.AIOAvatarContentComponent" to Avatar::class.java,
            "com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB" to Row::class.java,
            "com.tencent.mobileqq.aio.msglist.holder.skin.TimBubbleStyle" to Style::class.java)
        init {
            val hooks=Proxy.newProxyInstance(javaClass.classLoader,arrayOf(HookAccess::class.java)){_,method,args -> when(method.name) {
                "type" -> types.getValue(args[0] as String)
                "method" -> (args[0] as Class<*>).declaredMethods.single { ((args[1] as String).isEmpty() || it.name==args[1]) && it.returnType==args[2] && it.parameterTypes.contentEquals(args[3] as Array<Class<*>>) }
                "strings" -> single
                "parameters" -> (args[0] as Method).parameterTypes
                "returns" -> (args[0] as Method).returnType
                "invoked" -> listOf(propertyGetter)
                "invoking" -> listOf(bind,rowBind)
                "unique" -> (args[0] as List<*>).single()
                "findSignature" -> listOf(styleGetter)
                "constructor" -> (args[0] as Class<*>).getConstructor(*(args[1] as Array<Class<*>>))
                "getStatic" -> (args[0] as Class<*>).getField(args[1] as String).get(null)
                "call" -> (args[0] as Method).invoke(args[1],*(args[2] as Array<Any?>))
                "create" -> (args[0] as java.lang.reflect.Constructor<*>).newInstance(*(args[1] as Array<Any?>))
                "hook" -> { if(args[1]!=null)before[args[0] as Member]=args[1] as ShellRuntime.HookCallback; if(args[2]!=null)after[args[0] as Member]=args[2] as ShellRuntime.HookCallback;ShellRuntime.HookHandle {} }
                "deoptimize" -> {deoptimized.add(args[0] as Member);true}
                else -> throw UnsupportedOperationException(method.name)
            }} as HookAccess

            val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(android.content.SharedPreferences::class.java)) { _, method, args ->
                check(method.name == "getBoolean")
                args[0] in listOf("master","ui.timShowAvatar")
            } as android.content.SharedPreferences
            val shell=Proxy.newProxyInstance(javaClass.classLoader,arrayOf(ShellRuntime::class.java)){_,method,args -> when(method.name) {
                "hooks" -> hooks
                "hostPackage" -> "com.tencent.tim"
                "sessionActive" -> true
                else -> throw UnsupportedOperationException(method.name)
            }} as ShellRuntime
            engine = BusinessEngine(shell, LocalSettings(prefs, CommunityCatalog.TIM))
            set("states", "ready")
            TimAvatars(engine).install()
        }
        fun set(name:String,value:Any) {
            val map=BusinessEngine::class.java.getDeclaredField(name).also { it.isAccessible=true }.get(engine) as MutableMap<String,Any>
            map["ui.timShowAvatar"]=value
        }
        fun call(method:Method,receiver:Any?=null,vararg args:Any?)=Call(method,receiver,arrayOf(*args))
    }
    @Test fun allMessagesShowAvatarsWithoutChangingStoredGroups() {
        val fixture=Fixture()
        val original=Group(2,4);val property=Property(original);val item=Message(property)
        val outside=fixture.call(fixture.groupGetter,property)
        fixture.before.getValue(fixture.groupGetter).invoke(outside)
        assertFalse(outside.replaced)
        val bind=fixture.call(fixture.rowBind,Row(),0,item,emptyList<Any>(),null)
        fixture.before.getValue(fixture.rowBind).invoke(bind)
        val inside=fixture.call(fixture.groupGetter,property)
        fixture.before.getValue(fixture.groupGetter).invoke(inside)
        val group=inside.value as Group
        assertEquals(0,group.index);assertEquals(1,group.count);assertSame(original,property.group)
        fixture.after.getValue(fixture.rowBind).invoke(bind)
        val restored=fixture.call(fixture.groupGetter,property)
        fixture.before.getValue(fixture.groupGetter).invoke(restored)
        assertFalse(restored.replaced)
        for((name,expected) in mapOf("s2" to false,"u2" to true)) {
            val method=Avatar::class.java.getMethod(name);val call=fixture.call(method,Avatar())
            fixture.before.getValue(method).invoke(call);assertEquals(expected,call.value)
        }
        assertTrue(fixture.deoptimized.containsAll(listOf(fixture.bind,fixture.rowBind,Avatar::class.java.getMethod("i2"))))
    }
    @Test fun disablingDuringBindingAlwaysReleasesLayoutScope() {
        val fixture=Fixture();val property=Property(Group(1,3))
        val bind=fixture.call(fixture.bind,Avatar(),0,Message(property),emptyList<Any>())
        fixture.before.getValue(fixture.bind).invoke(bind)
        fixture.set("flags",false);fixture.after.getValue(fixture.bind).invoke(bind);fixture.set("flags",true)
        val outside=fixture.call(fixture.groupGetter,property)
        fixture.before.getValue(fixture.groupGetter).invoke(outside);assertFalse(outside.replaced)
        fixture.set("flags",false)
        val hidden=Avatar::class.java.getMethod("s2");val disabled=fixture.call(hidden,Avatar())
        fixture.before.getValue(hidden).invoke(disabled);assertFalse(disabled.replaced)
    }
}
