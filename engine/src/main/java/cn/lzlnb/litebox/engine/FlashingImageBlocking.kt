package cn.lzlnb.litebox.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import cn.lzlnb.litebox.api.ShellRuntime
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.ref.WeakReference
import java.net.URL
import java.util.Collections
import java.util.WeakHashMap

/** 统一拦截聊天图片输出。定位结果按宿主版本缓存，图像判定在后台执行。 */
internal class FlashingImageBlocking(private val engine: BusinessEngine) {
    companion object { const val ID = "media.blockFlashingImages" }
    private val h = engine.utils
    private val main = Handler(Looper.getMainLooper())
    private val decoder = GifImageDecoder()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val badges = WeakHashMap<LinearLayout, Badge>()
    private data class Image(val path: String, val key: String, val resource: FlashingCardImages.ContentIndex.Resource? = null)
    private class Card(view: View, model: Any, val media: FlashingCardImages.Media, val cover: FlashingCardCover) {
        val target = WeakReference(view)
        val source = WeakReference(model)
        val urls get() = media.images
        var images = emptyList<Image>()
        var missingGif = false
        var waiting = true
        var retryPending = false
        var retried = false
        var checked: Image? = null
        var verifyingPlaceholder = false
    }
    private val cards = WeakHashMap<View, Card>()
    private val lookups = LinkedHashMap<Card, Int>()
    // QQ 会直接把缓存行放回列表，期间不一定重新调用 initArkView。
    private val resumeChecked = object : View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            val card = cards[view] ?: return
            card.checked?.let { verifyPlaceholder(card, it) }
        }
        override fun onViewDetachedFromWindow(view: View) {}
        override fun onLayoutChange(view: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            if (r - l != or - ol || b - t != ob - ot) onViewAttachedToWindow(view)
        }
    }
    private val models = WeakHashMap<View, WeakReference<Any>>()
    private val videos = FlashingCardVideo(engine, main) { view, label -> cards[view]?.cover?.video(label) }
    private var cardEntry = false
    private var ordinaryEntry = false
    private class Binding(val image: Image?) {
        var captured = false
        var player: WeakReference<Drawable>? = null
    }
    private data class Entry(val draw: Method, val file: Method?, val current: Method?, val animated: Method?,
        val status: Method? = null)
    private data class PlayerMethods(val start: Method, val stop: Method, val running: Method)
    private class Pause(val methods: PlayerMethods, @Volatile var resume: Boolean)
    private val bindings = WeakHashMap<Drawable, Binding>()
    private val sources = Collections.synchronizedMap(WeakHashMap<Drawable, String>())
    private val players = HashMap<Class<*>, PlayerMethods?>()
    private val paused = Collections.synchronizedMap(WeakHashMap<Drawable, Pause>())
    @Volatile private var account = ""
    @Volatile private var checks: FlashingImageChecks = newChecks()
    private val previews = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        override fun entryRemoved(evicted: Boolean, key: String, old: Bitmap, replacement: Bitmap?) {
            if (evicted) checks.forget(key)
        }
    }

    private fun invalidate(key: String) {
        if (key.startsWith("ark:")) {
            cards.values.toList().forEach { card ->
                if (card.images.any { it.key == key }) renderCard(card)
            }
            return
        }
        bindings.forEach { (drawable, bound) ->
            val image = bound.image ?: return@forEach
            if (image.key == key || checks.state(image.key) == FlashingImageChecks.State.UNKNOWN)
                drawable.invalidateSelf()
        }
    }

    private fun newChecks(): FlashingImageChecks {
        lateinit var scope: FlashingImageChecks
        scope = FlashingImageChecks { key, state ->
            main.post {
                if (checks !== scope || !engine.shell.sessionActive() || !engine.enabled(ID)) return@post
                if (state == FlashingImageChecks.State.FLASHING && previews.get(key) == null) scope.forget(key)
                if (state == FlashingImageChecks.State.CLEAR) {
                    previews.remove(key)
                    bindings.values.forEach { bound ->
                        if (bound.image?.key == key) bound.player?.get()?.let(::resume)
                    }
                }
                invalidate(key)
            }
        }
        return scope
    }

    private fun resume(drawable: Drawable) {
        val value = paused.remove(drawable) ?: return
        if (value.resume && drawable.isVisible) runCatching { h.call(value.methods.start, drawable) }
    }

    private fun reset() {
        clearBadges()
        videos.reset()
        cards.keys.toList().forEach(::clearCard)
        checks.close()
        checks = newChecks()
        previews.evictAll()
        synchronized(paused) { paused.keys.toList() }.forEach(::resume)
        bindings.values.forEach { it.captured = false }
    }

    private fun updateAccount() {
        val current = engine.shell.currentAccount()
        if (account == current) return
        reset()
        bindings.clear()
        if (account.isNotEmpty()) models.clear()
        account = current
    }

    private fun state(info: Image): FlashingImageChecks.State {
        val state = checks.state(info.key)
        if (state != FlashingImageChecks.State.UNKNOWN) return state
        val owner = account
        val scope = checks
        return scope.request(info.key) {
            check(info.resource?.unchanged() != false)
            decoder.decode(File(info.path), info.resource != null, {
                check(engine.shell.sessionActive() && engine.enabled(ID) && engine.shell.currentAccount() == owner)
            }, { bitmap ->
                main.post {
                    if (checks === scope && account == owner && engine.enabled(ID)) {
                        previews.put(info.key, bitmap)
                        invalidate(info.key)
                    } else bitmap.recycle()
                }
            }).also { check(info.resource?.unchanged() != false) }
        }
    }

    fun refresh() {
        main.post {
            clearBadges()
            if (!engine.shell.sessionActive()) {
                videos.reset()
                cards.keys.toList().forEach(::clearCard)
                models.clear()
                return@post
            }
            updateAccount()
            if (!engine.enabled(ID)) reset() else models.forEach { (view, model) ->
                if (view !in cards) model.get()?.let { bindCard(view, it) }
            }
            bindings.keys.forEach { it.invalidateSelf() }
        }
    }

    private fun entry(type: Class<*>): Entry {
        require(Drawable::class.java.isAssignableFrom(type))
        fun method(name: String, result: Class<*>) = runCatching { h.method(type, name, result) }.getOrElse {
            h.method(type, "", result)
        }
        // URL 与本地 File 的无参返回签名共同限定图片加载器，支持类名变化。
        method("getURL", URL::class.java)
        val file = method("getFileInLocal", File::class.java)
        require(!Modifier.isStatic(h.modifiers(file)))
        return Entry(h.method(type, "draw", Void.TYPE, Canvas::class.java), file,
            runCatching { h.method(type, "getCurrDrawable", Drawable::class.java) }.getOrNull(),
            runCatching { h.method(type, "isAnim", Boolean::class.javaPrimitiveType!!) }.getOrNull(),
            runCatching { h.method(type, "getStatus", Int::class.javaPrimitiveType!!) }.getOrNull())
    }

    private val url = runCatching { entry(h.type("com.tencent.image.URLDrawable")) }.getOrNull()
    private val libra = runCatching { playerEntry(h.type("com.tencent.libra.extension.gif.GifDrawable")) }.getOrNull()
    // QQ 9.2.10 的部分表情在子类实现 Animatable，文件构造和 draw 都由父类提供。
    private val imageGif = runCatching {
        val type = h.type("com.tencent.image.GifDrawable")
        h.method(type, "useAnimation", Boolean::class.javaPrimitiveType!!)
        fileDrawable(type)
    }.getOrNull()
    private val known = listOfNotNull(url, libra, imageGif,
        runCatching { playerEntry(h.type("com.tencent.component.media.gif.NewGifDrawable")) }.getOrNull())

    // 首次读取功能列表前先注册已知入口，避免等待其他功能定位期间漏掉播放器构造。
    fun installKnown() {
        if (known.isNotEmpty()) engine.install(ID) { register(known); ordinaryEntry = true }
        runCatching { FlashingCardImages.binding(h) }.getOrNull()?.let(::installCard)
    }

    private fun installCard(entry: Method) {
        installAdditional { registerCard(entry) }
        // 视频播放器与卡片视图独立安装，缺少播放器不影响 GIF。
        if (cardEntry) installAdditional { videos.install() }
    }

    private fun registerCard(entry: Method) {
        val chat = runCatching { h.type("com.tencent.ark.aio.BaseArkAppView") }.getOrNull()
        h.hook(entry, ShellRuntime.HookCallback { call ->
            if (Looper.myLooper() != main.looper) return@HookCallback
            val view = call.receiver() as? View ?: return@HookCallback
            if (chat?.isInstance(view) != true && !view.javaClass.name.contains(".aio.")) return@HookCallback
            runCatching {
                updateAccount()
                val model = call.arguments().firstOrNull()
                if (model == null) models.remove(view) else models[view] = WeakReference(model)
                bindCard(view, model)
            }.onFailure { engine.diagnostic("feature.card.$ID", "卡片绘制准备失败", it, true) }
        }, null)
        cardEntry = true
    }

    private fun bindCard(view: View, model: Any?) {
        val media = if (model != null && engine.shell.sessionActive() && engine.enabled(ID)) runCatching {
            FlashingCardImages.media(FlashingCardImages.metadata(h, model))
        }.onFailure { engine.diagnostic("feature.card.$ID", "卡片图片绑定失败", it, true) }.getOrNull() else null
        val previous = cards[view]
        if (previous != null && previous.source.get() === model && previous.media == media && !previous.missingGif) {
            previous.cover.rebind()
            previous.checked?.let { verifyPlaceholder(previous, it) }
            return
        }
        clearCard(view)
        if (model != null && media != null && (media.images.isNotEmpty() || media.videos.isNotEmpty())) {
            val card = Card(view, model, media, FlashingCardCover(view, model, h))
            cards[view] = card
            if (card.urls.isNotEmpty()) {
                card.cover.image(null, null)
                lookupCard(card, 0)
            }
        }
        videos.bind(view, media?.videos.orEmpty())
    }

    private fun clearCard(view: View) {
        val card = cards.remove(view) ?: return
        view.removeOnAttachStateChangeListener(resumeChecked)
        view.removeOnLayoutChangeListener(resumeChecked)
        lookups.remove(card)
        card.cover.remove(view)
    }

    private fun current(card: Card): Boolean {
        val view = card.target.get() ?: return false
        if (cards[view] !== card) return false
        if (engine.shell.sessionActive() && engine.shell.currentAccount() == account && engine.enabled(ID)) return true
        clearCard(view)
        return false
    }

    // 同一轮绑定共用一次只读索引查询，避免每条消息反复打开数据库。
    private fun lookupCard(card: Card, attempt: Int) {
        if (cards[card.target.get()] !== card) return
        if (lookups.isEmpty()) main.post { flushLookups() }
        lookups[card] = attempt
    }

    private fun flushLookups() {
        if (lookups.isEmpty()) return
        val batch = LinkedHashMap(lookups)
        lookups.clear()
        val scope = checks
        val owner = account
        val queued = scope.lookup {
            val files = runCatching {
                check(engine.shell.sessionActive() && engine.shell.currentAccount() == owner && engine.enabled(ID))
                val directory = FlashingCardImages.directory(h, engine.shell.context().filesDir)
                FlashingCardImages.cachedFiles(directory, batch.keys.flatMap { it.urls }.distinct())
            }.getOrDefault(emptyMap())
            for ((card, attempt) in batch) {
                if (checks !== scope || Thread.currentThread().isInterrupted) break
                val resolved = card.urls.mapNotNull { url ->
                    val file = files[url] ?: return@mapNotNull null
                    runCatching { url to scope.cardIndex.read(file) }.getOrNull()
                }.toMap()
                val images = resolved.values.mapNotNull { resource ->
                    resource.key?.let { Image(resource.file.path, "ark:$owner:$it", resource) }
                }.distinctBy { it.key }
                val poster = if (card.media.videos.isNotEmpty())
                    resolved.values.firstOrNull { it.key == null }?.let { FlashingCardCover.poster(it.file.path) } else null
                main.post {
                    if (checks !== scope || !current(card)) return@post
                    if (poster != null) card.cover.poster(poster)
                    card.images = images
                    val missing = card.urls.filterNot(resolved::containsKey)
                    val explicit = missing.any(FlashingCardImages::explicitGif)
                    card.waiting = missing.isNotEmpty() && attempt < (if (explicit) 10 else 6)
                    card.missingGif = !card.waiting && explicit
                    // 首次下载尚未落盘时尽早再查，慢网只重试仍绑定的卡片。
                    if (card.waiting) main.postDelayed({ lookupCard(card, attempt + 1) }, 40L shl minOf(attempt, 5))
                    renderCard(card)
                }
            }
        }
        if (!queued) main.postDelayed({ batch.forEach { (card, attempt) -> lookupCard(card, attempt) } }, 80)
    }

    private fun renderCard(card: Card) {
        if (!current(card)) return
        var pending = card.waiting
        var failed: Image? = null
        for (image in card.images) {
            when (state(image)) {
                FlashingImageChecks.State.FLASHING -> {
                    card.cover.image(previews.get(image.key), "闪图")
                    return
                }
                FlashingImageChecks.State.UNKNOWN -> {
                    if (!card.retryPending) {
                        card.retryPending = true
                        main.postDelayed({ card.retryPending = false; renderCard(card) }, 80)
                    }
                    return
                }
                FlashingImageChecks.State.PENDING -> {
                    pending = true
                    previews.get(image.key)?.let { card.cover.image(it, null) }
                }
                FlashingImageChecks.State.UNAVAILABLE -> failed = image
                FlashingImageChecks.State.CLEAR -> Unit
            }
        }
        if (pending) return
        if (failed != null && !card.retried) {
            card.retried = true
            card.waiting = true
            main.postDelayed({
                if (!current(card)) return@postDelayed
                for (image in card.images) {
                    if (checks.state(image.key) == FlashingImageChecks.State.UNAVAILABLE) checks.forget(image.key)
                }
                lookupCard(card, 0)
            }, 300)
            return
        }
        if (failed != null || card.missingGif) {
            // 资源暂不可用不代表命中频闪。保留首帧或宿主静态快照，重新绑定时再取文件。
            card.missingGif = true
            card.cover.image(failed?.let { previews.get(it.key) }, "静态预览")
            return
        }
        // 同一个 Ark 模型重新布局时复用正常结果，不反复盖上空白层。
        val checked = card.images.singleOrNull()?.takeIf {
            card.media.videos.isEmpty() && card.urls.size == 1 && checks.state(it.key) == FlashingImageChecks.State.CLEAR
        }
        card.checked = checked
        card.images = emptyList()
        card.cover.clearImage()
        if (checked != null) {
            card.target.get()?.let { view ->
                view.addOnAttachStateChangeListener(resumeChecked)
                view.addOnLayoutChangeListener(resumeChecked)
            }
            verifyPlaceholder(card, checked)
        }
    }

    private fun verifyPlaceholder(card: Card, image: Image) {
        val resource = image.resource ?: return
        if (card.verifyingPlaceholder) return
        card.verifyingPlaceholder = true
        main.postDelayed({
            card.verifyingPlaceholder = false
            val view = card.target.get() ?: return@postDelayed
            val scope = checks
            if (!resource.fits(view.width, view.height) || card.checked !== image || !current(card) ||
                scope.state(image.key) != FlashingImageChecks.State.CLEAR || !card.cover.placeholder(view)) return@postDelayed
            scope.lookup {
                val animation = FlashingCardCover.checkedAnimation(resource) ?: return@lookup
                main.post {
                    if (checks === scope && current(card) && card.checked === image && resource.fits(view.width, view.height) &&
                        scope.state(image.key) == FlashingImageChecks.State.CLEAR) card.cover.playChecked(view, animation)
                }
            }
        }, 450)
    }

    // 仅在入口缺失时由后台线程扫描，保留混淆版本的自动定位。
    fun installFallback() {
        if (!cardEntry) runCatching { FlashingCardImages.discover(h) }.onSuccess(::installCard)
            .onFailure { engine.diagnostic("feature.install.$ID", "卡片绘制入口未匹配", it, true) }
        if (url != null && libra != null) return
        val extra = mutableListOf<Entry>()
        if (url == null) runCatching {
            h.findSignature("", File::class.java)
                .mapNotNullTo(extra) { runCatching { entry(h.owner(it)) }.getOrNull() }
        }
        if (libra == null) runCatching {
            h.findSignature("", Void.TYPE, Canvas::class.java)
                .mapNotNullTo(extra) { runCatching { playerEntry(h.owner(it)) }.getOrNull() }
        }
        extra.removeAll { candidate -> known.any { it.draw == candidate.draw } }
        if (extra.isNotEmpty() || !ordinaryEntry && !cardEntry) installAdditional { register(extra) }
    }

    // 卡片、普通图片、补充入口独立提交。失败时保留已可用的拦截。
    private fun installAdditional(block: () -> Unit) {
        if (!ordinaryEntry && !cardEntry) return engine.install(ID, block)
        h.begin()
        try {
            block()
            h.commit()
        } catch (failure: Throwable) {
            h.rollback()
            engine.diagnostic("feature.install.$ID", "补充绘制入口安装失败", failure)
        }
    }

    private fun register(entries: List<Entry>) {
        check(entries.isNotEmpty()) { "聊天图片绘制入口未匹配" }
        entries.distinctBy { it.draw }.forEach { adapter ->
            if (adapter.file == null) {
                h.constructors(h.owner(adapter.draw)).filter { File::class.java in h.parameters(it) }.forEach { constructor ->
                    h.hook(constructor, null, ShellRuntime.HookCallback { call ->
                        val drawable = call.receiver() as? Drawable
                        val file = call.arguments().firstOrNull { it is File } as? File
                        if (drawable != null && file != null) sources[drawable] = file.path
                    })
                }
            }
            engine.hook(ID, adapter.draw, matches = { call ->
                if (Looper.myLooper() != main.looper) false else {
                    val binding = bindings[call.receiver()]
                    binding == null || binding.image != null
                }
            }) { call ->
                val drawable = call.receiver() as? Drawable ?: return@hook
                updateAccount()
                val binding = bindings[drawable] ?: bind(adapter, drawable)?.also { bindings[drawable] = it } ?: return@hook
                val image = binding.image ?: return@hook
                val status = state(image)
                if (status == FlashingImageChecks.State.CLEAR) return@hook
                if (!binding.captured) {
                    binding.captured = true
                    // 判定期间也只输出一张静态图，后台随后交付准确首帧。
                    capture(adapter, drawable, image.key)
                    pause(adapter, drawable, binding)
                }
                previews.get(image.key)?.takeUnless { it.isRecycled }?.let { bitmap ->
                    paint.alpha = drawable.alpha
                    paint.colorFilter = drawable.colorFilter
                    (call.arguments()[0] as Canvas).drawBitmap(bitmap, null, drawable.bounds, paint)
                    if (status == FlashingImageChecks.State.FLASHING) showBadge(drawable, image.key)
                }
                call.result(null)
            }
        }
    }

    private inner class Badge(column: LinearLayout, image: ImageView, source: Drawable, footer: View) :
        View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
        val parent = WeakReference(column)
        val view = WeakReference(image)
        val drawable = WeakReference(source)
        val row = WeakReference(footer)

        fun remove() {
            view.get()?.let {
                it.removeOnAttachStateChangeListener(this)
                it.removeOnLayoutChangeListener(this)
            }
            val column = parent.get() ?: return
            if (badges[column] === this) badges.remove(column)
            row.get()?.let { if (it.parent === column) column.removeView(it) }
        }

        private fun bound(): Boolean {
            val image = view.get() ?: return false
            val column = parent.get() ?: return false
            return image.isAttachedToWindow && row.get()?.parent === column &&
                drawable.get()?.let(::imageView) === image && columnOf(image) === column
        }

        private fun checkBinding() {
            if (!bound()) main.post { if (!bound()) remove() }
        }

        override fun onViewAttachedToWindow(v: View) = checkBinding()
        override fun onViewDetachedFromWindow(v: View) { main.post { if (!bound()) remove() } }
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) = checkBinding()
    }

    private fun imageView(drawable: Drawable): ImageView? {
        var callback = drawable.callback
        for (depth in 0 until 8) {
            if (callback is ImageView) return callback
            callback = (callback as? Drawable)?.callback ?: return null
        }
        return null
    }

    private fun columnOf(image: ImageView): LinearLayout? {
        var parent = image.parent
        repeat(8) {
            val view = parent as? View ?: return null
            if (view is LinearLayout && view.orientation == LinearLayout.VERTICAL) return view
            parent = view.parent
        }
        return null
    }

    private fun clearBadges() {
        badges.values.toList().forEach { it.remove() }
    }

    // 绘制期间不能改动宿主布局。下一轮再确认消息行没有被复用。
    private fun showBadge(drawable: Drawable, key: String) {
        val image = imageView(drawable) ?: return
        val column = columnOf(image) ?: return
        val current = badges[column]
        if (current?.drawable?.get() === drawable && current.view.get() === image && current.row.get()?.parent === column) return
        val scope = checks
        main.post {
            if (scope !== checks || !engine.shell.sessionActive() || !engine.enabled(ID) ||
                engine.shell.currentAccount() != account || scope.state(key) != FlashingImageChecks.State.FLASHING ||
                !image.isShown || imageView(drawable) !== image || columnOf(image) !== column) return@post
            if (badges[column] !== current) return@post
            runCatching {
                current?.remove()
                val config = engine.options["message.messageRevoke"] ?: JSONObject()
                val footer = RecallBadge.attachImage(column, image, config) ?: return@post
                val badge = Badge(column, image, drawable, footer)
                badges[column] = badge
                image.addOnAttachStateChangeListener(badge)
                image.addOnLayoutChangeListener(badge)
            }.onFailure { engine.diagnostic("feature.badge.$ID", "闪图标签添加失败", it, true) }
        }
    }

    private fun bind(adapter: Entry, drawable: Drawable): Binding? {
        val path = adapter.file?.let { (h.call(it, drawable) as? File)?.path } ?: sources[drawable] ?: return null
        if (!path.replace('\\', '/').contains("/chatpic/")) return Binding(null)
        // 加载占位期间不缓存结论，等文件及实际播放器就绪后再绑定。
        if (adapter.status != null && h.call(adapter.status, drawable) != 1) return null
        val animated = adapter.animated?.let { h.call(it, drawable) as Boolean }
        val current = adapter.current?.let { h.call(it, drawable) }
        if (animated == false && current !is Animatable) return if (adapter.status != null) Binding(null) else null
        return Binding(Image(path, "$account:$path"))
    }

    private fun playerEntry(type: Class<*>): Entry {
        require(Animatable::class.java.isAssignableFrom(type))
        return fileDrawable(type)
    }

    private fun fileDrawable(type: Class<*>): Entry {
        require(Drawable::class.java.isAssignableFrom(type))
        require(h.constructors(type).any { File::class.java in h.parameters(it) })
        return Entry(h.method(type, "draw", Void.TYPE, Canvas::class.java), null, null, null)
    }

    private fun capture(adapter: Entry, drawable: Drawable, key: String) {
        if (previews.get(key) != null) return
        val bounds = drawable.bounds
        if (bounds.isEmpty) return
        runCatching {
            val scale = minOf(1.0, 256.0 / maxOf(bounds.width(), bounds.height()))
            val bitmap = Bitmap.createBitmap(maxOf(1, (bounds.width() * scale).toInt()),
                maxOf(1, (bounds.height() * scale).toInt()), Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.scale(bitmap.width.toFloat() / bounds.width(), bitmap.height.toFloat() / bounds.height())
                canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
                h.invokeOriginal(adapter.draw, drawable, arrayOf(canvas))
                previews.put(key, bitmap)
            } catch (failure: Throwable) {
                bitmap.recycle()
                throw failure
            }
        }
    }

    /** 只用 Android 动画接口适配，失败时首帧输出仍由上层入口保证。 */
    private fun pause(adapter: Entry, drawable: Drawable, binding: Binding) {
        val player = if (adapter.current == null) drawable else
            runCatching { h.call(adapter.current, drawable) as? Drawable }.getOrNull() ?: return
        if (player !is Animatable) return
        binding.player = WeakReference(player)
        if (paused.containsKey(player)) return
        val type = player.javaClass
        if (!players.containsKey(type)) {
            players[type] = runCatching {
                val methods = PlayerMethods(h.method(type, "start", Void.TYPE), h.method(type, "stop", Void.TYPE),
                    h.method(type, "isRunning", Boolean::class.javaPrimitiveType!!))
                h.begin()
                try {
                    engine.hook(ID, methods.start, matches = { paused.containsKey(it.receiver()) }) {
                        paused[it.receiver()]?.resume = true
                        it.result(null)
                    }
                    h.commit()
                } catch (failure: Throwable) { h.rollback(); throw failure }
                methods
            }.getOrNull()
        }
        val methods = players[type] ?: return
        runCatching {
            paused[player] = Pause(methods, h.call(methods.running, player) as Boolean)
            h.call(methods.stop, player)
        }.onFailure { paused.remove(player) }
    }
}
