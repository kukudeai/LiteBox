package cn.lzlnb.litebox.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashingImageDetectorTest {
    private fun frame(color: Int, durationMs: Int = 30) =
        FlashingImageDetector.Frame(IntArray(100) { color }, durationMs)

    private fun gray(level: Int) = -0x1000000 or (level * 0x010101)

    private fun rotatingIcon(ms: Int = 200): List<FlashingImageDetector.Frame> {
        val colors = intArrayOf(0xffff8080.toInt(), 0xffffff80.toInt(), 0xff80ff80.toInt(), 0xff8080ff.toInt())
        return listOf("0123", "2031", "3210", "1302").map { order ->
            FlashingImageDetector.Frame(IntArray(4) { colors[order[it].digitToInt()] }, ms, width = 2)
        }
    }

    @Test fun slowQuarterTurnsAreMotionInEitherDirection() {
        val icon = rotatingIcon()
        val result = FlashingImageDetector.analyze(icon, 0)
        assertFalse(result.flashing)
        assertEquals(1.0, result.peakReversingArea, 0.0)
        assertEquals(3, result.reversalsInWindow)
        assertFalse(FlashingImageDetector.analyze(icon.reversed(), 0).flashing)
        assertFalse(FlashingImageDetector.analyze(icon + icon, 1).flashing)
        assertTrue(FlashingImageDetector.analyze(icon.map { it.copy(width = 0) }, 0).flashing)
    }

    @Test fun rotationRequiresAnActualSquareCanvas() {
        val larger = rotatingIcon().map { frame ->
            frame.copy(argb = IntArray(16) { frame.argb[(it / 8) * 2 + (it % 4) / 2] }, width = 4)
        }
        assertFalse(FlashingImageDetector.analyze(larger, 0).flashing)
        assertTrue(FlashingImageDetector.analyze(larger.map { it.copy(width = 8) }, 0).flashing)
    }

    @Test fun fastOrInterruptedRotationDoesNotBypassFlashingDetection() {
        assertTrue(FlashingImageDetector.analyze(rotatingIcon(40), 0).flashing)
        val icon = rotatingIcon()
        assertTrue(FlashingImageDetector.analyze(icon.dropLast(1) + icon[1], 0).flashing)
        assertTrue(FlashingImageDetector.analyze(icon + icon[0].copy(durationMs = 40) + icon.drop(1), 0).flashing)
    }

    @Test fun alternatingCheckerboardStillFlashesEvenIfItLooksLikeQuarterTurns() {
        val checker = rotatingIcon().map { frame ->
            frame.copy(argb = frame.argb.map { if ((it shr 8 and 255) > 200) -1 else gray(0) }.toIntArray())
        }
        assertTrue(FlashingImageDetector.analyze(checker, 0).flashing)
    }

    @Test fun rapidFourFrameLoopCanFlashWithoutReversingMostPixels() {
        val loop = listOf(200, 100, 210, 245).map { level ->
            FlashingImageDetector.Frame(IntArray(100) { gray(if (it < 45) level else 180) }, 20)
        }
        val result = FlashingImageDetector.analyze(loop, 0)
        assertTrue(result.flashing)
        assertEquals(0.45, result.peakReversingArea, 0.0)
        assertFalse(FlashingImageDetector.analyze(loop, 1).flashing)
    }

    @Test fun fastBrightCenterAndWeakerSurroundingPulseAreDetectedTogether() {
        val center = intArrayOf(210, 85, 200, 110, 220)
        val surround = intArrayOf(100, 78, 104, 80, 110)
        val loop = center.indices.map { i ->
            FlashingImageDetector.Frame(IntArray(100) { pixel ->
                gray(when {
                    pixel < 15 -> center[i]
                    pixel < 35 -> surround[i]
                    else -> 60
                })
            }, 30)
        }
        val result = FlashingImageDetector.analyze(loop, 0)
        assertTrue(result.flashing)
        assertEquals(0.15, result.peakReversingArea, 0.0)
        assertFalse(FlashingImageDetector.analyze(loop, 1).flashing)
        assertFalse(FlashingImageDetector.analyze(loop.map { it.copy(durationMs = 150) }, 0).flashing)
    }

    @Test fun fastMotionWithBalancedBrightnessAndLowContrastPulsesStayClear() {
        val moving = listOf(0, 25).map { start ->
            FlashingImageDetector.Frame(IntArray(100) { gray(if (it in start until start + 25) 255 else 0) }, 30)
        }
        assertFalse(FlashingImageDetector.analyze(moving, 0).flashing)
        assertFalse(FlashingImageDetector.analyze(listOf(frame(gray(90)), frame(gray(115))), 0).flashing)
    }

    @Test fun loopingTwoFrameInversionIsDetectedAcrossTheLoopBoundary() {
        val result = FlashingImageDetector.analyze(listOf(frame(-0x1000000), frame(-1)), 0)
        assertTrue(result.flashing)
        assertEquals(1.0, result.peakReversingArea, 0.0)
        assertEquals(3, result.reversalsInWindow)
    }

    @Test fun similarBrightnessColorsAreDetectedThroughRgbReversals() {
        // 红和深绿的加权亮度均约 54，RGB 差异明显。
        val result = FlashingImageDetector.analyze(listOf(frame(0xffff0000.toInt()), frame(0xff004b00.toInt())), 0)
        assertTrue(result.flashing)
    }

    @Test fun sixColorCycleRetainsChannelDirectionAcrossUnchangedChannels() {
        val colors = intArrayOf(0xffff0000.toInt(), 0xffffff00.toInt(), 0xff00ff00.toInt(),
            0xff00ffff.toInt(), 0xff0000ff.toInt(), 0xffff00ff.toInt())
        assertTrue(FlashingImageDetector.analyze(colors.map { frame(it) }, 0).flashing)
    }

    @Test fun slowChangesAndSinglePlaybackDoNotAccumulateExtraLoops() {
        val onePass = listOf(frame(-0x1000000), frame(-1))
        assertFalse(FlashingImageDetector.analyze(onePass, 1).flashing)
        assertFalse(FlashingImageDetector.analyze(onePass, 2).flashing)
        assertTrue(FlashingImageDetector.analyze(onePass, 3).flashing)
        assertFalse(FlashingImageDetector.analyze(listOf(frame(-0x1000000, 600), frame(-1, 600)), 0).flashing)
        assertFalse(FlashingImageDetector.analyze(listOf(frame(-1)), 0).flashing)
    }

    @Test fun smallAreaMotionDoesNotMeetTheAreaThreshold() {
        val dark = frame(-0x1000000)
        val moving = FlashingImageDetector.Frame(IntArray(100) { if (it < 20) -1 else -0x1000000 }, 30)
        val result = FlashingImageDetector.analyze(listOf(dark, moving), 0)
        assertFalse(result.flashing)
        assertEquals(0.2, result.peakReversingArea, 0.0)
    }

    @Test fun widelySpacedBurstsDoNotAccumulateIntoOneWindow() {
        val frames = listOf(frame(-0x1000000), frame(-1), frame(-0x1000000, 1500))
        assertFalse(FlashingImageDetector.analyze(frames, 0).flashing)
    }

    @Test(expected = IllegalArgumentException::class)
    fun transparentPixelsRequireBackgroundComposition() {
        FlashingImageDetector.analyze(listOf(frame(0x00ffffff), frame(-1)), 0)
    }
}
