package cn.lzlnb.litebox.engine

import android.database.sqlite.SQLiteDatabase
import android.view.ViewGroup
import cn.lzlnb.litebox.api.HookAccess
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.abs

/** Ark 自己渲染纹理，图片不经过聊天图片播放器。只读宿主已经下载的资源。 */
internal object FlashingCardImages {
    private const val MODEL = "com.tencent.ark.ArkViewModel"
    private const val MAX_LINKS = 12
    private val tableName = Regex("http_cache(?:_v[0-9]+)?")
    private val gif = Regex("""(?i)(?:\.|%2e)gif(?:$|[@!])""")
    private val gifFormat = Regex("""(?i)[?&](?:fmt|format|type)=gif(?:$|&)""")
    private val still = Regex("""(?i)\.(?:png|jpe?g|bmp|webp|avif|heic)$""")
    private val timeQuery = Regex("_t=[0-9]{1,19}")
    private val imageKeys = setOf("cover", "image", "images", "pic", "picture", "preview", "thumb", "thumbnail", "poster", "src")
    private val nonImages = setOf("text", "title", "desc", "content", "jumpurl", "link")
    private val videoKeys = setOf("video", "videourl", "videolink", "playurl", "videopath", "videosrc")
    private val movie = Regex("""(?i)\.(?:mp4|m4v|mov|webm|m3u8)(?:$|[?@!])""")
    data class Media(val images: List<String>, val videos: List<String>)

    /** 只在当前会话的索引线程使用。不同卡片模板常把同一份 GIF 存到几个不同的文件。 */
    class ContentIndex {
        data class Resource(val file: File, val size: Long, val modified: Long, val key: String?,
                            val width: Int, val height: Int) {
            fun unchanged() = file.length() == size && file.lastModified() == modified
            fun fits(w: Int, h: Int) = w > 0 && h > 0 && width > 0 && height > 0 &&
                abs(width.toDouble() * h / (height.toDouble() * w) - 1) < 0.025
        }
        private val entries = LinkedHashMap<File, Resource>(128, 0.75f, true)
        private val buffer = ByteArray(64 * 1024)

        fun read(file: File): Resource {
            entries[file]?.takeIf { it.unchanged() }?.let { return it }
            val size = file.length()
            val modified = file.lastModified()
            val header = ByteArray(10)
            val key = file.inputStream().use { input ->
                // 静态封面读到文件头就结束。无后缀、伪装后缀同样以实际格式为准。
                val headerBytes = input.read(header)
                check(headerBytes >= 6)
                if (!GifImageDecoder.isGif(header)) return@use null
                check(headerBytes == header.size)
                if (size > GifImageDecoder.MAX_BYTES) return@use "oversize:${file.path}:$size:$modified"
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(header)
                var remaining = size - header.size
                while (remaining > 0) {
                    check(!Thread.currentThread().isInterrupted)
                    val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    check(count > 0)
                    digest.update(buffer, 0, count)
                    remaining -= count
                }
                Base64.getEncoder().encodeToString(digest.digest())
            }
            fun word(i: Int) = if (key == null) 0 else (header[i].toInt() and 255) or ((header[i + 1].toInt() and 255) shl 8)
            val resource = Resource(file, size, modified, key, word(6), word(8))
            check(resource.unchanged())
            entries[file] = resource
            if (entries.size > 128) entries.remove(entries.keys.first())
            return resource
        }
    }

    /** 只认四周均匀、中心有浅灰图标的加载占位，纯色帧、文字和正常图像不匹配。 */
    fun placeholder(pixels: IntArray): Boolean {
        if (pixels.size != 64 * 64) return false
        val base = pixels[8 * 64 + 8] and 255
        var icon = 0
        for (y in 3..60) for (x in 3..60) {
            val c = pixels[y * 64 + x]
            val level = c and 255
            if (c ushr 24 < 240 || abs((c ushr 16 and 255) - level) > 5 ||
                abs((c ushr 8 and 255) - level) > 5) return false
            val diff = abs(level - base)
            if (diff <= 4) continue
            if (x !in 25..38 || y !in 25..38 || diff > 64) return false
            if (diff > 8) icon++
        }
        return icon in 3..100
    }

