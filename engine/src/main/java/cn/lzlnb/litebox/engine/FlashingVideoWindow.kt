package cn.lzlnb.litebox.engine

import java.util.ArrayDeque

/** 只分析实际播放过的帧，不把视频开头当成循环 GIF。缓冲、暂停后的画面另起一段。 */
internal class FlashingVideoWindow {
    enum class Result { CHECKING, CLEAR, FLASHING, UNAVAILABLE }

    private class Sample(val time: Long, val pixels: IntArray)
    private val samples = ArrayDeque<Sample>()
    private var started = -1L
    var result = Result.CHECKING
        private set

    fun add(time: Long, pixels: IntArray): Result {
        if (result == Result.FLASHING) return result
        if (started < 0) started = time
        val last = samples.peekLast()
        if (last != null && (time - last.time !in 1..250 || pixels.size != last.pixels.size)) samples.clear()
        samples.addLast(Sample(time, pixels))
        if (samples.size > 16) samples.removeFirst()
        // 低帧率视频和逐张展示的幻灯片不能一直停留在检测中。
        if (samples.size < 5) {
            if (time - started >= 700) result = Result.CLEAR
            return result
        }
        val frames = ArrayList<FlashingImageDetector.Frame>(samples.size)
        var previous = samples.first
        for (sample in samples) {
            if (sample !== previous) frames.add(FlashingImageDetector.Frame(previous.pixels, (sample.time - previous.time).toInt()))
            previous = sample
        }
        // 单次播放时最后一帧没有下一次切换，其停留时间不参与判定。
        frames.add(FlashingImageDetector.Frame(pixels, 1))
        if (FlashingImageDetector.analyze(frames, 1).flashing) result = Result.FLASHING
        else if (samples.size >= 12 || time - samples.first.time >= 500) result = Result.CLEAR
        return result
    }
}
