package cn.lzlnb.litebox.shell

import android.content.Context

/** Host information available to local scripts. */
class ScriptEnvironment(@JvmField val QQAppContext:Context?,@JvmField val qClassLoader:ClassLoader,
                        private val root:String,private val host:String) {
    fun getApppath()=root
    fun getqqpath()=QQAppContext?.getExternalFilesDir(null)?.path ?: ""
    fun isTim()=host=="com.tencent.tim"
}
