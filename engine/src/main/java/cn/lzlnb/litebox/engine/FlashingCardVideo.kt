package cn.lzlnb.litebox.engine

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.View
import cn.lzlnb.litebox.api.ShellRuntime
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** 只关联已绑定的聊天卡片和相同来源的 Ark 播放器，不拦截系统播放器或额外请求视频。 */
internal class FlashingCardVideo(private val engine: BusinessEngine, private val main: Handler,
    private val display: (View, String?) -> Unit) {
    private val h = engine.utils
    private val lock = Any()
    private class Card(val sources: List<String>) {
        var label: String? = null
        @Volatile var blocked = false
        @Volatile var current: Playback? = null
    }
    private class Playback(player: Any, val card: Card, val owner: String) {
        val player = WeakReference(player)
        @Volatile var sampler: FlashingVideoSampler? = null
        fun stop() { sampler?.close(); sampler = null }
    }
    private val cards = WeakHashMap<View, Card>()
    private val players = WeakHashMap<Any, Playback>()
    private val holders = WeakHashMap<Any, Playback>()
    private lateinit var pause: Method
    private var dispatch: Method? = null

    fun install() {
        val type = h.type("com.tencent.ark.ArkPlayer")
        val holder = h.type("com.tencent.ark.ArkPlayerSurfaceHolder")
        val output = h.fieldOfType(type, holder)
        val surface = h.fieldOfType(holder, Surface::class.java)
        val bool = Boolean::class.javaPrimitiveType!!
        val load = runCatching { h.method(type, "Load", bool, String::class.java) }
            .getOrElse { h.method(type, "", bool, String::class.java) }
        pause = h.method(type, "Pause", bool)
        dispatch = runCatching { h.method(h.type("com.tencent.ark.ArkDispatchQueue"), "asyncRun",
            Void.TYPE, String::class.java, Runnable::class.java) }.getOrNull()

        h.hook(load, null, ShellRuntime.HookCallback { call ->
            val player = call.receiver() ?: return@HookCallback
            release(player)
            if (call.result() != true || !enabled()) return@HookCallback
            val url = FlashingCardImages.source(call.arguments()[0] as? String ?: return@HookCallback) ?: return@HookCallback
            val renderer = h.read(output, player) ?: return@HookCallback
            val account = engine.shell.currentAccount()
            synchronized(lock) {
                val card = cards.values.firstOrNull { it.sources.any { source -> FlashingCardImages.sameResource(source, url) } }
                    ?: return@HookCallback
                val playback = Playback(player, card, account)
                players[player] = playback
                holders[renderer] = playback
            }
        })
        for (name in listOf("Play", "Resume")) {
            h.hook(h.method(type, name, bool), ShellRuntime.HookCallback { call ->
                val playback = synchronized(lock) { players[call.receiver()] } ?: return@HookCallback
                if (!enabled(playback)) return@HookCallback
                if (playback.card.blocked) call.result(false) else begin(playback)
            }, ShellRuntime.HookCallback { call ->
                if (call.result() == false) stop(call.receiver())
            })
        }
        for (method in listOf(pause, h.method(type, "Stop", bool))) {
            h.hook(method, null, ShellRuntime.HookCallback { call -> stop(call.receiver()) })
        }
        val int = Int::class.javaPrimitiveType!!
        listOfNotNull(
            runCatching { h.method(type, "onCompletion", Void.TYPE, MediaPlayer::class.java) }.getOrNull(),
            runCatching { h.method(type, "onError", bool, MediaPlayer::class.java, int, int) }.getOrNull()
        ).forEach { method ->
            h.hook(method, ShellRuntime.HookCallback { call -> stop(call.receiver()) }, null)
        }
        h.hook(h.method(type, "Destroy", Void.TYPE), ShellRuntime.HookCallback { call -> release(call.receiver()) }, null)
        h.hook(h.method(holder, "onFrameAvailable", Void.TYPE, SurfaceTexture::class.java), null,
            ShellRuntime.HookCallback { call ->
                val playback = synchronized(lock) { holders[call.receiver()] } ?: return@HookCallback
                val sampler = playback.sampler ?: return@HookCallback
                val target = h.read(surface, call.receiver()) as? Surface ?: return@HookCallback
                sampler.frame(target)
            })
    }

    fun bind(view: View, sources: List<String>) {
        // 同一条视频可能同时出现在多条消息里。共享判定，遮挡仍随每个视图独立移除。
        val next = synchronized(lock) {
            val previous = cards[view]
            if (previous?.sources == sources) {
                previous.label?.let { display(view, it) }
                return
            }
            cards.remove(view)
            if (previous != null && !cards.containsValue(previous)) {
                previous.current?.stop()
                previous.current = null
                players.values.removeAll { it.card === previous }
                holders.values.removeAll { it.card === previous }
            }
            if (sources.isEmpty()) null else (cards.values.firstOrNull { it.sources == sources } ?: Card(sources))
                .also { cards[view] = it }
        }
        display(view, next?.label)
    }

    fun reset() {
        synchronized(lock) {
            players.values.forEach { it.stop() }
            players.clear()
            holders.clear()
            cards.clear()
        }
    }

    private fun show(card: Card, label: String?) {
        card.label = label
        synchronized(lock) { cards.filterValues { it === card }.keys }.forEach { display(it, label) }
    }

    private fun enabled(playback: Playback? = null) = engine.shell.sessionActive() &&
        engine.enabled(FlashingImageBlocking.ID) && (playback == null || engine.shell.currentAccount() == playback.owner)

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == main.looper) block() else main.post(block)
    }

    private fun begin(playback: Playback) {
        val card = playback.card
        synchronized(lock) {
            if (playback.sampler != null || players[playback.player.get()] !== playback) return
            card.current?.stop()
            card.current = playback
            lateinit var sampler: FlashingVideoSampler
            sampler = FlashingVideoSampler { result ->
                main.post {
                    if (playback.sampler === sampler && card.current === playback && enabled(playback))
                        render(playback, result)
                }
            }
            playback.sampler = sampler
        }
        onMain {
            if (card.current === playback && playback.sampler != null && enabled(playback))
                render(playback, FlashingVideoWindow.Result.CHECKING)
        }
    }

    private fun render(playback: Playback, result: FlashingVideoWindow.Result) {
        val card = playback.card
        if (synchronized(lock) { !cards.containsValue(card) }) return
        if (result == FlashingVideoWindow.Result.CLEAR) {
            show(card, null)
            return
        }
        if (result == FlashingVideoWindow.Result.CHECKING) {
            show(card, "视频检测中")
            return
        }
        card.blocked = true
        show(card, if (result == FlashingVideoWindow.Result.FLASHING) "已拦截频闪视频" else "视频已遮挡")
        val player = playback.player.get() ?: return
        val action = Runnable {
            if (synchronized(lock) { players[player] === playback } && enabled(playback))
                runCatching { h.call(pause, player) }
        }
        val queue = dispatch
        if (queue == null) action.run()
        else runCatching { h.call(queue, null, h.get(player, "mQueueKey"), action) }.onFailure { action.run() }
    }

    private fun stop(player: Any?, remove: Boolean = false) {
        val playback = synchronized(lock) {
            val item = players[player] ?: return
            if (remove) {
                players.remove(player)
                holders.values.removeAll { it === item }
            }
            item.stop()
            if (item.card.current === item) item.card.current = null
            item
        }
        onMain {
            val card = playback.card
            if (!card.blocked && card.current == null) show(card, null)
        }
    }

    private fun release(player: Any?) = stop(player, true)
}
