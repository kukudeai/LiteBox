package cn.lzlnb.litebox.shell

import android.content.Context
import android.util.AtomicFile
import cn.lzlnb.litebox.api.ShellRuntime
import cn.lzlnb.litebox.engine.ScriptPackage
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import org.json.JSONObject

internal fun atomicWrite(file: File, text: String) {
    val target = AtomicFile(file)
    val stream = target.startWrite()
    try {
        stream.write(text.toByteArray())
        target.finishWrite(stream)
    } catch (failure: Throwable) {
        target.failWrite(stream)
        throw failure
    }
    check(AtomicFile(file).readFully().contentEquals(text.toByteArray())) { "本地文件未保存" }
}

internal fun readLocal(file: File, defaultValue: String): String = try {
    String(AtomicFile(file).readFully(), Charsets.UTF_8)
} catch (error: java.io.FileNotFoundException) {
    if (file.exists() || File(file.path + ".bak").exists()) throw error
    defaultValue
}

internal class TimerFiles(private val root: File) : ShellRuntime.Configuration {
    private fun path(field: String, account: String): File {
        require(field == "timers" && account.matches(Regex("[1-9][0-9]{4,19}")))
        return File(root, "accounts/$account/timers.json")
    }

    @Synchronized override fun readSection(field: String, account: String) = readLocal(path(field, account), "[]")
    @Synchronized override fun writeSection(field: String, account: String, expected: String, value: String) {
        check(readSection(field, account) == expected) { "任务已发生变化，请刷新" }
        atomicWrite(path(field, account), value)
    }
}

/** Package assets and persisted script data stay outside the standalone APK. */
internal class ScriptLibrary(context: Context) {
    val root = File(context.filesDir, "litebox-community")
    val scripts = File(root, "scripts")
    private val drafts = context.getSharedPreferences("litebox_community_scripts", Context.MODE_PRIVATE)
    val startup = context.getSharedPreferences("litebox_community_startup", Context.MODE_PRIVATE)

    fun folder(name: String): File {
        ScriptPackage.validateId(name)
        return File(scripts, name).also { require(it.canonicalFile.parentFile == scripts.canonicalFile && !java.nio.file.Files.isSymbolicLink(it.toPath())) }
    }

    @Synchronized fun names(): List<String> {
        val files = scripts.listFiles().orEmpty().filter {
            !it.name.startsWith('.') && it.isDirectory && File(it, "main.java").isFile
        }.map { it.name }
        return (files + drafts.all.keys).distinct().sorted()
    }

    @Synchronized fun read(name: String): String {
        val old = drafts.getString(name, null)
        if (old != null) return old
        return readLocal(File(folder(name), "main.java"), "")
    }

    @Synchronized fun save(name: String, code: String) {
        val dir = folder(name)
        require(code.isNotBlank() && code.toByteArray().size <= 1024*1024 && '\u0000' !in code) { "脚本正文需为 1 字节到 1 MiB" }
        require(dir.exists() || name in names() || names().size < 100) { "最多保存 100 份脚本" }
        check(dir.isDirectory || dir.mkdirs()) { "无法创建脚本目录" }
        val info = File(dir, "info.prop")
        if (!info.exists()) {
            val props = Properties().apply { setProperty("name", name); setProperty("version","1.0") }
            val text = java.io.StringWriter().also { props.store(it, null) }.toString()
            atomicWrite(info, text)
        }
        if (!File(dir,"desc.txt").exists()) atomicWrite(File(dir,"desc.txt"), name)
        atomicWrite(File(dir,"main.java"), code)
        drafts.edit().remove(name).apply()
    }

    @Synchronized fun prepare(name: String): File {
        val dir = folder(name)
        drafts.getString(name, null)?.let { save(name, it) }
        require(File(dir, "main.java").isFile) { "脚本已删除，请重新选择" }
        return dir
    }

    // A saved task is tied to reviewed source, including imported helper scripts.
    @Synchronized fun revision(name: String): String {
        val dir = prepare(name)
        val digest = MessageDigest.getInstance("SHA-256")
        val files = dir.walkTopDown().onEnter { it == dir || it.name != "data" }
            .filter { it.isFile && it.extension in setOf("java","bsh") }.sortedBy { it.path }
        for (file in files) {
            require(file.canonicalFile.toPath().startsWith(dir.canonicalFile.toPath()))
            require(!java.nio.file.Files.isSymbolicLink(file.toPath()))
            digest.update(file.relativeTo(dir).invariantSeparatorsPath.toByteArray())
            digest.update(0.toByte())
            digest.update(file.length().toString().toByteArray())
            digest.update(0.toByte())
            file.inputStream().use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    @Synchronized fun install(archive: File): String {
        val name = ScriptPackage.name(archive)
        require(name !in names() && names().size < 100) { "已存在同名脚本或已达到数量上限" }
        check(scripts.isDirectory || scripts.mkdirs())
        ScriptPackage.install(archive, folder(name))
        return name
    }

    @Synchronized fun delete(name: String) {
        val dir = folder(name)
        check(!dir.exists() || dir.deleteRecursively()) { "脚本目录未完全删除" }
        drafts.edit().remove(name).apply()
        startup.edit().also { change ->
            startup.all.keys.filter { it.substringAfter('/') == name }.forEach { change.remove(it) }
        }.apply()
    }

    @Synchronized fun writeLog(name: String, value: String) {
        val file = File(folder(name), "error.txt")
        if (file.length() > 128 * 1024) file.writeText("")
        file.appendText(java.util.Date().toString() + "  " + value.take(2000) + "\n")
    }

    @Synchronized fun data(name: String, account: String, key: String, update: Boolean, value: Any? = null): Any? {
        val file = File(folder(name), "data/$account/data.json")
        val data = JSONObject(readLocal(file, "{}"))
        if (update) {
            data.put(key, JSONObject.wrap(value))
            atomicWrite(file, data.toString())
        }
        return data.opt(key)?.takeUnless { it === JSONObject.NULL }
    }
}
