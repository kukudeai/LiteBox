package cn.lzlnb.litebox.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import java.io.DataInputStream
import java.io.File

/** 使用 Android 自带的 GIF 合成器，独立于 QQ 播放器及其私有 JNI。 */
@Suppress("DEPRECATION")
internal class GifImageDecoder {
    companion object {
        const val MAX_BYTES = 16 * 1024 * 1024
        fun isGif(header: ByteArray): Boolean = header.size >= 6 && when (String(header, 0, 6, Charsets.US_ASCII)) {
            "GIF87a", "GIF89a" -> true
            else -> false
        }
    }

    fun decode(file: File, card: Boolean, guard: () -> Unit, firstFrame: (Bitmap) -> Unit): FlashingImageChecks.Animation {
        guard()
        val started = android.os.SystemClock.elapsedRealtime()
        var lastGuard = started
        fun checkBudget() {
            val now = android.os.SystemClock.elapsedRealtime()
            check(!Thread.currentThread().isInterrupted && now - started < 2000)
            // 会话和权限复检涉及宿主查询，不能对每个 255 字节的 GIF 数据块重复调用。
            if (now - lastGuard >= 50) {
                guard()
                lastGuard = now
            }
        }
        // URL 图片入口也可能收到 APNG 等格式，交还宿主正常播放。
        val header = ByteArray(6)
        file.inputStream().use { input ->
            if (input.read(header) != header.size || !isGif(header))
                return FlashingImageChecks.Animation(listOf(FlashingImageDetector.Frame(intArrayOf(-1), 100)), 1)
        }
        // Movie 会先展开整段动画。大图先用静态解码器读取第一帧，不等后续几十帧。
        val previewSent = card && file.length() in (128 * 1024)..MAX_BYTES &&
            preview(file)?.also(firstFrame) != null
        val info = inspect(file, ::checkBudget)
        checkBudget()
        val movie = checkNotNull(Movie.decodeFile(file.path)) { "GIF 解码器未就绪" }
        check(movie.width() == info.width && movie.height() == info.height) { "GIF 尺寸不匹配" }
        check(movie.duration() == info.durations.sum()) { "GIF 帧时长不匹配" }
        val scale = minOf(1.0, 256.0 / maxOf(info.width, info.height))
        val bitmap = Bitmap.createBitmap(maxOf(1, (info.width * scale).toInt()),
            maxOf(1, (info.height * scale).toInt()), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(bitmap.width.toFloat() / info.width, bitmap.height.toFloat() / info.height)
        var index = 0
        var time = 0
        try {
            val animation = sampleFrames(bitmap, info, ::checkBudget, preview@{
                if (previewSent) return@preview
                // 卡片的静态首帧保留较高清晰度，后续帧仍按原来的小尺寸检测。
                if (!card || scale == 1.0) firstFrame(bitmap.copy(Bitmap.Config.ARGB_8888, false))
                else {
                    val factor = minOf(1f, 640f / maxOf(info.width, info.height))
                    val preview = Bitmap.createBitmap(maxOf(1, (info.width * factor).toInt()),
                        maxOf(1, (info.height * factor).toInt()), Bitmap.Config.ARGB_8888)
                    val target = Canvas(preview)
                    target.scale(factor, factor)
                    movie.draw(target, 0f, 0f)
                    firstFrame(preview)
                }
            }) {
                val delay = info.durations[index++]
                // 在帧的停留区间内取样，避开相邻帧时间边界。
                movie.setTime(time + delay / 2)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                movie.draw(canvas, 0f, 0f)
                time += delay
                delay
            }
            guard()
            return animation
        } finally {
            bitmap.recycle()
        }
    }

    private fun preview(file: File): Bitmap? = runCatching {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        val w = options.outWidth
        val h = options.outHeight
        if (w <= 0 || h <= 0 || w.toLong() * h > 4_194_304 || options.outMimeType != "image/gif") return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(w, h) / options.inSampleSize > 640) options.inSampleSize *= 2
        BitmapFactory.decodeFile(file.path, options)
    }.getOrNull()