    /** 仅识别满幅裁剪。对比原色与反色的结构，避免将带标题、按钮的混排误当整张图。 */
    fun cropPosition(source: IntArray, w: Int, h: Int, visible: IntArray, width: Int, height: Int): Float? {
        if (w !in 1..80 || h !in 1..80 || width !in 1..w || height !in 1..h ||
            source.size != w * h || visible.size != width * height || (w == width) == (h == height)) return null
        val overflow = maxOf(w - width, h - height)
        val stride = if (height == h) 1 else w
        fun luma(c: Int) = ((c ushr 16 and 255) * 3 + (c ushr 8 and 255) * 6 + (c and 255)) / 10
        val pattern = IntArray(source.size) { luma(source[it]) }
        val sample = IntArray(visible.size) { luma(visible[it]) }
        val mean = sample.sum() / sample.size
        val contrast = sample.sumOf { kotlin.math.abs(it - mean) }
        if (contrast < sample.size * 12) return null
        var best = minOf(contrast * 2 / 3, sample.size * 32)
        var position: Float? = null
        for (offset in 0..overflow) {
            var direct = 0
            var inverted = 0
            for (y in 0 until height) for (x in 0 until width) {
                val a = pattern[offset * stride + y * w + x]
                val b = sample[y * width + x]
                direct += kotlin.math.abs(a - b)
                inverted += kotlin.math.abs(255 - a - b)
            }
            val error = minOf(direct, inverted)
            if (error < best) {
                best = error
                position = offset.toFloat() / overflow
            }
        }
        return position
    }

    // 优先匹配 SDK 的双参数入口。单参数重载在常见版本中会委托给它，不重复安装。
    fun binding(h: HookAccess): Method {
        val owner = runCatching { h.type("com.tencent.ark.ArkTextureView") }
            .getOrElse { h.type("com.tencent.ark.aio.BaseArkAppView") }
        require(ViewGroup::class.java.isAssignableFrom(owner))
        val model = h.type(MODEL)
        val flag = Boolean::class.javaPrimitiveType!!
        return runCatching { h.method(owner, "initArkView", Void.TYPE, model, flag) }
            .recoverCatching { h.method(owner, "", Void.TYPE, model, flag) }
            .getOrElse { h.method(owner, "initArkView", Void.TYPE, model) }
            .also { require(!Modifier.isStatic(h.modifiers(it))) }
    }

    /** SDK 视图改名时仅在后台按参数和父类型扫描，拒绝歧义结果。 */
    fun discover(h: HookAccess): Method {
        val candidates = h.findSignature("", Void.TYPE, h.type(MODEL), Boolean::class.javaPrimitiveType!!)
        return h.unique(candidates.filter {
            ViewGroup::class.java.isAssignableFrom(h.owner(it)) &&
                h.modifiers(it) and (Modifier.ABSTRACT or Modifier.STATIC) == 0
        })
    }

    fun metadata(h: HookAccess, model: Any): String {
        val info = try { h.get(model, "mAppInfo") } catch (_: NoSuchFieldException) {
            h.read(h.fieldOfType(model.javaClass, h.type("com.tencent.ark.ArkViewModelBase\$AppInfo")), model)
        } ?: return ""
        return h.get(info, "meta") as? String ?: ""
    }

    fun directory(h: HookAccess, files: File): File = runCatching {
        val type = h.type("com.tencent.ark.ArkEnvironmentManager")
        val manager = h.call(h.method(type, "getInstance", type), null)
        val path = h.call(h.method(type, "getCacheDirectory", String::class.java), manager) as String
        File(path).also { require(it.isAbsolute && it.isDirectory) }
    }.getOrElse { File(files, "ArkApp/Cache") }

    fun explicitGif(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?')
        return gif.containsMatchIn(path) || gifFormat.containsMatchIn(url.substringBefore('#'))
    }

    // Ark 会在原链接后追加时间戳。不能直接删掉整个查询串，图片 ID 也可能在里面。
    fun sameResource(url: String, cached: String): Boolean {
        if (url == cached) return true
        val prefix = url + if ('?' in url) "&" else "?"
        return cached.startsWith(prefix) && timeQuery.matches(cached.substring(prefix.length))
    }

    // 只对整体编码的链接解码一次。保留普通链接的签名、加号和编码后的查询参数。
    fun source(text: String): String? {
        if (text.length !in 5..4096) return null
        val raw = text.trim()
        val value = if (raw.startsWith("https%3a", true) || raw.startsWith("http%3a", true) ||
            raw.startsWith("%2f%2f", true)) {
            runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        } else raw
        val url = value.substringBefore('#')
        if (url.any { it.isWhitespace() || it.isISOControl() }) return null
        return when {
            url.startsWith("//") -> "https:$url"
            url.startsWith("https://", true) || url.startsWith("http://", true) -> url
            else -> null
        }
    }

