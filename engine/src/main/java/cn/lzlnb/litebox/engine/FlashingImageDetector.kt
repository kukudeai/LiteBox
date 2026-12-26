package cn.lzlnb.litebox.engine

import java.util.ArrayDeque
import kotlin.math.abs

/** 根据动图的完整合成帧，识别大面积颜色翻转和高频明暗脉冲。 */
internal object FlashingImageDetector {
    // 只有 GIF 解码器提供采样宽度。视频及其他没有空间信息的输入仍逐像素判定。
    data class Frame(val argb: IntArray, val durationMs: Int, val width: Int = 0)

    /** 面积为强翻转像素占比，次数为相应时间窗口内的翻转峰值。 */
    data class Result(
        val flashing: Boolean,
        val peakReversingArea: Double,
        val reversalsInWindow: Int,
    )

    private const val SLOW_TURN_MS = 200
    private const val RGB_DELTA = 60
    private const val MINIMUM_AREA = 0.60
    private const val MAXIMUM_REVERSAL_GAP_MS = 250L
    private const val WINDOW_MS = 1000L
    private const val MINIMUM_REVERSALS = 3
    private const val PULSE_WINDOW_MS = 500L
    private const val MINIMUM_PULSES = 5
    private const val PULSE_STRONG_AREA = 0.10
    private const val PULSE_CHANGED_AREA = 0.25
    private const val PULSE_PIXEL_DELTA = 16
    private const val PULSE_MEAN_DELTA = 12

