package cn.lzlnb.litebox.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FlashingImageChecksTest {
    private fun staticImage() = FlashingImageChecks.Animation(
        listOf(FlashingImageDetector.Frame(intArrayOf(-1), 100)), 1,
    )

    @Test fun indexingStillWorksWhileAnAnimationIsBeingDecoded() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val indexed = CountDownLatch(1)
        FlashingImageChecks { _, _ -> }.use { checks ->
            try {
                checks.request("slow") {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    staticImage()
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                assertTrue(checks.lookup { indexed.countDown() })
                assertTrue(indexed.await(2, TimeUnit.SECONDS))
                assertEquals(FlashingImageChecks.State.PENDING, checks.state("slow"))
            } finally { release.countDown() }
        }
    }

    @Test fun repeatedBindsShareOneBackgroundTaskAndTheCompletedResult() {
        val calls = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        FlashingImageChecks { _, _ -> finished.countDown() }.use { checks ->
            checks.request("same-image") {
                calls.incrementAndGet()
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                staticImage()
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            repeat(1000) {
                assertEquals(FlashingImageChecks.State.PENDING, checks.state("same-image"))
                assertEquals(FlashingImageChecks.State.PENDING, checks.request("same-image") {
                    error("重复绑定不应解码")
                })
            }
            release.countDown()
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
            assertEquals(FlashingImageChecks.State.CLEAR, checks.request("same-image") { error("缓存命中不应解码") })
        }
    }

    @Test fun queueIsBoundedAndFailedDecodesAreCached() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        FlashingImageChecks { _, _ -> }.use { checks ->
            checks.request("active") {
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                staticImage()
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            repeat(16) { index -> checks.request("queued-$index") { staticImage() } }
            assertEquals(FlashingImageChecks.State.UNKNOWN, checks.request("overflow") { error("队列超限") })
            release.countDown()
        }

        val finished = CountDownLatch(1)
        FlashingImageChecks { _, _ -> finished.countDown() }.use { checks ->
            checks.request("bad-image") { error("不完整文件") }
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertEquals(FlashingImageChecks.State.UNAVAILABLE, checks.request("bad-image") { error("坏文件重复解码") })
        }
    }

    @Test fun closingDropsCachedAndQueuedWork() {
        val checks = FlashingImageChecks { _, _ -> }
        checks.close()
        assertTrue(!checks.lookup { error("已关闭的索引线程不应执行任务") })
        assertEquals(FlashingImageChecks.State.UNAVAILABLE, checks.state("image"))
        assertEquals(FlashingImageChecks.State.UNAVAILABLE, checks.request("image") { error("已关闭") })
    }

    @Test fun darkBackgroundCanDetectFlashingIndependently() {
        val finished = CountDownLatch(1)
        FlashingImageChecks { _, _ -> finished.countDown() }.use { checks ->
            checks.request("transparent") {
                FlashingImageChecks.Animation(
                    listOf(FlashingImageDetector.Frame(intArrayOf(-1), 30)), 0,
                    listOf(FlashingImageDetector.Frame(intArrayOf(-1), 30),
                        FlashingImageDetector.Frame(intArrayOf(-0x1000000), 30)),
                )
            }
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertEquals(FlashingImageChecks.State.FLASHING, checks.state("transparent"))
        }
    }

    @Test fun evictedPreviewCanBeDecodedAgain() {
        val finished = CountDownLatch(1)
        FlashingImageChecks { _, _ -> finished.countDown() }.use { checks ->
            checks.request("preview") { staticImage() }
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            checks.forget("preview")
            assertEquals(FlashingImageChecks.State.UNKNOWN, checks.state("preview"))
        }
    }
}
