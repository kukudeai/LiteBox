package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.HookAccess
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GroupNotificationFilterTest {
    private val access = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HookAccess::class.java)) { _, method, args ->
        check(method.name == "get")
        (args[0] as Map<*, *>)[args[1]]
    } as HookAccess
    private val filter = GroupNotificationFilter(access)
    private val row = mapOf("chatType" to 2, "peerUin" to 123, "msgSeq" to 42L, "atType" to 4, "msgType" to 3)

    @Test fun recordIsScopedByAccountGroupAndSequence() {
        val options = JSONObject().put("blockNewFile", true)
        filter.observeRecord("first", row)
        assertTrue(filter.blocksRecent("first", row, options))
        assertFalse(filter.blocksRecent("second", row, options))
        assertFalse(filter.blocksRecent("first", row + ("msgSeq" to 43L), options))
        assertFalse(filter.blocksRecent("first", row + ("peerUin" to 456), options))
        assertFalse(filter.blocksRecent("first", row + ("chatType" to 1), options))
    }

    @Test fun unselectedTypesRemainVisible() {
        filter.observeRecord("first", row)
        val push = mapOf("msgInfo" to row)
        assertTrue(filter.blocksPush("first", push, JSONObject().put("blockMentioned", true)))
        assertFalse(filter.blocksPush("first", push, JSONObject().put("blockMentionAll", true)))
        assertFalse(filter.blocksPush("first", push, JSONObject()))
    }
}
