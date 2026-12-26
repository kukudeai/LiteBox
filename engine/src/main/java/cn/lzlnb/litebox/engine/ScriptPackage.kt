package cn.lzlnb.litebox.engine

import java.io.File
import java.util.Properties
import java.util.zip.ZipInputStream

/** Validate before touching an installed version, then install the new directory atomically. */
object ScriptPackage {
    private fun isRuntimeFile(name:String)=name.equals("error.txt",ignoreCase=true) || name.equals("data.json",ignoreCase=true)
    fun validateId(id:String) {
        require(id.length in 1..100 && id==id.trim() && !id.startsWith('.') && id.none { it.code<32 || it in "\\/:<>\"|?*" }) { "脚本名称无效" }
    }
    fun pack(directory:File):ByteArray {
        val root=directory.canonicalFile;val out=java.io.ByteArrayOutputStream();var total=0L;var count=0
        java.util.zip.ZipOutputStream(out).use { zip ->
            root.walkTopDown().onEnter { file ->
                require(!java.nio.file.Files.isSymbolicLink(file.toPath()) && file.canonicalFile.toPath().startsWith(root.toPath())) { "脚本资源路径越界" }
                file==root || file.name!="data"
            }.filter { it.isFile && !isRuntimeFile(it.name) }.forEach { file ->
                require(!java.nio.file.Files.isSymbolicLink(file.toPath()) && file.canonicalFile.toPath().startsWith(root.toPath())) { "脚本资源路径越界" }
                require(++count<=512 && file.length()<=8*1024*1024) { "脚本资源超过打包限制" }
                zip.putNextEntry(java.util.zip.ZipEntry(root.name+"/"+file.relativeTo(root).invariantSeparatorsPath))
                file.inputStream().use { input ->
                    val buffer=ByteArray(8192);var size=0
                    while(true) { val n=input.read(buffer);if(n<0)break;size+=n;total+=n;require(size<=8*1024*1024 && total<=32*1024*1024) { "脚本资源超过打包限制" };zip.write(buffer,0,n);require(out.size()<=20*1024*1024) { "脚本包不能超过 20 MB" } }
                };zip.closeEntry()
            }
        }
        require(out.size()<=20*1024*1024);return out.toByteArray()
    }
    /** Read the label without unpacking anything. Full validation follows at installation. */
    fun name(archive: File): String {
        require(archive.length() in 1..20L*1024*1024) { "脚本包大小不合法" }
        java.util.zip.ZipFile(archive).use { zip ->
            require(zip.size() in 1..512)
            val entry = zip.entries().asSequence().singleOrNull {
                it.name == "info.prop" || it.name.endsWith("/info.prop")
            } ?: error("请选择只包含一个 info.prop 的脚本包")
            require(entry.size in 1..65536)
            val properties = Properties()
            zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { properties.load(it) }
            return properties.getProperty("name", "").trim().also(::validateId)
        }
    }

    fun install(archive:File,target:File) {
        validateId(target.name)
        require(archive.length() in 1..20L*1024*1024) { "脚本包大小不合法" }
        val files=LinkedHashMap<String,ByteArray>();val names=HashSet<String>();var total=0;var count=0
        ZipInputStream(archive.inputStream()).use { zip ->
            while(true) {
                val entry=zip.nextEntry ?: break;require(++count<=512);val raw=entry.name.replace('\\','/')
                require(!raw.startsWith('/') && !raw.contains(':') && !raw.contains('\u0000') && raw.split('/').none { it==".." }) { "脚本包路径越界" }
                val name=raw.removeSuffix("/")
                require(name.split('/').none { it.isEmpty() || it == "." }) { "脚本包路径无效" }
                require(names.add(name.lowercase())) { "脚本包路径重复" };if(entry.isDirectory)continue
                val out=java.io.ByteArrayOutputStream();val buf=ByteArray(8192)
                while(true) { val n=zip.read(buf);if(n<0)break;total+=n;require(out.size()+n<=8*1024*1024 && total<=32*1024*1024);out.write(buf,0,n) }
                files[name]=out.toByteArray()
            }
        }
        val manifests=files.keys.filter { it=="info.prop" || it.endsWith("/info.prop") };require(manifests.size==1) { "一次安装只能包含一个脚本" }
        val prefix=manifests.single().removeSuffix("info.prop");val info=Properties().apply { load(files.getValue(manifests.single()).toString(Charsets.UTF_8).reader()) }
        require(info.getProperty("name","").trim()==target.name && info.getProperty("version","").trim().matches(Regex("\\d+(\\.\\d+)?"))) { "脚本名称或版本不匹配" }
        require(files.containsKey(prefix+"main.java") && files.containsKey(prefix+"desc.txt")) { "脚本包不完整" }
        require(!target.exists()) { "本地脚本已存在，请先检查同名脚本" }
        require(files.keys.all { it.startsWith(prefix) }) { "压缩包中包含其他目录" }
        require(files.getValue(prefix+"main.java").size in 1..(1024*1024)) { "脚本正文过大或为空" }
        val staging=File(target.parentFile,".install-${java.util.UUID.randomUUID()}")
        check(staging.mkdir())
        try {
            for((name,bytes) in files) {
                require(name.startsWith(prefix));val relative=name.removePrefix(prefix)
                if(isRuntimeFile(relative.substringAfterLast('/')) || relative.substringBefore("/").equals("data", true)) continue
                val file=File(staging,relative).canonicalFile;require(file.toPath().startsWith(staging.canonicalFile.toPath()));file.parentFile?.mkdirs();file.writeBytes(bytes)
            }
            check(!target.exists() && staging.renameTo(target)) { "安装失败，目标已存在或不可写" }
        } finally { if(staging.exists())staging.deleteRecursively() }
    }
}
