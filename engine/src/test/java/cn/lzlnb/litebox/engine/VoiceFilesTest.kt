package cn.lzlnb.litebox.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class VoiceFilesTest {
    private fun silkBytes(fsType:Byte=2,frames:Int=3,endMarker:Boolean=true):ByteArray {
        val out=ByteArrayOutputStream()
        out.write(fsType.toInt())
        out.write("#!SILK_V3".toByteArray(Charsets.US_ASCII))
        repeat(frames) { idx->
            out.write(4);out.write(0)
            out.write(byteArrayOf((idx+1).toByte(),2,3,4))
        }
        if(endMarker) { out.write(0xFF);out.write(0xFF) }
        return out.toByteArray()
    }

    @Test fun qqSilkHeadersAreCopiedWithoutTranscodingAndMeasured() {
        val root=Files.createTempDirectory("voice-files-").toFile()
        try {
            for(fsType in byteArrayOf(0,2,3)) {
                val bytes=silkBytes(fsType,frames=5)
                val source=File(root,"source-$fsType.silk").apply { writeBytes(bytes) }
                val output=VoiceFiles.prepare(source,File(root,"out"),{ _,_->error("Silk must not be transcoded") },{})
                assertTrue(output.name.endsWith(".amr"))
                assertArrayEquals(bytes,output.readBytes())
                assertArrayEquals(bytes,source.readBytes())
                assertEquals(100,VoiceFiles.silkDurationMillis(output) {})
                output.delete()
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun rawSilkHeaderGetsQqPrefixByte() {
        val root=Files.createTempDirectory("voice-files-").toFile()
        try {
            val full=silkBytes(2,frames=4)
            val raw=full.copyOfRange(1,full.size)
            val source=File(root,"raw.silk").apply { writeBytes(raw) }
            val expectedMd5=VoiceFiles.md5(source) {}
            val output=VoiceFiles.prepare(source,File(root,"out"),{ _,_->error("Raw Silk must not be transcoded") },{},raw.size.toLong(),expectedMd5)
            assertArrayEquals(full,output.readBytes())
            assertArrayEquals(raw,source.readBytes())
            assertEquals(80,VoiceFiles.silkDurationMillis(output) {})
        } finally { root.deleteRecursively() }
    }

    @Test fun longSilkIsNotTranscodedOrTruncated() {
        val root=Files.createTempDirectory("voice-files-").toFile()
        try {
            val frames=30001
            val full=silkBytes(frames=frames)
            for(prefix in 0..1) {
                val source=File(root,"long-$prefix.silk").apply { writeBytes(full.copyOfRange(prefix,full.size)) }
                val output=VoiceFiles.prepare(source,root,{ _,_->error("Unexpected conversion") },{})
                assertEquals(600020,VoiceFiles.silkDurationMillis(output) {})
                assertArrayEquals(full,output.readBytes())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun largeSourceCanReachConverter() {
        val root=Files.createTempDirectory("voice-files-").toFile()
        try {
            val source=File(root,"large.wav")
            java.io.RandomAccessFile(source,"rw").use { it.setLength(32L*1024*1024+1) }
            val output=VoiceFiles.prepare(source,root,{ input,destination->
                assertEquals(source.path,input)
                File(destination).writeBytes(silkBytes())
                true
            },{})
            assertEquals(60,VoiceFiles.silkDurationMillis(output) {})
        } finally { root.deleteRecursively() }
    }

    @Test fun silkDurationRejectsTruncatedAndInvalidPackets() {
        val root=Files.createTempDirectory("voice-files-").toFile()
        try {
            val noMarker=File(root,"nomarker.amr").apply { writeBytes(silkBytes(2,frames=3,endMarker=false)) }
            assertEquals(60,VoiceFiles.silkDurationMillis(noMarker) {})

            val truncated=File(root,"truncated.amr").apply {
                val bytes=silkBytes(2,frames=2,endMarker=false)
                writeBytes(bytes.copyOf(bytes.size-2))
            }
            var rejected=false
            try { VoiceFiles.silkDurationMillis(truncated) {} } catch(_:IllegalStateException) { rejected=true }
            assertTrue(rejected)

            val badSize=File(root,"badsize.amr").apply {
                writeBytes(byteArrayOf(2)+"#!SILK_V3".toByteArray(Charsets.US_ASCII)+byteArrayOf(0,0))
            }
            rejected=false
            try { VoiceFiles.silkDurationMillis(badSize) {} } catch(_:IllegalStateException) { rejected=true }
            assertTrue(rejected)

            val nonSilk=File(root,"audio.m4a").apply { writeBytes(ByteArray(32) { it.toByte() }) }
            assertNull(VoiceFiles.silkDurationMillis(nonSilk) {})
        } finally { root.deleteRecursively() }
    }

    @Test fun nonSilkInputChecksDigestBeforeConvertingAndRejectsEmptyOutput() {
        val root=Files.createTempDirectory("voice-files-").toFile()
        try {
            val source=File(root,"source.m4a").apply { writeBytes(ByteArray(12) { it.toByte() }) }
            var calls=0
            var rejected=false
            try {
                VoiceFiles.prepare(source,File(root,"out"),{ _,_->calls++;true },{},expectedMd5="00000000000000000000000000000000")
            } catch(_:IllegalStateException) { rejected=true }
            assertTrue(rejected);assertEquals(0,calls)

            val converted=silkBytes(2,frames=2)
            val output=VoiceFiles.prepare(source,File(root,"out"),{ input,destination->
                calls++;assertEquals(source.path,input);File(destination).writeBytes(converted);true
            },{})
            assertEquals(1,calls);assertArrayEquals(converted,output.readBytes());assertArrayEquals(ByteArray(12) { it.toByte() },source.readBytes())
            output.delete()

            rejected=false
            try { VoiceFiles.prepare(source,File(root,"out"),{ _,_->true },{}) } catch(_:IllegalStateException) { rejected=true }
            assertTrue(rejected);assertFalse(File(root,"out").listFiles().orEmpty().any { it.length()==0L })
        } finally { root.deleteRecursively() }
    }

    @Test fun revokedGuardRemovesStagedCopy() {
        val root=Files.createTempDirectory("voice-files-").toFile()
        try {
            val source=File(root,"source.m4a").apply { writeBytes(ByteArray(12) { it.toByte() }) }
            var rejected=false
            try { VoiceFiles.prepare(source,File(root,"out"),{ _,destination->File(destination).writeBytes(ByteArray(12) { (it+4).toByte() });true },{ error("revoked") }) }
            catch(_:IllegalStateException) { rejected=true }
            assertTrue(rejected);assertTrue(File(root,"out").listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }
}
