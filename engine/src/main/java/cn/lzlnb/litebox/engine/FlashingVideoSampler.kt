package cn.lzlnb.litebox.engine

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/** 每次只保留一次读回请求。直接采播放器的 Surface，卡片上的遮挡不会混入样本。 */
internal class FlashingVideoSampler(private val onResult: (FlashingVideoWindow.Result) -> Unit) {
    private val thread = HandlerThread("LiteBox-CardVideo").apply { start() }
    private val worker = Handler(thread.looper)
    private val busy = AtomicBoolean()
    private val window = FlashingVideoWindow()
    private val bitmap by lazy { Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888) }
    private var failures = 0
    private var phase = 0
    @Volatile private var closed = false
    @Volatile private var next = 0L

    fun frame(surface: Surface) {
        val now = SystemClock.elapsedRealtime()
        if (closed || now < next || !busy.compareAndSet(false, true)) return
        worker.post {
            if (closed) return@post
            runCatching {
                PixelCopy.request(surface, bitmap, { status ->
                    if (!closed) {
                        if (status == PixelCopy.SUCCESS) sample(now) else failed()
                        busy.set(false)
                    }
                }, worker)
            }.onFailure { failed(); busy.set(false) }
        }
    }

    private fun sample(time: Long) {
        failures = 0
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val previous = window.result
        val result = window.add(time, pixels)
        if (result != previous) onResult(result)
        when (result) {
            FlashingVideoWindow.Result.CHECKING -> Unit
            // 错开取样间距，减少固定采样周期总碰到同一相位的情况。
            FlashingVideoWindow.Result.CLEAR -> next = time + when (phase++ % 3) { 0 -> 43; 1 -> 67; else -> 81 }
            else -> close()
        }
    }

    private fun failed() {
        if (++failures >= 6) {
            onResult(FlashingVideoWindow.Result.UNAVAILABLE)
            close()
        }
    }

    fun close() {
        closed = true
        thread.quitSafely()
    }
}
