package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.HookAccess

/** Use the kernel's own account/path rules; received PicElement paths may stay empty. */
internal class HostPictureFiles(private val h:HookAccess,private val service:()->Any,private val guard:()->Unit) {
    fun path(pic:Any,downloadType:Int,thumbSize:Int):String? {
        guard()
        val md5=h.get(pic,"md5HexStr") as? String
        if(md5.isNullOrBlank())return null
        val type=h.type("com.tencent.qqnt.kernel.nativeinterface.RichMediaFilePathInfo")
        val info=h.create(h.constructor(type))
        h.set(info,"elementType",2);h.set(info,"elementSubType",h.get(pic,"picSubType"))
        h.set(info,"md5HexStr",md5);h.set(info,"fileName",h.get(pic,"fileName"))
        h.set(info,"downloadType",downloadType);h.set(info,"thumbSize",thumbSize)
        h.set(info,"importRichMediaContext",if(downloadType==1)null else h.get(pic,"importRichMediaContext"))
        h.set(info,"fileUuid",h.get(pic,"fileUuid"));h.set(info,"needCreate",false)
        // QQ 9.1.70 has neither of these optional private-path fields.
        val privatePath=runCatching { h.field(type,"isInApplicationDataPath") }.getOrNull()
        if(privatePath!=null)h.write(privatePath,info,h.get(pic,"isInApplicationDataPath"))
        val target=service()
        val method=h.method(target.javaClass,"assembleMobileQQRichMediaFilePath",String::class.java,type)
        val result=h.call(method,target,info) as? String
        guard();return result?.takeIf { it.isNotBlank() }
    }
}
