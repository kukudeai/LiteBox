package cn.lzlnb.litebox.engine

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GifImageDecoderTest {
    @get:Rule val temp = TemporaryFolder()

    // 只测试 GIF 结构扫描。模拟聊天卡片里 71 帧、约 1.5 万个压缩数据块的文件。
    private fun animation(): ByteArray = ByteArrayOutputStream().apply {
        write("GIF89a".toByteArray())
        write(byteArrayOf(104, 1, 228.toByte(), 0, 0, 0, 0))
        write(byteArrayOf(33, -1, 11))
        write("NETSCAPE2.0".toByteArray())
        write(byteArrayOf(3, 1, 0, 0, 0))
        val block = ByteArray(255)
        repeat(71) {
            write(byteArrayOf(33, -7, 4, 0, 7, 0, 0, 0))
            write(byteArrayOf(44, 0, 0, 0, 0, 104, 1, 228.toByte(), 0, 0, 8))
            repeat(208) { write(255); write(block) }
            write(0)
        }
        write(59)
    }.toByteArray()

    @Test fun longAnimationDoesNotCheckTheSessionPerCompressedBlock() {
        val file = temp.newFile().apply { writeBytes(animation()) }
        var calls = 0
        val info = GifImageDecoder().inspect(file) { calls++ }
        assertEquals(360, info.width)
        assertEquals(228, info.height)
        assertEquals(71, info.frames)
        assertEquals(List(71) { 70 }, info.durations)
        assertEquals(0, info.playCount)
        assertTrue(calls in 1..200)
    }

    @Test fun truncatedBlockAndOversizedCanvasCannotPassInspection() {
        val file = temp.newFile()
        val bytes = animation()
        file.writeBytes(bytes.copyOf(bytes.size - 90))
        assertTrue(runCatching { GifImageDecoder().inspect(file) {} }.isFailure)
        for (i in 6..9) bytes[i] = -1
        file.writeBytes(bytes)
        assertTrue(runCatching { GifImageDecoder().inspect(file) {} }.isFailure)
    }
}
