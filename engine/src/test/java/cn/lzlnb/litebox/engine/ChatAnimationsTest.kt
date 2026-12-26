package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.HookAccess
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatAnimationsTest {
    private val kind: (Any) -> Int? = { it as? Int }

    private class Records {
        suspend fun interactive(): Any? = null
        suspend fun pag(rules: List<String>): Any? = rules.firstOrNull()
        suspend fun checkResource(url: String): Any? = url
        fun unrelated(value: Any): Any = value
        fun messageProcessor(messages: List<String>) = messages
        fun close() {}
    }

    @Test fun cloudMatchersAcceptOnlyTheExpectedSuspendSignaturesWithoutGroupPrompts() {
        val methods = Records::class.java.declaredMethods.toList()
        val hooks = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HookAccess::class.java)) { _, op, args ->
            when (op.name) {
                "findStrings" -> when (args[0]) {
                    "com.tencent.mobileqq.springhb.interactive.api", "com.tencent.mobileqq.aio.animation.pag" -> methods
                    "com.tencent.mobileqq.aio.groupinteract.animation" -> emptyList<Method>()
                    else -> error("Unexpected package")
                }
                "parameters" -> (args[0] as Method).parameterTypes
                "returns" -> (args[0] as Method).returnType
                "modifiers" -> (args[0] as Method).modifiers
                else -> error(op.name)
            }
        } as HookAccess
        assertEquals(listOf("interactive", "pag"), hooks.cloudKeywordTargets().map { it.name })
    }

    @Test fun independentSwitchesKeepUnknownRulesAndOriginalList() {
        val original = arrayListOf(0, 1, null, 2, 1, "unknown", 0)
        val textOff = filterAnimationRules(original, 0, kind)
        val emojiOff = filterAnimationRules(original, 1, kind)
        assertEquals(listOf(1, null, 2, 1, "unknown"), textOff)
        assertEquals(listOf(0, null, 2, "unknown", 0), emojiOff)
        assertEquals(listOf(null, 2, "unknown"), filterAnimationRules(textOff, 1, kind))
        assertEquals(listOf(null, 2, "unknown"), filterAnimationRules(emojiOff, 0, kind))
        assertEquals(listOf(0, 1, null, 2, 1, "unknown", 0), original)
    }

    @Test fun noMatchKeepsOriginalAndAllBlockedReturnsAnEmptyArrayList() {
        val empty = arrayListOf<Int>()
        val emojis = arrayListOf(1, 1)
        assertSame(empty, filterAnimationRules(empty, 1, kind))
        assertSame(emojis, filterAnimationRules(emojis, 0, kind))
        assertEquals(empty, filterAnimationRules(emojis, 1, kind))
        assertEquals(listOf(1, 1), emojis)
    }
}