    /**
     * frames 按播放顺序传入，必须已经处理局部帧、透明背景和帧清除方式。
     * 每帧使用相同的画布和采样位置，建议等比例缩小到最长边 64 像素。
     * 调用方解码时也应限制到 512 帧、每帧 4096 个像素，超限返回未完成判定。
     * durationMs 使用解码器实际采用的正数停留时间，解码失败由调用方处理。
     * playCount 为总播放次数，0 表示无限循环，1 表示只播放一次。
     * GIF 循环扩展中的有限重复次数，需要由调用方换算为总播放次数。
     */
    fun analyze(frames: List<Frame>, playCount: Int): Result {
        require(frames.isNotEmpty() && frames.size <= 512) { "动图帧数超出判定范围" }
        require(playCount >= 0) { "播放次数必须大于或等于零" }
        val pixelCount = frames.first().argb.size
        require(pixelCount in 1..4096) { "请先缩小动图帧" }
        for (frame in frames) {
            require(frame.argb.size == pixelCount && frame.durationMs > 0) { "帧尺寸或停留时间无效" }
        }
        if (frames.size == 1) return Result(false, 0.0, 0)

        val cycleMs = frames.sumOf { it.durationMs.toLong() }
        // 再观察循环接缝之后的一秒，并保留翻转所需的前一次变化。
        val observationMs = cycleMs + WINDOW_MS + MAXIMUM_REVERSAL_GAP_MS
        val neededPlays = 2L + (WINDOW_MS + MAXIMUM_REVERSAL_GAP_MS) / cycleMs
        val plays = if (playCount == 0) neededPlays else minOf(neededPlays, playCount.toLong())
        val visits = frames.size.toLong() * plays

        // 四个通道依次为亮度、R、G、B。每个像素分别保留上一次明显变化的方向和时间。
        val directions = Array(4) { IntArray(pixelCount) }
        val changedAt = Array(4) { LongArray(pixelCount) }
        val thresholds = intArrayOf(50, RGB_DELTA, RGB_DELTA, RGB_DELTA)
        val deltas = IntArray(4)
        val events = ArrayDeque<Long>()
        val pulses = ArrayDeque<Long>()
        var previousDirection = 0
        var previous = frames.first()
        var timeMs = 0L
        var peakArea = 0.0
        var peakEvents = 0

        for (visit in 1L until visits) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("闪图判定已取消")
            timeMs += previous.durationMs
            if (timeMs > observationMs) break
            val current = frames[(visit % frames.size).toInt()]
            var reversingPixels = 0
            var changedPixels = 0
            var brightnessDelta = 0

            for (pixel in 0 until pixelCount) {
                val before = previous.argb[pixel]
                val after = current.argb[pixel]
                require(before ushr 24 == 255 && after ushr 24 == 255) { "请先按显示背景合成透明像素" }
                val redBefore = before ushr 16 and 255
                val greenBefore = before ushr 8 and 255
                val blueBefore = before and 255
                val redAfter = after ushr 16 and 255
                val greenAfter = after ushr 8 and 255
                val blueAfter = after and 255
                deltas[0] = ((54 * redAfter + 183 * greenAfter + 19 * blueAfter) shr 8) -
                    ((54 * redBefore + 183 * greenBefore + 19 * blueBefore) shr 8)
                brightnessDelta += deltas[0]
                if (abs(deltas[0]) >= PULSE_PIXEL_DELTA) changedPixels++
                deltas[1] = redAfter - redBefore
                deltas[2] = greenAfter - greenBefore
                deltas[3] = blueAfter - blueBefore

                var reversing = false
                for (channel in 0 until 4) {
                    val delta = deltas[channel]
                    if (abs(delta) < thresholds[channel]) continue
                    val direction = if (delta > 0) 1 else -1
                    if (directions[channel][pixel] == -direction &&
                        timeMs - changedAt[channel][pixel] <= MAXIMUM_REVERSAL_GAP_MS
                    ) reversing = true
                    directions[channel][pixel] = direction
                    changedAt[channel][pixel] = timeMs
                }
                if (reversing) reversingPixels++
            }

            val area = reversingPixels.toDouble() / pixelCount
            peakArea = maxOf(peakArea, area)
            if (area >= MINIMUM_AREA) {
                while (events.isNotEmpty() && timeMs - events.first > WINDOW_MS) events.removeFirst()
                events.addLast(timeMs)
                peakEvents = maxOf(peakEvents, events.size)
                if (events.size >= MINIMUM_REVERSALS) {
                    return Result(!isSlowRotation(frames), peakArea, events.size)
                }
            }
            // 局部强闪常伴随周围较弱的明暗变化。要求相邻两次整图亮度变化方向相反，
            // 并单独统计高频窗口，避免把小范围动作、平移或偶发切镜累计成频闪。
            val direction = when {
                changedPixels < pixelCount * PULSE_CHANGED_AREA -> 0
                brightnessDelta >= pixelCount * PULSE_MEAN_DELTA -> 1
                brightnessDelta <= -pixelCount * PULSE_MEAN_DELTA -> -1
                else -> 0
            }
            if (direction != 0 && direction == -previousDirection && area >= PULSE_STRONG_AREA &&
                previous.durationMs <= MAXIMUM_REVERSAL_GAP_MS) {
                while (pulses.isNotEmpty() && timeMs - pulses.first > PULSE_WINDOW_MS) pulses.removeFirst()
                pulses.addLast(timeMs)
                peakEvents = maxOf(peakEvents, pulses.size)
                if (pulses.size >= MINIMUM_PULSES) return Result(true, peakArea, pulses.size)
            }
            previousDirection = direction
            previous = current
        }
        return Result(false, peakArea, peakEvents)
    }

    // 四色小图每转 90° 都可能在全部采样点反向变色。只接受整段严格同向的慢速旋转，
    // 不能仅凭平均亮度不变放行，棋盘格反色的平均亮度也不变。
    private fun isSlowRotation(frames: List<Frame>): Boolean {
        val side = frames.first().width
        val start = frames.first().argb
        if (side !in 2..64 || side * side != start.size || frames.size % 4 != 0 ||
            frames.any { it.width != side || it.durationMs < SLOW_TURN_MS }) return false

        // 半圈后大部分位置必须换成明显不同的颜色，排除两种画面交替及微小色差。
        val opposite = frames[2].argb
        var changed = 0
        for (i in start.indices) {
            val a = start[i]
            val b = opposite[i]
            if (abs((a shr 16 and 255) - (b shr 16 and 255)) >= RGB_DELTA ||
                abs((a shr 8 and 255) - (b shr 8 and 255)) >= RGB_DELTA ||
                abs((a and 255) - (b and 255)) >= RGB_DELTA) changed++
        }
        if (changed < start.size * MINIMUM_AREA) return false

        fun matches(clockwise: Boolean): Boolean {
            for (i in frames.indices) {
                val before = frames[i].argb
                val after = frames[(i + 1) % frames.size].argb
                for (y in 0 until side) for (x in 0 until side) {
                    val target = if (clockwise) x * side + side - 1 - y else (side - 1 - x) * side + y
                    if (before[y * side + x] != after[target]) return false
                }
            }
            return true
        }
        return matches(true) || matches(false)
    }
}
