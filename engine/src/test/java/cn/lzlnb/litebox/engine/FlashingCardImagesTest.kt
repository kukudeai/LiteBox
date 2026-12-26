package cn.lzlnb.litebox.engine

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FlashingCardImagesTest {
    @get:Rule val temp = TemporaryFolder()
    private val cards = FlashingCardImages
    private fun images(meta: String) = cards.media(meta).images

    @Test fun duplicateDownloadsUseContentAndNotThePathOrFirstBytes() {
        val index = FlashingCardImages.ContentIndex()
        val bytes = ByteArray(132000) { it.toByte() }.also { "GIF89a".toByteArray().copyInto(it) }
        val files = listOf("one.gif", "two", "three.png").map { name ->
            temp.newFile(name).apply { writeBytes(bytes) }
        }
        val first = index.read(files.first())
        assertNotNull(first.key)
        assertSame(first, index.read(files.first()))
        assertEquals(1, files.map { index.read(it).key }.distinct().size)
        bytes[bytes.lastIndex] = 0
        val other = temp.newFile("other.gif").apply { writeBytes(bytes) }
        assertNotEquals(first.key, index.read(other).key)
        files.first().writeText("JPEG image")
        assertFalse(first.unchanged())
        assertNull(index.read(files.first()).key)
    }

    @Test fun incompleteHeaderIsRetriedAndStaticDataDoesNotNeedAnimationChecks() {
        val index = FlashingCardImages.ContentIndex()
        val file = temp.newFile("url.gif")
        file.writeText("GIF8")
        assertTrue(runCatching { index.read(file) }.isFailure)
        file.appendText("7a")
        assertTrue(runCatching { index.read(file) }.isFailure)
        file.appendBytes(byteArrayOf(104, 1, -28, 0))
        assertNotNull(index.read(file).key)
        assertTrue(index.read(file).fits(640, 405))
        assertFalse(index.read(file).fits(640, 248))
        file.writeText("RIFFxxxxWEBP")
        assertNull(index.read(file).key)
    }

    @Test fun onlyTheNeutralLoadingIconCanUseTheCheckedAnimation() {
        val blank = IntArray(4096) { 0xffe5e5e5.toInt() }
        assertFalse(cards.placeholder(blank))
        val icon = blank.copyOf()
        for (i in 29..34) icon[i * 64 + 31] = 0xffcccccc.toInt()
        assertTrue(cards.placeholder(icon))
        assertFalse(cards.placeholder(icon.copyOf().apply { this[9 * 64 + 10] = -1 }))
        assertFalse(cards.placeholder(icon.copyOf().apply { this[31 * 64 + 31] = 0xff806644.toInt() }))
        assertFalse(cards.placeholder(icon.copyOf().apply { this[31 * 64 + 31] = 0 }))
        assertFalse(cards.placeholder(IntArray(0)))
    }

    @Test fun croppedFramesKeepTheSamePositionEvenInTheInvertedPhase() {
        val source = IntArray(80 * 45) { ((it * 69 + it / 23) and 255) * 0x010101 }
        val preview = source.copyOfRange(2 * 80, 29 * 80)
        val inverse = IntArray(preview.size) { preview[it] xor 0xffffff }
        assertEquals(2 / 18f, cards.cropPosition(source, 80, 45, preview, 80, 27))
        assertEquals(2 / 18f, cards.cropPosition(source, 80, 45, inverse, 80, 27))
        val side = IntArray(50 * 45) { source[(it / 50) * 80 + 18 + it % 50] }
        assertEquals(18 / 30f, cards.cropPosition(source, 80, 45, side, 50, 45))
    }

    @Test fun mixedCardsAndUnrenderedFramesAreNotTreatedAsFullBleed() {
        val source = IntArray(80 * 45) { it * 113 * 0x010101 }
        val card = IntArray(80 * 27) { if (it % 80 < 24) source[it] else -1 }
        assertNull(cards.cropPosition(source, 80, 45, card, 80, 27))
        assertNull(cards.cropPosition(source, 80, 45, IntArray(80 * 27), 80, 27))
        assertNull(cards.cropPosition(source, 80, 45, card, 80, 45))
    }

    @Test fun suffixlessPreviewAndEncodedVideoCoverAreSeparateFromPlayback() {
        val preview = "https://p.qlogo.cn/gdynamic/sample/0/"
        assertEquals(listOf(preview), images("""{"pic":{"height":360,"width":640,"preview":"$preview"}}"""))
        assertEquals(listOf(preview + "a.jpg"), images("""{"pic":{"preview":"${preview}a.jpg"}}"""))
        val cover = "https%3A%2F%2Fp.qlogo.cn%2Fgdynamic%2Fsample%2F0%2F"
        val video = "https://video.example.test/123.mp4?id=1+2&other=%2F"
        val data = cards.media("""{"shareData":{"type":"video","cover":"$cover","url":"$video"}}""")
        assertEquals(listOf(preview), data.images)
        assertEquals(listOf(video), data.videos)
        assertEquals("https://host/a+b", cards.source("https%3A%2F%2Fhost%2Fa+b"))
        assertNull(cards.source("https%3A%2F%2Fhost%XX"))
    }

    @Test fun videoSourcesAreScopedToMediaAndBounded() {
        val media = cards.media("""{"a":[{"video_url":"https://v.example/play/0/"},
            {"type":"video","src":"https://example/video"},{"movie":"https://v.example/test.MP4?play=1"},
            {"jumpUrl":"https://example/link.mp4","title":"https://example/fake.mp4","videoUrl":"file:///private"}]}""")
        assertEquals(listOf("https://v.example/play/0/", "https://example/video", "https://v.example/test.MP4?play=1"), media.videos)
        assertTrue(media.images.isEmpty())
    }

    @Test fun gameShareUsesOneCheckForBothFields() {
        val url = "https://cdn.example.test/ugc_avatar/sample.gif"
        val data = """{"shareData":{"content":"","cover":"$url","scene":"8","type":"image","url":"$url"}}"""
        assertEquals(listOf(url), images(data))
        assertEquals(listOf(url), images(data.replace("/", "\\/")))
        assertEquals(listOf(url), images("""{"app":"com.tencent.gamecenter.egameshare","meta":$data}"""))
    }

    @Test fun miniAppPreviewIsCheckedOnceEvenWhenLinksRepeatIt() {
        val url = "https://cdn.example.test/ugc_avatar/preview.gif"
        val card = """{"app":"com.tencent.miniapp_01","view":"all","meta":{"all":{
            "buttons":[{"action":"$url","name":"查看图片"}],"jumpUrl":"$url","preview":"$url"}}}"""
        assertEquals(listOf(url), images(card.replace("/", "\\/")))
        val alternate = """{"meta":{"changed":{"preview":"$url","jumpUrl":"https://other.example.test/link.gif"}}}"""
        assertEquals(listOf(url), images(alternate))
    }

    @Test fun unrelatedTemplatesArraysAndUrlVariants() {
        val cover = "https://a.example.test/a.GIF?size=2"
        val image = "https://b.example.test/resource?id=123"
        val alternate = "https://c.example.test/media?format=gif"
        val data = """{"other":[{"preview":"$cover#first"},{"images":[{"url":"$image"}]},{"art":"$alternate"}]}"""
        assertEquals(listOf(cover, alternate, image), images(data))
        assertTrue(cards.explicitGif(cover))
        assertTrue(cards.explicitGif("https://test.example/a%2Egif"))
        assertFalse(cards.explicitGif(image))
        assertFalse(cards.explicitGif("https://test.example/a?jump=other.gif"))
        assertFalse(cards.explicitGif("https://test.example/a.gif.png"))
    }

    @Test fun imageCardsCheckBothSourcesEvenWithStaticSuffixes() {
        val cover = "https://cdn.example.test/image.png"
        val source = "https://cdn.example.test/file?id=1"
        assertEquals(setOf(cover, source), images(
            """{"whatever":{"type":"image","cover":"$cover","url":"$source"}}""").toSet())
        assertTrue(images("""{"detail":{"type":"news","preview":"$cover","url":"$source"}}""").isEmpty())
    }

    @Test fun boundedWorkStillPrioritizesExplicitGif() {
        val previews = (1..40).joinToString(",") { "\"https://example.test/image?id=$it\"" }
        val gif = "https://example.test/f.gif"
        val urls = images("""{"album":{"images":[$previews], "cover":"$gif"}}""")
        assertEquals(12, urls.size)
        assertEquals(gif, urls.first())
    }

    @Test fun ignoresTextNavigationLocalPathsAndBadInput() {
        val data = """{"text":"https://host/f.gif","link":"https://host/go.gif","url":"https://host/home",
            "cover":"file:///data/private.gif","pic":"content://host/f.gif","title":"x.gif"}"""
        assertTrue(images(data).isEmpty())
        assertTrue(images("""{"shareData":{"cover":"https://host/a.gif"""").isEmpty())
        assertTrue(images("x".repeat(262145)).isEmpty())
    }

    @Test fun cacheTimestampDoesNotDiscardOriginalResourceParameters() {
        val url = "https://cdn.example.test/a_b.gif"
        assertTrue(cards.sameResource(url, url))
        assertTrue(cards.sameResource(url, "$url?_t=1797492106"))
        assertTrue(cards.sameResource("$url?id=2", "$url?id=2&_t=1797492106"))
        assertFalse(cards.sameResource("$url?id=2", "$url?id=3&_t=1797492106"))
        assertFalse(cards.sameResource(url, "$url?_t=123&other=1"))
        assertFalse(cards.sameResource(url, "$url?_t=abc"))
        assertFalse(cards.sameResource(url, "$url.png"))
    }

    @Test fun cacheIsConfinedAndMustBeComplete() {
        val directory = temp.newFolder("Cache")
        val file = directory.resolve(".sample").apply { writeText("GIF89a") }
        temp.newFile("outside").writeText("GIF89a")
        assertEquals(file, cards.cacheFile(directory, "cache:.sample", 6))
        assertNull(cards.cacheFile(directory, "cache:.sample", 7))
        assertNull(cards.cacheFile(directory, "cache:../outside", 6))
        assertNull(cards.cacheFile(directory, "file:" + file.path, 6))
        assertNull(cards.cacheFile(directory, "cache:missing", 6))
    }
}
