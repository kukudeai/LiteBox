package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.ShellRuntime
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/** Only the two host messages needed to re-send a selected group voice clip. */
internal class GroupVoice(private val shell: ShellRuntime) {
    private val h = shell.hooks()
    private val pending = ConcurrentHashMap<String,CompletableFuture<String>>()
    @Volatile private var ready = false
    private val marker = "litebox.community.groupVoice"

    fun install() {
        val service = h.type("mqq.app.MainService")
        val method = h.unique(h.named(service,"receiveMessageFromMSF").filter { h.parameters(it).size == 2 })
        h.hook(method,null,{ call ->
            if (pending.isEmpty()) return@hook
            val request = call.arguments()[0] ?: return@hook
            val result = call.arguments()[1] ?: return@hook
            val id = h.invoke(request,"getAttribute",marker) as? String ?: return@hook
            val future = pending.remove(id) ?: return@hook
            try {
                check(h.invoke(result,"isSuccess") == true) { "声聊语音提交失败" }
                future.complete(VoicePacket.resource(h.get(result,"wupBuffer") as ByteArray))
            } catch (error: Throwable) { future.completeExceptionally(error) }
        })
        ready = true
    }
    fun send(host: HostServices, group: String, md5: String, account: String, guard: () -> Unit) {
        guard()
        check(ready) { "当前版本没有声聊入口" }
        val envelope = VoicePacket.upload(group,account,md5)
        fun submit(command: String, body: ByteArray, id: String? = null) {
            guard()
            val msg = h.create(h.constructor(h.type("com.tencent.qphone.base.remote.ToServiceMsg"),
                String::class.java,String::class.java,String::class.java),null,account,command)
            h.invoke(msg,"putWupBuffer",body)
            h.invoke(msg,"addAttribute","req_pb_protocol_flag",true)
            if (id != null) h.invoke(msg,"addAttribute",marker,id)
            val runtime = host.runtime()
            guard()
            h.invoke(runtime,"sendToService",msg)
        }
        val id = UUID.randomUUID().toString()
        val future = CompletableFuture<String>()
        pending[id] = future
        try {
            submit("trpc.group.long_msg_interface.MsgService.SsoSendLongMsg",envelope,id)
            val resource = future.get(8,TimeUnit.SECONDS)
            guard()
            submit("MessageSvc.PbSendMsg",VoicePacket.publish(group, resource))
        } finally { pending.remove(id) }
    }
}

internal object VoicePacket {
    private class Fields : ByteArrayOutputStream() {
        fun number(key: Int, value: Number) { integer(key shl 3); integer(value) }
        private fun integer(value: Number) {
            var n = value.toLong()
            while (n and -128L != 0L) { write(n.toInt() or 128); n = n ushr 7 }
            write(n.toInt())
        }
        fun field(key: Int, value: ByteArray) {
            integer((key shl 3) or 2); integer(value.size); write(value)
        }
        fun text(key: Int, value: String) = field(key,value.toByteArray())
        fun block(key: Int, f: Fields.() -> Unit) = field(key,Fields().apply(f).toByteArray())
    }
    private fun random() = ThreadLocalRandom.current().nextInt(1,Int.MAX_VALUE)
    fun upload(group: String, account: String, md5: String): ByteArray {
        require(group.toLong() > 0 && account.toLong() > 0 && md5.matches(Regex("[a-fA-F0-9]{32}")))
        val hash = ByteArray(16) { md5.substring(it*2,it*2+2).toInt(16).toByte() }
        val body = Fields().apply {
            block(2) {
                text(1,"MultiMsg")
                block(2) { block(1) {
                    block(1) {
                        number(1,account.toLong())
                        block(8) { number(1,80000000); text(4,account); number(5,2) }
                    }
                    block(2) {
                        number(1,82); number(2,175); number(3,175); number(4,random())
                        number(5,1414); number(6,System.currentTimeMillis()/1000); number(7,1); number(11,1414)
                    }
                    block(3) { block(1) { block(2) { block(53) {
                        number(1,48)
                        block(2) {
                            block(1) { block(1) { block(1) {
                                field(2,hash); text(3,""); text(4,"$md5.amr")
                                block(5) { number(1,3); number(4,1) }
                                number(8,99); number(9,1)
                            } } }
                            block(3) { block(12) { block(9) { number(1,1) } } }
                        }
                        number(3,22)
                    } } } }
                } }
            }
        }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { body.writeTo(it) }
        return Fields().apply {
            block(2) { number(1,3); block(2) { text(2,group) }; number(3,group.toLong()); field(4,out.toByteArray()) }
            block(15) { number(1,4); number(2,2); number(3,9) }
        }.toByteArray()
    }
    fun publish(group: String, resource: String) = Fields().apply {
        require(group.toLong() > 0 && resource.length in 1..4096)
        block(1) { block(2) { number(1,group.toLong()) } }
        block(2) { number(1,1); number(2,0); number(3,0); number(4,0) }
        block(3) { block(1) { block(2) { block(37) { number(6,1); text(7,resource) } } } }
        number(4,random()); number(5,random()); number(8,0)
    }.toByteArray()

    fun resource(bytes: ByteArray): String {
        require(bytes.size in 1..1048576)
        val input = ByteBuffer.wrap(bytes)
        if (bytes.size >= 4 && input.getInt(0) == bytes.size) input.position(4)
        fun value(b: ByteBuffer): Int {
            var n = 0
            for (i in 0..9) {
                val v = b.get().toInt()
                if (i < 5) n = n or ((v and 127) shl (7*i))
                if (v >= 0) return n
            }
            error("声聊回执无效")
        }
        fun field(b: ByteBuffer, key: Int): ByteBuffer {
            while (b.hasRemaining()) {
                val tag = value(b)
                val size = when (tag and 7) {
                    0 -> { value(b); continue }
                    1 -> 8
                    2 -> value(b)
                    5 -> 4
                    else -> error("声聊回执格式不支持")
                }
                require(size in 0..b.remaining())
                if (tag == (key shl 3 or 2)) return b.slice().apply { limit(size) }
                b.position(b.position()+size)
            }
            error("未收到声聊资源编号")
        }
        return Charsets.UTF_8.newDecoder().decode(field(field(input,2),3)).toString()
            .also { require(it.length in 1..4096 && it.none { c -> c.isISOControl() }) }
    }
}
