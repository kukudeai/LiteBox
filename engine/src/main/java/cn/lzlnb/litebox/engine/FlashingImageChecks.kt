package cn.lzlnb.litebox.engine

import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 会话内复用。聊天绑定只查状态，首次请求在单独线程解码并判定。 */
internal class FlashingImageChecks(private val onResult: (String, State) -> Unit) : AutoCloseable {
    enum class State { UNKNOWN, PENDING, FLASHING, CLEAR, UNAVAILABLE }

    data class Animation(val frames: List<FlashingImageDetector.Frame>, val playCount: Int,
        val darkFrames: List<FlashingImageDetector.Frame>? = null)

    private class Entry {
        @Volatile var state = State.PENDING
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val completed = ArrayDeque<String>()
    private val lock = Any()
    @Volatile private var closed = false
    private var pending = 0
    private fun queue(name: String) = ThreadPoolExecutor(
        1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(16),
        { task -> Thread(task, name).apply { isDaemon = true; priority = Thread.MIN_PRIORITY } },
        ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }
    private val worker = queue("LiteBox-ImageCheck")
    private val indexWorker = queue("LiteBox-CardIndex")
    val cardIndex by lazy { FlashingCardImages.ContentIndex() }

    /** 高频入口只查内存。key 由调用方提供，需在当前账号内稳定标识图片。 */
    fun state(contentKey: String): State = if (closed) State.UNAVAILABLE else entries[contentKey]?.state ?: State.UNKNOWN

    /** 独立查索引和文件头，让静图不必等前面的 GIF 解码完成。 */
    fun lookup(task: () -> Unit): Boolean {
        if (closed) return false
        return try {
            indexWorker.execute { if (!closed) task() }
            true
        } catch (_: RejectedExecutionException) { false }
    }

    /** 首帧缓存淘汰时一并丢弃已完成结论，下一次出现可重新取得首帧。 */
    fun forget(contentKey: String) = synchronized(lock) {
        val entry = entries[contentKey]
        if (entry != null && entry.state != State.PENDING) {
            entries.remove(contentKey, entry)
            completed.remove(contentKey)
        }
    }

    /**
     * 同一内容合并为一个任务，缓存最多保留 256 个已完成结果，另有至多 17 个待完成任务。
     * decode 在工作线程执行，负责按文件头识别格式、正确合成并缩小帧。
     * 队列满时返回 UNKNOWN，后续出现该图片时可以再次请求。
     * onResult 在工作线程通知，调用方刷新界面时需复检会话及消息绑定。
     */
    fun request(contentKey: String, decode: () -> Animation): State {
        if (closed) return State.UNAVAILABLE
        entries[contentKey]?.let { return it.state }
        synchronized(lock) {
            if (closed) return State.UNAVAILABLE
            entries[contentKey]?.let { return it.state }
            if (pending >= 17) return State.UNKNOWN
            val entry = Entry()
            entries[contentKey] = entry
            pending++
            try {
                worker.execute {
                    var result: FlashingImageDetector.Result? = null
                    try {
                        val animation = decode()
                        result = FlashingImageDetector.analyze(animation.frames, animation.playCount)
                        if (!result.flashing && animation.darkFrames != null)
                            result = FlashingImageDetector.analyze(animation.darkFrames, animation.playCount)
                    } catch (_: Exception) {
                        // 解码失败单独缓存，避免同一坏文件在每次绑定时反复排队。
                    } catch (_: OutOfMemoryError) {
                        // 系统 GIF 解码器拒绝分配时仍返回未完成判定，不中断宿主进程。
                    } finally {
                        finish(contentKey, entry, result)
                    }
                }
            } catch (_: RejectedExecutionException) {
                entries.remove(contentKey, entry)
                pending--
                return State.UNKNOWN
            }
            return entry.state
        }
    }

    private fun finish(contentKey: String, entry: Entry, result: FlashingImageDetector.Result?) {
        val state = when {
            result == null -> State.UNAVAILABLE
            result.flashing -> State.FLASHING
            else -> State.CLEAR
        }
        synchronized(lock) {
            if (closed) return
            entry.state = state
            pending--
            completed.addLast(contentKey)
            if (completed.size > 256) entries.remove(completed.removeFirst())
        }
        if (!closed) runCatching { onResult(contentKey, state) }
    }

    /** 退出作用域时关闭，取消排队任务并释放本会话缓存。 */
    override fun close() {
        synchronized(lock) {
            closed = true
            indexWorker.shutdownNow()
            worker.shutdownNow()
            entries.clear()
            completed.clear()
            pending = 0
        }
    }
}
