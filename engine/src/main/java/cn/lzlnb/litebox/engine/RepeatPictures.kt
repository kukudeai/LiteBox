package cn.lzlnb.litebox.engine

import android.graphics.BitmapFactory
import cn.lzlnb.litebox.api.HookAccess
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Only a verified original may become an upload. Received caches are always borrowed read-only. */
internal class RepeatPictures(private val h:HookAccess,private val util:()->Any,private val files:HostPictureFiles,
    private val staging:()->File,private val download:(Any,Any,()->Boolean)->String?,private val guard:()->Unit) {
    private fun originalPaths(pic:Any):List<String> {
        val kernel=runCatching { files.path(pic,1,0) }.getOrNull()
        guard()
        return listOfNotNull(kernel,h.get(pic,"sourcePath") as? String).filter { it.isNotBlank() }.distinct()
    }
    /** Copy and hash in the same pass; do not repeatedly hash a download that is still in progress. */
    private fun stageOriginal(path:String,expectedSize:Long,expectedMd5:String):File? {
        guard()
        val source=File(path)
        if(!source.isFile || !source.canRead())return null
        val length=source.length();val modified=source.lastModified()
        if(length<=0 || expectedSize>0 && length!=expectedSize)return null
        val directory=staging()
        check(directory.isDirectory || directory.mkdirs()) { "无法创建图片发送副本目录" }
        val copy=File.createTempFile("repeat-",".image",directory)
        var retained=false
        try {
            val digest=MessageDigest.getInstance("MD5")
            var nextGuard=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(200)
            source.inputStream().use { input->copy.outputStream().use { output->
                val buffer=ByteArray(128*1024)
                while(true) {
                    val count=input.read(buffer)
                    if(count<0)break
                    output.write(buffer,0,count)
                    digest.update(buffer,0,count)
                    if(System.nanoTime()>=nextGuard) {
                        guard()
                        nextGuard=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(200)
                    }
                }
            } }
            guard()
            if(copy.length()!=length || source.length()!=length || source.lastModified()!=modified)return null
            val actual=digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if(!actual.equals(expectedMd5,true))return null
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(copy.path,bounds)
            if(bounds.outWidth<=0 || bounds.outHeight<=0)return null
            val suffix=when(bounds.outMimeType) { "image/png"->".png";"image/gif"->".gif";"image/webp"->".webp";"image/bmp"->".bmp";else->".jpg" }
            val ready=File(directory,copy.nameWithoutExtension+suffix)
            check(copy.renameTo(ready)) { "无法准备原图发送副本" }
            retained=true
            return ready
        } catch(_:IOException) { return null }
        finally { if(!retained)copy.delete() }
    }
    fun prepare(record:Any,element:Any):Any {
        guard()
        val pic=h.get(element,"picElement") ?: error("图片信息不可用，无法下载原图")
        val md5=(h.get(pic,"md5HexStr") as? String).orEmpty()
        require(md5.matches(Regex("[0-9a-fA-F]{32}"))) { "图片缺少原图校验信息，无法安全复读" }
        val size=(h.get(pic,"fileSize") as? Number)?.toLong() ?: 0L
        var copy:File?=null
        val attempted=HashSet<String>()
        val observed=HashMap<String,Long>()
        fun localOriginal(waitForStable:Boolean):Boolean {
            for(path in originalPaths(pic)) {
                val file=File(path)
                val length=file.length()
                if(length<=0 || size>0 && length!=size)continue
                // Stat polling is only a fallback for QQ builds that omit a cache-hit notification.
                // Never hash/copy the same unchanged candidate on every wait tick.
                val fingerprint=path+"\n"+length+"\n"+file.lastModified()
                if(attempted.contains(fingerprint))continue
                val now=System.nanoTime()
                val firstSeen=observed.getOrPut(fingerprint) { now }
                if(waitForStable && now-firstSeen<TimeUnit.MILLISECONDS.toNanos(500))continue
                if(!attempted.add(fingerprint))continue
                copy=stageOriginal(path,size,md5)
                if(copy!=null)return true
            }
            return false
        }
        if(!localOriginal(false)) {
            // Subscribe before requesting; this waits for the matching ORIGINAL completion event.
            val downloaded=download(record,element) { localOriginal(true) }
            guard()
            for(path in if(copy==null)(listOfNotNull(downloaded)+originalPaths(pic)).distinct() else emptyList()) {
                copy=stageOriginal(path,size,md5)
                if(copy!=null)break
            }
        }
        val uploadCopy=copy ?: error("QQ 下载完成，但原图文件不完整或校验失败，未发送")
        try {
            guard()
            val api=util()
            val method=h.method(api.javaClass,"createPicElement",h.type("com.tencent.qqnt.kernel.nativeinterface.MsgElement"),String::class.java,Boolean::class.javaPrimitiveType,Int::class.javaPrimitiveType)
            // QQ deletes its MD5 destination before copying. A received cache can be that destination.
            val result=h.call(method,api,uploadCopy.path,true,(h.get(pic,"picSubType") as Number).toInt()) ?: error("QQ 无法准备图片")
            val upload=h.get(result,"picElement") ?: error("QQ 无法准备图片")
            h.set(upload,"summary",h.get(pic,"summary"))
            guard()
            // QQ retains sourcePath for asynchronous upload and manual resend, even after failure.
            return result
        } catch(error:Throwable) { uploadCopy.delete();throw error }
    }
}
