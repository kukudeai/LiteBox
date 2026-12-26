package cn.lzlnb.litebox.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Copy the first audio track into a standalone voice stream without decoding its samples. */
internal object VideoVoice {
    class Track(val file:File,val formatName:String,val millis:Int)

    fun extract(source:File,directory:File,guard:()->Unit):Track {
        guard()
        val originalSize=source.length()
        val extractor=MediaExtractor()
        try {
            source.inputStream().use { extractor.setDataSource(it.fd) }
            val index=(0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
            } ?: error("视频没有音轨，未发送")
            val format=extractor.getTrackFormat(index)
            val mime=format.getString(MediaFormat.KEY_MIME)
            val (suffix,formatName)=when(mime) {
                MediaFormat.MIMETYPE_AUDIO_AAC->".aac" to "KAAC"
                MediaFormat.MIMETYPE_AUDIO_MPEG->".mp3" to "KMP3"
                else->error("此音轨无法直接作为语音发送，未转码")
            }
            extractor.selectTrack(index)
            val header=if(mime==MediaFormat.MIMETYPE_AUDIO_AAC)adtsHeader(format) else null
            check(directory.isDirectory || directory.mkdirs()) { "无法创建语音发送目录" }
            val output=File.createTempFile("voice-",suffix,directory)
            try {
                val duration=copyFrames(extractor,format,header,output,guard)
                guard()
                check(source.length()==originalSize) { "视频仍在缓存，请稍后重试" }
                return Track(output,formatName,duration)
            } catch(error:Throwable) { output.delete();throw error }
        } catch(error:IOException) {
            throw IllegalStateException("音轨读写失败，请检查视频缓存和可用空间",error)
        } finally { extractor.release() }
    }

    // MP4 stores AAC configuration separately. ADTS repeats it in a 7-byte frame header.
    private fun adtsHeader(format:MediaFormat):ByteArray {
        val config=format.getByteBuffer("csd-0")?.duplicate()
        check(config!=null && config.remaining()>=2) { "缺少 AAC 音轨参数，未发送" }
        val bits=((config.get().toInt() and 255) shl 8) or (config.get().toInt() and 255)
        val profile=(bits ushr 11)-1
        val frequency=(bits ushr 7) and 15
        val channels=(bits ushr 3) and 15
        check(profile in 0..3 && frequency in 0..12 && channels in 1..7 && (bits and 7)==0) {
            "此 AAC 音轨无法直接作为语音发送，未转码"
        }
        return byteArrayOf(0xff.toByte(),0xf1.toByte(),
            ((profile shl 6) or (frequency shl 2) or (channels ushr 2)).toByte(),
            ((channels and 3) shl 6).toByte(),0,0,0xfc.toByte())
    }

    private fun copyFrames(extractor:MediaExtractor,format:MediaFormat,header:ByteArray?,output:File,guard:()->Unit):Int {
        val buffer=ByteBuffer.allocate(64*1024)
        var count=0
        val first=extractor.sampleTime
        var last=first
        var interval=0L
        output.outputStream().buffered().use { stream->
            while(extractor.sampleTrackIndex>=0) {
                if(count%64==0)guard()
                check((extractor.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))==0) {
                    "音轨加密或不完整，未发送"
                }
                val size=extractor.sampleSize
                check(size in 1..buffer.capacity().toLong()) { "音频帧大小异常，未发送" }
                buffer.clear()
                val bytes=extractor.readSampleData(buffer,0)
                check(bytes.toLong()==size) { "音频帧不完整，未发送" }
                if(header!=null) {
                    val length=bytes+header.size
                    check(length<=0x1fff) { "AAC 音频帧过大，未转码" }
                    header[3]=((header[3].toInt() and 0xc0) or (length ushr 11)).toByte()
                    header[4]=(length ushr 3).toByte()
                    header[5]=((length shl 5) or 0x1f).toByte()
                    stream.write(header)
                }
                stream.write(buffer.array(),0,bytes)
                val time=extractor.sampleTime
                if(time>last)interval=time-last
                last=time
                count++
                if(!extractor.advance())break
            }
        }
        check(count>0) { "音轨为空，未发送" }
        val measured=last-first+interval
        val declared=if(format.containsKey(MediaFormat.KEY_DURATION))format.getLong(MediaFormat.KEY_DURATION) else 0L
        check(declared<=measured+maxOf(interval*2,100_000L)) { "音轨不完整，请先观看视频完成缓存" }
        val duration=if(declared>0)declared else measured
        return (duration/1000).coerceIn(1,Int.MAX_VALUE.toLong()).toInt()
    }
}