    /** 只看展示数据，不依赖 app、view、域名或分享模板。封面和视频分开检查。 */
    fun media(meta: String): Media {
        if (meta.length !in 2..262144) return Media(emptyList(), emptyList())
        val gifs = linkedSetOf<String>()
        val images = linkedSetOf<String>()
        val videos = linkedSetOf<String>()
        var budget = 1024
        fun visit(value: Any?, depth: Int, image: Boolean = false, imageCard: Boolean = false, video: Boolean = false) {
            if (depth > 12 || --budget < 0) return
            when (value) {
                is JSONObject -> {
                    val type = value.optString("type")
                    val picture = type.equals("image", true) || type.equals("gif", true)
                    val clip = type.equals("video", true) || type.startsWith("video/", true)
                    val keys = value.keys()
                    while (keys.hasNext() && budget > 0) {
                        val key = keys.next()
                        val field = key.lowercase().replace("_", "")
                        val child = value.opt(key)
                        if (child is String && field in nonImages) continue
                        val reference = field == "url" || field == "src"
                        visit(child, depth + 1, field.removeSuffix("url") in imageKeys ||
                            reference && (image || picture), picture || imageCard || image,
                            field in videoKeys || reference && (clip || video))
                    }
                }
                is JSONArray -> for (i in 0 until minOf(value.length(), budget)) visit(value.opt(i), depth + 1, image, imageCard, video)
                is String -> {
                    val url = source(value) ?: return
                    if (video || movie.containsMatchIn(url.substringBefore('?'))) {
                        if (videos.size < MAX_LINKS) videos.add(url)
                    } else if (explicitGif(url) && gifs.size < MAX_LINKS) gifs.add(url)
                    // 图片卡片的封面可能伪装成静图，仍按文件头确认。普通网页分享的静态缩略图无需等待。
                    else if (image && images.size < MAX_LINKS &&
                        (imageCard || !still.containsMatchIn(url.substringBefore('?')))) images.add(url)
                }
            }
        }
        runCatching { visit(JSONObject(meta), 0) }
        return Media((gifs + images).take(MAX_LINKS), videos.toList())
    }

    // 只接受缓存目录的直属普通文件，远端卡片里的字符串绝不作本地路径使用。
    fun cacheFile(directory: File, path: String, size: Long): File? {
        if (!path.startsWith("cache:") || size <= 0) return null
        val name = path.removePrefix("cache:").removePrefix("/")
        if (name.isEmpty() || '/' in name || '\\' in name || name == "." || name == "..") return null
        val file = File(directory, name)
        return file.takeIf { it.isFile && it.length() == size && it.canonicalFile.parentFile == directory.canonicalFile }
    }

    fun cachedFiles(directory: File, urls: List<String>): Map<String, File> {
        val index = File(directory, "http_cache.db")
        if (!index.isFile || urls.isEmpty()) return emptyMap()
        val files = hashMapOf<String, File>()
        // 显式覆盖默认损坏处理器，禁止 Android 在宿主索引异常时尝试删除数据库。
        SQLiteDatabase.openDatabase(index.path, null, SQLiteDatabase.OPEN_READONLY or
            SQLiteDatabase.NO_LOCALIZED_COLLATORS, { }).use { db ->
            val tables = mutableListOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name LIKE 'http_cache%'", null).use { rows ->
                while (rows.moveToNext()) rows.getString(0).takeIf(tableName::matches)?.let(tables::add)
            }
            for (table in tables.sortedByDescending { it.substringAfterLast("_v", "").toIntOrNull() ?: 0 }) {
                // 按 URL 唯一索引查精确值和追加参数的前缀范围。避免 LIKE 通配符或扫描整个缓存。
                val query = "SELECT url,ark_path,file_size FROM $table WHERE url=? OR (url>=? AND url<?) " +
                    "ORDER BY cache_time DESC LIMIT 8"
                for (url in urls) {
                    if (files.containsKey(url)) continue
                    val prefix = url + if ('?' in url) "&_t=" else "?_t="
                    db.rawQuery(query, arrayOf(url, prefix, prefix + "\uffff")).use { rows ->
                        while (rows.moveToNext()) {
                            if (!sameResource(url, rows.getString(0))) continue
                            files[url] = cacheFile(directory, rows.getString(1) ?: continue, rows.getLong(2)) ?: continue
                            break
                        }
                    }
                }
                if (files.size == urls.size) break
            }
        }
        return files
    }
}