    private fun sampleFrames(bitmap: Bitmap, info: Info, guard: () -> Unit, firstFrame: () -> Unit,
        nextFrame: () -> Int): FlashingImageChecks.Animation {
        val sampleScale = minOf(1.0, 64.0 / maxOf(bitmap.width, bitmap.height))
        val sample = Bitmap.createBitmap(maxOf(1, (bitmap.width * sampleScale).toInt()),
            maxOf(1, (bitmap.height * sampleScale).toInt()), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sample)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val destination = Rect(0, 0, sample.width, sample.height)
        val channelShifts = intArrayOf(16, 8, 0)
        try {
            val frames = ArrayList<FlashingImageDetector.Frame>(info.frames)
            var darkFrames: ArrayList<FlashingImageDetector.Frame>? = null
            repeat(info.frames) { index ->
                guard()
                val delay = nextFrame()
                if (index == 0) firstFrame()
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvas.drawBitmap(bitmap, null, destination, paint)
                val pixels = IntArray(sample.width * sample.height)
                sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
                if (darkFrames == null && pixels.any { it ushr 24 != 255 }) darkFrames = ArrayList(frames)
                val dark = if (darkFrames != null) pixels.copyOf() else null
                if (dark != null) for (pixel in pixels.indices) {
                    val color = pixels[pixel]
                    val alpha = color ushr 24
                    if (alpha == 255) continue
                    var lightColor = -0x1000000
                    var darkColor = -0x1000000
                    for (shift in channelShifts) {
                        val channel = (color ushr shift and 255) * alpha
                        lightColor = lightColor or (((channel + 255 * (255 - alpha) + 127) / 255) shl shift)
                        darkColor = darkColor or (((channel + 127) / 255) shl shift)
                    }
                    pixels[pixel] = lightColor
                    dark[pixel] = darkColor
                }
                frames.add(FlashingImageDetector.Frame(pixels, delay, sample.width))
                if (dark != null) darkFrames!!.add(FlashingImageDetector.Frame(dark, delay, sample.width))
            }
            return FlashingImageChecks.Animation(frames, info.playCount, darkFrames)
        } finally {
            sample.recycle()
        }
    }

    internal data class Info(val width: Int, val height: Int, val frames: Int, val playCount: Int,
        val durations: List<Int>)

    /** 只扫描 GIF 结构，不展开 LZW 数据。扩展名不参与格式判断。 */
    internal fun inspect(file: File, guard: () -> Unit): Info = DataInputStream(file.inputStream().buffered(65536)).use { input ->
        require(file.length() in 14..MAX_BYTES) { "GIF 文件超出检测范围" }
        val header = ByteArray(6)
        input.readFully(header)
        require(isGif(header)) { "文件不是 GIF" }
        fun word() = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
        fun skip(count: Int) {
            require(input.skipBytes(count) == count)
        }
        var chunks = 0
        fun blocks() {
            var count = input.readUnsignedByte()
            while (count != 0) {
                if (++chunks and 1023 == 0) guard()
                skip(count)
                count = input.readUnsignedByte()
            }
        }
        val width = word()
        val height = word()
        require(width > 0 && height > 0 && width.toLong() * height <= 4_194_304)
        val packed = input.readUnsignedByte()
        skip(2)
        if (packed and 128 != 0) skip(3 * (1 shl ((packed and 7) + 1)))
        var frames = 0
        var playCount = 1
        var delay = 100
        var decodedPixels = 0L
        val durations = ArrayList<Int>()
        while (true) {
            guard()
            when (input.readUnsignedByte()) {
                0x3b -> break
                0x2c -> {
                    val left = word(); val top = word(); val w = word(); val heightPart = word()
                    require(w > 0 && heightPart > 0 && left + w <= width && top + heightPart <= height)
                    decodedPixels += w.toLong() * heightPart
                    require(decodedPixels <= 16 * 1024 * 1024) { "GIF 解码像素总量超出检测范围" }
                    val flags = input.readUnsignedByte()
                    if (flags and 128 != 0) skip(3 * (1 shl ((flags and 7) + 1)))
                    require(input.readUnsignedByte() in 2..8)
                    blocks()
                    frames++
                    durations.add(delay)
                    delay = 100
                    require(frames <= 512)
                }
                0x21 -> {
                    val label = input.readUnsignedByte()
                    if (label == 0xf9) {
                        require(input.readUnsignedByte() == 4)
                        skip(1)
                        val milliseconds = word() * 10
                        delay = if (milliseconds < 20) 100 else milliseconds
                        skip(1)
                        require(input.readUnsignedByte() == 0)
                    } else if (label == 0xff) {
                        val id = ByteArray(input.readUnsignedByte())
                        input.readFully(id)
                        val application = String(id, Charsets.US_ASCII)
                        var count = input.readUnsignedByte()
                        while (count != 0) {
                            guard()
                            if (application in listOf("NETSCAPE2.0", "ANIMEXTS1.0") && count == 3) {
                                val kind = input.readUnsignedByte(); val repeats = word()
                                if (kind == 1) playCount = if (repeats == 0) 0 else repeats + 1
                            } else skip(count)
                            count = input.readUnsignedByte()
                        }
                    } else blocks()
                }
                else -> error("GIF 结构无效")
            }
        }
        require(frames > 0)
        Info(width, height, frames, playCount, durations)
    }
}
