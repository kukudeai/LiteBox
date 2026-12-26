package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.engine.FlashingVideoWindow.Result
import org.junit.Assert.*
import org.junit.Test

class FlashingVideoWindowTest {
    private fun frame(value: Int) = IntArray(32 * 18) { -0x1000000 or value * 0x010101 }
    private fun alternate(index: Int) = frame(if (index % 2 == 0) 35 else 218)

    @Test fun rapidlyInvertingVideoIsDetectedBeforeUnmasking() {
        val window = FlashingVideoWindow()
        repeat(4) { assertEquals(Result.CHECKING, window.add(it * 20L, alternate(it))) }
        assertEquals(Result.FLASHING, window.add(80, alternate(4)))
        assertEquals(Result.FLASHING, window.add(100, frame(100)))
    }

    @Test fun slowOrSingleCutDoesNotCreateALoop() {
        val window = FlashingVideoWindow()
        repeat(20) { window.add(it * 40L, frame(if (it < 8) 10 else 245)) }
        assertEquals(Result.CLEAR, window.result)
        val buffered = FlashingVideoWindow()
        repeat(12) { buffered.add(it * 500L, alternate(it)) }
        assertEquals(Result.CLEAR, buffered.result)
    }

    @Test fun normalStartStillCatchesSubsequentFlashing() {
        val window = FlashingVideoWindow()
        repeat(24) { window.add(it * 30L, frame(100 + it)) }
        assertEquals(Result.CLEAR, window.result)
        repeat(7) { window.add(750 + it * 84L, alternate(it)) }
        assertEquals(Result.FLASHING, window.result)
    }

    @Test fun pauseDoesNotJoinUnrelatedReversals() {
        val window = FlashingVideoWindow()
        repeat(4) { window.add(it * 40L, alternate(it)) }
        repeat(4) { window.add(2000 + it * 40L, alternate(it)) }
        assertNotEquals(Result.FLASHING, window.result)
    }
}
