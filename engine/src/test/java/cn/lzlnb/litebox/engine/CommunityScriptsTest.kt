package cn.lzlnb.litebox.engine

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommunityScriptsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun exportedScriptRetainsSourcesButNotLocalState() {
        val input = tmp.newFolder("测试插件")
        File(input, "info.prop").writeText("name=测试插件\nversion=1.0\n")
        File(input, "desc.txt").writeText("示例")
        File(input, "main.java").writeText("load(\"lib.bsh\");")
        File(input, "lib.bsh").writeText("Toast(\"test\");")
        File(input,"data").mkdir()
        File(input,"data/settings.json").writeText("{}")
        File(input,"error.txt").writeText("log")
        val archive = tmp.newFile("script.zip").apply { writeBytes(ScriptPackage.pack(input)) }
        ZipFile(archive).use { assertEquals(4,it.size()) }
        val target = File(tmp.newFolder("scripts"),ScriptPackage.name(archive))
        ScriptPackage.install(archive,target)
        assertEquals(File(input,"main.java").readText(),File(target,"main.java").readText())
        assertTrue(File(target,"lib.bsh").isFile)
        assertFalse(File(target,"data").exists())
        assertThrows(IllegalArgumentException::class.java) { ScriptPackage.install(archive,target) }
        assertTrue(File(target,"lib.bsh").isFile)
    }

    @Test fun rejectsInvalidOrAmbiguousArchiveBeforeInstall() {
        for (extra in listOf("../elsewhere", "/wrong", "other/info.prop", "MAIN.java", "./main.java", "a//b", "file\\..\\other")) {
            val archive=tmp.newFile()
            ZipOutputStream(archive.outputStream()).use { zip ->
                for ((key,value) in mapOf("info.prop" to "name=demo\nversion=1","main.java" to "now();","desc.txt" to "",extra to "invalid")) {
                    zip.putNextEntry(ZipEntry(key)); zip.write(value.toByteArray()); zip.closeEntry()
                }
            }
            val target = File(tmp.root,"demo")
            assertThrows(IllegalArgumentException::class.java) { ScriptPackage.install(archive,target) }
            assertFalse(target.exists())
        }
    }
}
