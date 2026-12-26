package cn.lzlnb.litebox.engine

import android.content.Context
import android.content.Intent

/** Registered synchronously during application startup. */
internal class EarlyFeatures(private val engine:BusinessEngine) {
    private val h=engine.utils
    fun install() {
        tablet()
        engine.install("security.blockQQCall") {
            val target=h.method(h.type("com.tencent.av.DAVController"),"",Void.TYPE,Intent::class.java,String::class.java,Boolean::class.javaPrimitiveType!!,Boolean::class.javaPrimitiveType!!,Boolean::class.javaPrimitiveType!!)
            engine.hook("security.blockQQCall",target){it.result(null)}
        }
    }
    private fun tablet() {
        val id="ui.tabletMode"
        // Like the legacy module, an off/restart-only tablet feature must not
        // resolve or hook PadUtil during host startup at all.
        if(!engine.restartConfigured(id)){engine.deferUntilRestart(id);return}
        engine.install(id) {
            val type=h.type("com.tencent.common.config.pad.PadUtil")
            val device=h.type("com.tencent.common.config.pad.DeviceType")
            val tablet=h.getStatic(device,"TABLET")
            val field=h.staticField(type,device)
            // Complete PadUtil.<clinit> before handing its static method to the
            // provider. Do not hook the type getter or repair host-owned fields.
            check(h.read(field,null)!=null) { "PadUtil is not initialized" }
            val target=h.method(type,"",Void.TYPE,Context::class.java)
            engine.hook(id,target,true){h.write(field,null,tablet)}
        }
    }
}
