package cn.lzlnb.litebox.engine

import android.view.View
import cn.lzlnb.litebox.api.HookAccess
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class HostUiMethodsTest {
    open class Holder { @JvmField val itemView:View?=null }
    class TimHolder:Holder()
    open class GenericPanel<T:Holder> { open fun bind(holder:T,position:Int) {} }
    class TimPanel:GenericPanel<TimHolder>() {
        override fun bind(holder:TimHolder,position:Int) {}
        private fun layout(holder:TimHolder,position:Int) {}
    }
    class AmbiguousPanel { fun first(holder:Holder,position:Int) {};fun second(holder:Holder,position:Int) {} }
    class OfficialHolder { fun getHostView():View?=null }
    class RenamedHolder { fun f2():View?=null }
    open class FrameworkView { fun y0():View?=null }
    open class ComponentView:FrameworkView() { fun container():View?=null;fun optional():View?=null }
    class ContentView:ComponentView()
    class AmbiguousView { fun first():View?=null;fun second():View?=null }
    class Recipients {
        fun renamed(ids:List<String>,names:List<String>) {}
        fun wrongType(ids:List<String>,other:String) {}
        fun wrongReturn(ids:List<String>,names:List<String>) = true
    }
    class AmbiguousRecipients {
        fun first(ids:List<String>,names:List<String>) {}
        fun second(ids:List<String>,names:List<String>) {}
    }

    private fun declared(owner:Class<*>,name:String)=owner.declaredMethods.filter { !it.isSynthetic && !it.isBridge && (name.isEmpty() || it.name==name) }
    private fun unique(methods:List<Method>)=methods.singleOrNull() ?: throw NoSuchMethodException("Ambiguous fixture")
    private fun hooks():HookAccess=Proxy.newProxyInstance(javaClass.classLoader,arrayOf(HookAccess::class.java)) { _,method,args ->
        when(method.name) {
            "named"->declared(args[0] as Class<*>,args[1] as String)
            "parameters"->(args[0] as Method).parameterTypes
            "returns"->(args[0] as Method).returnType
            "modifiers"->(args[0] as Method).modifiers
            "unique"->unique((args[0] as List<*>).filterIsInstance<Method>())
            "fieldType"->(args[0] as java.lang.reflect.Field).type
            "field"->{
                var owner:Class<*>?=args[0] as Class<*>
                var found:java.lang.reflect.Field?=null
                while(owner!=null && found==null) { found=runCatching { owner!!.getDeclaredField(args[1] as String) }.getOrNull();owner=owner.superclass }
                found ?: throw NoSuchFieldException()
            }
            "method"->{
                var owner:Class<*>?=args[0] as Class<*>
                var result:Method?=null
                while(owner!=null && result==null) {
                    val candidates=declared(owner,args[1] as String).filter { it.returnType==args[2] && it.parameterTypes.contentEquals(args[3] as Array<*>) }
                    if(candidates.isNotEmpty())result=unique(candidates) else owner=owner.superclass
                }
                result ?: throw NoSuchMethodException()
            }
            else->throw AssertionError("Unexpected HookAccess method: ${method.name}")
        }
    } as HookAccess

    @Test fun choosesHostSpecificChatTitle() {
        assertEquals("com.tencent.tim.aio.widget.TimAIOTitleRelativeLayout",HostUiMethods.titleClass("com.tencent.tim"))
        assertEquals("com.tencent.mobileqq.aio.widget.AIOTitleRelativeLayout",HostUiMethods.titleClass("com.tencent.mobileqq"))
    }
    @Test fun selectsTypedBinderInsteadOfSyntheticBridge() {
        val selected=HostUiMethods.panelBinder(hooks(),TimPanel::class.java)
        assertFalse(selected.isBridge);assertFalse(selected.isSynthetic)
        assertEquals(TimHolder::class.java,selected.parameterTypes[0])
    }
    @Test fun ambiguousBindersFailClosed() {
        assertThrows(NoSuchMethodException::class.java) { HostUiMethods.panelBinder(hooks(),AmbiguousPanel::class.java) }
    }
    @Test fun supportsNamedRenamedAndInheritedViewAccessors() {
        assertEquals("getHostView",HostUiMethods.hostView(hooks(),OfficialHolder::class.java).name)
        assertEquals("f2",HostUiMethods.hostView(hooks(),RenamedHolder::class.java).name)
        assertEquals("y0",HostUiMethods.hostView(hooks(),ContentView::class.java).name)
    }
    @Test fun ambiguousViewAccessorsFailClosed() {
        assertThrows(NoSuchMethodException::class.java) { HostUiMethods.hostView(hooks(),AmbiguousView::class.java) }
    }
    @Test fun findsRenamedRecipientBinderOnlyWhenUnique() {
        assertEquals("renamed",HostUiMethods.recipientBinder(hooks(),Recipients::class.java).name)
        assertThrows(NoSuchMethodException::class.java) { HostUiMethods.recipientBinder(hooks(),AmbiguousRecipients::class.java) }
        assertThrows(NoSuchMethodException::class.java) { HostUiMethods.recipientBinder(hooks(),AmbiguousView::class.java) }
    }
}
