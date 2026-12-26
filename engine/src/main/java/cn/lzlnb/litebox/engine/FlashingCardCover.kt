package cn.lzlnb.litebox.engine

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.Animatable
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import cn.lzlnb.litebox.api.HookAccess
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.roundToInt

/** 同一张卡的封面和视频共用一层静态画面，不修改聊天布局或点击区域。 */
internal class FlashingCardCover(view: View, model: Any, private val h: HookAccess) :
    Drawable(), Drawable.Callback, View.OnLayoutChangeListener, View.OnAttachStateChangeListener {
    private val unit = view.resources.displayMetrics.density
    private val host = WeakReference(view)
    private val source = WeakReference(model)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { textSize = 10 * unit }
    private val box = RectF()
    private val dark = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private var covered = false
    private var checkingImage = false
    private var imageLabel: String? = null
    private var videoLabel: String? = null
    private var description: CharSequence? = null
    private var announced: String? = null
    private var frame: Bitmap? = null
    private var poster: Bitmap? = null
    private var snapshot: Bitmap? = null
    private var replacement: Drawable? = null
    private val outline = Path()
    private var crop: Float? = null
    private var hidden: WeakReference<View>? = null
    private var originalAlpha = 1f
    private var paused = false
    private var tries = 0
    private val settle = Runnable { settle() }

    /** Ark 有时在文件已写完后仍停在灰色图标。只读回小样，保留原本已渲染的卡片。 */
    fun placeholder(view: View): Boolean = runCatching {
        if (covered || !view.isShown || !view.isAttachedToWindow || boundModel(view) == null) return false
        val child = renderer(view) ?: return false
        if (child.width != view.width || child.height != view.height || child.alpha == 0f) return false
        val sample = if (child is TextureView) child.getBitmap(64, 64) ?: return false
        else Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.scale(64f / view.width, 64f / view.height)
            child.draw(canvas)
        }
        val pixels = IntArray(4096)
        sample.getPixels(pixels, 0, 64, 0, 0, 64, 64)
        sample.recycle()
        FlashingCardImages.placeholder(pixels)
    }.getOrDefault(false)

    fun playChecked(view: View, animation: Drawable) {
        if (animation !is Animatable || !placeholder(view)) return
        // 只在原有占位区域画，宿主点击、布局与状态栏均不改动。
        covered = true
        replacement = animation
        setBounds(0, 0, view.width, view.height)
        view.addOnLayoutChangeListener(this)
        view.addOnAttachStateChangeListener(this)
        view.overlay.add(this)
        animation.callback = this
        animation.start()
    }

    override fun invalidateDrawable(who: Drawable) = invalidateSelf()
    override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) = scheduleSelf(what, time)
    override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)

    fun image(preview: Bitmap?, label: String?) {
        checkingImage = true
        if (preview != null && frame !== preview) {
            frame = preview
            snapshot = null
            crop = null
            rebind()
        }
        imageLabel = label
        update()
    }

    fun poster(preview: Bitmap) {
        poster = preview
        if (frame == null) snapshot = null
        invalidateSelf()
    }

    fun clearImage() {
        checkingImage = false
        frame = null
        imageLabel = null
        update()
    }

    fun video(label: String?) {
        videoLabel = label
        update()
    }

    private fun update() {
        val view = host.get() ?: return
        if (!checkingImage && videoLabel == null) {
            remove(view)
            return
        }
        val label = imageLabel ?: videoLabel?.takeUnless { it == "视频检测中" }
        if (!covered) {
            covered = true
            setBounds(0, 0, view.width, view.height)
            view.addOnLayoutChangeListener(this)
            view.addOnAttachStateChangeListener(this)
            view.overlay.add(this)
            rebind()
        }
        val next = if (label == "闪图") "已拦截闪图" else label
        if (next != announced) {
            if (announced != null && view.contentDescription == announced) view.contentDescription = description
            if (next != null) {
                description = view.contentDescription
                view.contentDescription = next
            }
            announced = next
            if (imageLabel != null) rebind()
        }
        invalidateSelf()
    }

    fun rebind() {
        if (!covered || replacement != null) return
        val view = host.get() ?: return
        tries = 0
        view.removeCallbacks(settle)
        // initArkView 返回后才是本次绑定的绘制子控件。
        view.postOnAnimation(settle)
    }

    private fun restoreRenderer() {
        hidden?.get()?.let { if (it.alpha == 0f) it.alpha = originalAlpha }
        hidden = null
    }

    private fun renderer(view: View): View? {
        val group = view as? ViewGroup ?: return null
        val child = runCatching { h.get(view, "mArkView") as? View }.getOrNull()
        if (child?.parent === group) return child
        return (0 until group.childCount).map(group::getChildAt).singleOrNull { it is TextureView }
    }

    // QQ 的毛玻璃取样可能绕过 ViewOverlay。只暂停仍与本条消息互相绑定的 Ark 实例。
    private fun boundModel(view: View): Any? = runCatching {
        val model = source.get() ?: return null
        val impl = h.get(model, "mViewImpl") ?: return null
        model.takeIf { h.get(impl, "mArkView") === view && h.get(impl, "mArkViewModel") === model &&
            h.get(model, "mHasLoaded") == true && h.get(model, "mAttached") == true }
    }.getOrNull()

    private fun activate(view: View, active: Boolean): Boolean {
        val model = boundModel(view) ?: return false
        return runCatching {
            if (h.get(model, "mContainer") == null || h.get(model, "mIsActivated") == active) return false
            val flag = Boolean::class.javaPrimitiveType!!
            h.call(h.method(model.javaClass, "activateView", Void.TYPE, flag, flag), model, active, false)
            true
        }.getOrDefault(false)
    }

    private fun settle() {
        val view = host.get() ?: return
        if (!covered || !view.isAttachedToWindow) return
        val child = renderer(view)
        if (hidden?.get() !== child) {
            restoreRenderer()
            if (child != null) {
                originalAlpha = child.alpha
                hidden = WeakReference(child)
                child.alpha = 0f
            }
        }
        val image = frame
        val composite = image != null && !sameShape(image, view.width, view.height)
        // 下载、索引或解码较慢时只取一次已经绘制的画面。解码首帧到达后会替换这张快照。
        val needsSnapshot = composite && crop == null ||
            image == null && poster == null && (checkingImage || videoLabel != null)
        // 混排时保留整卡；满幅裁剪时只取宿主的裁剪位置，绝不把随机采到的反色帧当首帧。
        if (child != null && snapshot == null && needsSnapshot && tries > 0 && boundModel(view) != null &&
            child.width == view.width && child.height == view.height) {
            capture(child)?.let { rendered ->
                if (image != null && composite) crop = findCrop(image, rendered)
                if (crop != null) rendered.recycle() else snapshot = rendered
                invalidateSelf()
            }
        }
        if (imageLabel == "闪图" && tries > 0 && (snapshot != null || crop != null || !composite || tries >= 3)) {
            if (activate(view, false)) paused = true
        }
        val waitingForContent = needsSnapshot && snapshot == null && crop == null
        val waitingForPause = imageLabel == "闪图" && (tries == 0 || !paused)
        if (tries < 4 && (child == null || waitingForContent || waitingForPause)) {
            view.postDelayed(settle, 65L shl tries++)
        }
    }

    private fun findCrop(image: Bitmap, rendered: Bitmap): Float? {
        // 同比缩小到最长边 80，沿溢出轴找出静态首帧在实际卡片里的取景范围。
        val unit = 80f / maxOf(image.width, image.height)
        val w = (image.width * unit).roundToInt()
        val h = (image.height * unit).roundToInt()
        val ratio = minOf(w.toFloat() / rendered.width, h.toFloat() / rendered.height)
        val width = (rendered.width * ratio).roundToInt()
        val height = (rendered.height * ratio).roundToInt()
        if (width < 8 || height < 8) return null
        fun thumbnail(input: Bitmap, x: Int, y: Int): IntArray {
            val small = Bitmap.createScaledBitmap(input, x, y, true)
            val pixels = IntArray(x * y)
            small.getPixels(pixels, 0, x, 0, 0, x, y)
            if (small !== input) small.recycle()
            return pixels
        }
        return FlashingCardImages.cropPosition(thumbnail(image, w, h), w, h,
            thumbnail(rendered, width, height), width, height)
    }

    private fun capture(child: View): Bitmap? = runCatching {
        val w = child.width
        val h = child.height
        if (w < 2 || h < 2) return null
        val scale = minOf(1f, 640f / maxOf(w, h))
        val width = (w * scale).roundToInt().coerceAtLeast(1)
        val height = (h * scale).roundToInt().coerceAtLeast(1)
        val bitmap = if (child is TextureView) {
            if (!child.isAvailable) return null
            child.getBitmap(width, height) ?: return null
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.scale(width.toFloat() / w, height.toFloat() / h)
                child.draw(canvas)
            }
        }
        // 加载占位可能是深色媒体区加浅色底栏。只看纵向色差会误收空白模板。
        var detail = 0
        for (y in 1 until 8) {
            val row = height * y / 8
            val first = bitmap.getPixel(width / 8, row)
            for (x in 3 until 15) {
                val pixel = bitmap.getPixel(width * x / 16, row)
                if (Color.alpha(pixel) > 200 && abs(Color.green(pixel) - Color.green(first)) > 24) {
                    if (++detail >= 2) return bitmap
                    break
                }
            }
        }
        bitmap.recycle()
        null
    }.getOrNull()

    fun remove(view: View) {
        if (!covered) return
        covered = false
        replacement?.let {
            (it as? Animatable)?.stop()
            it.callback = null
            replacement = null
        }
        view.removeCallbacks(settle)
        view.removeOnLayoutChangeListener(this)
        view.removeOnAttachStateChangeListener(this)
        view.overlay.remove(this)
        restoreRenderer()
        if (paused && view.isAttachedToWindow) activate(view, true)
        paused = false
        if (announced != null && view.contentDescription == announced) view.contentDescription = description
        announced = null
        frame = null
        snapshot = null
        crop = null
    }

    override fun onViewAttachedToWindow(v: View) = rebind()
    override fun onViewDetachedFromWindow(v: View) {
        v.removeCallbacks(settle)
        if (replacement != null) remove(v)
    }

    override fun onLayoutChange(view: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
        setBounds(0, 0, r - l, b - t)
        if (r - l != or - ol || b - t != ob - ot) {
            if (replacement != null) return remove(view)
            snapshot = null
            crop = null
            rebind()
        }
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        replacement?.let { animation ->
            val save = canvas.save()
            outline.reset()
            box.set(bounds)
            outline.addRoundRect(box, 8 * unit, 8 * unit, Path.Direction.CW)
            canvas.clipPath(outline)
            animation.bounds = bounds
            animation.draw(canvas)
            canvas.restoreToCount(save)
            return
        }
        // 初始占位尺寸可能与最终尺寸不同。原图正好铺满卡片时始终优先显示解码首帧。
        val image = frame?.takeIf { sameShape(it, bounds.width(), bounds.height()) }
            ?: snapshot?.takeIf { sameShape(it, bounds.width(), bounds.height()) } ?: frame ?: poster
        paint.color = if (dark) 0xff242529.toInt() else 0xfff1f3f6.toInt()
        canvas.drawRect(bounds, paint)
        if (image != null && !image.isRecycled) {
            val fill = image === frame && !sameShape(image, bounds.width(), bounds.height())
            val scale = if (fill) maxOf(w / image.width, h / image.height) else minOf(w / image.width, h / image.height)
            val offset = if (fill) crop ?: 0.5f else 0.5f
            val dx = (w - image.width * scale) * offset
            val dy = (h - image.height * scale) * offset
            box.set(dx, dy, dx + image.width * scale, dy + image.height * scale)
            val checkpoint = canvas.save()
            canvas.clipRect(bounds)
            canvas.drawBitmap(image, null, box, paint)
            canvas.restoreToCount(checkpoint)
        }
        val label = when (announced) {
            "已拦截闪图" -> "闪图"
            "已拦截频闪视频" -> "频闪视频"
            "静态预览" -> "静态预览"
            null -> return
            else -> "已暂停"
        }
        val width = paint.measureText(label) + 12 * unit
        if (w < width + 10 * unit || h < 26 * unit) return
        val x = 5 * unit
        val y = h - 14 * unit
        box.set(x, y - 8 * unit, x + width, y + 8 * unit)
        paint.color = 0x99000000.toInt()
        canvas.drawRoundRect(box, 8 * unit, 8 * unit, paint)
        paint.color = Color.WHITE
        canvas.drawText(label, x + 6 * unit, y - (paint.ascent() + paint.descent()) / 2, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.OPAQUE

    companion object {
        fun checkedAnimation(resource: FlashingCardImages.ContentIndex.Resource): Drawable? = runCatching {
            if (!resource.unchanged() || resource.size > GifImageDecoder.MAX_BYTES) return null
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(resource.file)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                require(w == resource.width && h == resource.height)
                val scale = minOf(1f, 640f / maxOf(w, h))
                decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
            }.takeIf { it is Animatable && resource.unchanged() }
        }.getOrNull()

        private fun sameShape(bitmap: Bitmap, w: Int, h: Int): Boolean =
            w > 0 && h > 0 && abs(bitmap.width.toFloat() * h / (bitmap.height.toFloat() * w) - 1) < 0.025f

        /** 仅在缓存工作线程解码静态视频封面，限制源尺寸和缩略图内存。 */
        fun poster(path: String): Bitmap? = runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            val size = maxOf(options.outWidth, options.outHeight)
            if (size !in 1..16384 || options.outMimeType !in setOf("image/jpeg", "image/png", "image/webp")) return null
            options.inJustDecodeBounds = false
            while (size / options.inSampleSize.coerceAtLeast(1) > 640)
                options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
            BitmapFactory.decodeFile(path, options)
        }.getOrNull()
    }
}
