package cn.lzlnb.litebox.engine

import org.junit.Assert.*
import org.junit.Test

class CommunityCatalogTest {
    @Test fun namesAndDefaultsAreUnambiguous() {
        val all = CommunityCatalog.all
        assertEquals(all.size, all.distinctBy { it.id }.size)
        for (row in all) {
            assertTrue(row.label.isNotBlank())
            assertTrue(row.id.matches(Regex("[a-z]+\\.[a-zA-Z]+")))
            assertEquals(row.options.size, row.options.distinctBy { it.key }.size)
            row.options.forEach { assertEquals(it.default, it.normalize(it.default)) }
        }
    }

    @Test fun hostSpecificRowsStaySeparate() {
        val qq = CommunityCatalog.forHost(CommunityCatalog.QQ).map { it.id }
        val tim = CommunityCatalog.forHost(CommunityCatalog.TIM).map { it.id }
        assertTrue("ui.timShowAvatar" in tim && "ui.timShowAvatar" !in qq)
        assertTrue("ui.cancelMiniProgram" in qq && "ui.cancelMiniProgram" !in tim)
        assertTrue("security.blockNotification" in tim && "security.blockNotification" in qq)
        assertThrows(IllegalArgumentException::class.java) { CommunityCatalog.forHost("unknown") }
    }

    @Test fun optionInputsAreCheckedBeforeSaving() {
        val path = Option("savePath", "路径")
        listOf("/", "Download", "/storage/emulated/0/../1", "/storage/emulated/0/").forEach {
            assertThrows(IllegalArgumentException::class.java) { path.normalize(it) }
        }
        assertEquals("1|9|21", Option("hiddenIds", "").normalize("1, 9，21|9"))
        assertThrows(IllegalArgumentException::class.java) { Option("style", "").normalize("3") }
        assertThrows(IllegalArgumentException::class.java) { Option("jl", "").normalize("-1") }
    }
}
