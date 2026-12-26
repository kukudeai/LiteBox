package cn.lzlnb.litebox.engine

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal object VoiceFiles {
    private val SILK_MAGIC="#!SILK_V3".toByteArray(Charsets.US_ASCII)

    private fun isQqSilkHeader(header:ByteArray):Boolean {
        if(header.size<10 || header[0].toInt() !in 0..6)return false
        for(i in SILK_MAGIC.indices)if(header[i+1]!=SILK_MAGIC[i])return false
        return true
    }

    private fun isRawSilkHeader(header:ByteArray):Boolean {
        if(header.size<9)return false
        for(i in SILK_MAGIC.indices)if(header[i]!=SILK_MAGIC[i])return false
        return true
    }

    private fun readExact(input:InputStream,buffer:ByteArray,length:Int):Int {
        var total=0
        while(total<length) {
            val count=input.read(buffer,total,length-total)
            if(count<0)break
            total+=count
        }
        return total
    }

    fun isSilk(file: File): Boolean {
        val header = ByteArray(10)
        val size = file.inputStream().use { readExact(it,header,10) }
        return size == 10 && (isQqSilkHeader(header) || isRawSilkHeader(header))
    }

    fun md5(source:File,guard:()->Unit):String {
        val digest=MessageDigest.getInstance("MD5")
        source.inputStream().use { input->
            val buffer=ByteArray(64*1024)
            while(true) {
                guard();val count=input.read(buffer);if(count<0)break;digest.update(buffer,0,count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun silkDurationMillis(file:File,guard:()->Unit):Int? {
        guard()
        if(!file.isFile || file.length()<=10)return null
        file.inputStream().buffered().use { input->
            val header=ByteArray(10)
            if(readExact(input,header,10)!=10 || !isQqSilkHeader(header))return null
            val sizeBytes=ByteArray(2)
            val payload=ByteArray(1024)
            var frames=0L
            while(true) {
                guard()
                val read=readExact(input,sizeBytes,2)
                if(read==0)break
                check(read==2) { "语音文件不完整，未发送" }
                val packetSize=(sizeBytes[0].toInt() and 0xFF) or (sizeBytes[1].toInt() shl 8)
                if(packetSize==-1)break
                check(packetSize in 1..1024) { "语音文件格式无效，未发送" }
                check(readExact(input,payload,packetSize)==packetSize) { "语音文件不完整，未发送" }
                frames++
            }
            // QQ 的 createPttElement 接收 Int 毫秒，超出表示范围时仅饱和时长字段。
            return (frames*20L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
    }

    fun prepare(source:File,directory:File,convert:((String,String)->Boolean)?,guard:()->Unit,expectedSize:Long=0,expectedMd5:String?=null):File {
        guard();require(source.isFile && source.length()>0) { "语音文件不存在或为空" }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建语音发送目录" }
        val destination=File.createTempFile("voice-",".amr",directory)
        try {
            val header=ByteArray(10)
            val headerRead=source.inputStream().use { readExact(it,header,10) }
            val qqSilk=headerRead==10 && isQqSilkHeader(header)
            val rawSilk=!qqSilk && headerRead>=9 && isRawSilkHeader(header)
            val size=source.length()
            check(expectedSize<=0 || size==expectedSize) { "语音文件不完整或大小不符，未发送" }
            if(qqSilk || rawSilk) {
                val digest=if(expectedMd5.isNullOrBlank())null else MessageDigest.getInstance("MD5")
                var bytes=0L
                source.inputStream().use { input->
                    destination.outputStream().use { output->
                        if(rawSilk)output.write(2)
                        val buffer=ByteArray(64*1024)
                        while(true) {
                            guard();val count=input.read(buffer);if(count<0)break
                            bytes+=count;output.write(buffer,0,count);digest?.update(buffer,0,count)
                        }
                    }
                }
                check(bytes==size && source.length()==size) { "语音文件不完整或大小不符，未发送" }
                if(digest!=null) {
                    val actual=digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    check(actual.equals(expectedMd5,true)) { "语音文件校验失败，未发送" }
                }
            } else {
                // Only forwarded media with an expected digest needs a separate read before conversion.
                if(!expectedMd5.isNullOrBlank())check(md5(source,guard).equals(expectedMd5,true)) { "语音文件校验失败，未发送" }
                guard()
                checkNotNull(convert) { "请使用宿主转发此语音格式" }
                check(convert(source.path,destination.path)) { "语音格式转换失败，未发送" }
                check(source.length()==size) { "语音文件不完整或大小不符，未发送" }
            }
            guard();check(destination.length()>10) { "语音内容为空，未发送" };return destination
        } catch(error:Throwable) { destination.delete();throw error }
    }
}
