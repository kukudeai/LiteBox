package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.HostHooks
import cn.lzlnb.litebox.api.HookAccess
import java.lang.reflect.Method
import java.lang.reflect.Modifier

private const val EMOJI = "ui.blockEmojiAnimation"
private const val KEYWORD = "ui.blockKeywordAnimation"
private const val GROUP = "ui.blockGroupEffect"
private const val QQ = "com.tencent.mobileqq"
private const val AIO = "$QQ.aio.animation"
private const val INTERACTIVE = "$QQ.springhb.interactive"
private const val GROUP_INTERACT = "$QQ.aio.groupinteract"
private const val COMPONENT = "$QQ.aio.msglist.holder.component"
private const val TEXT_RULE = 0
private const val FACE_RULE = 1

// 部分版本把特效数据和动画消息移到了顶层混淆包，按双日志锚点和单个对象参数识别。
private fun HookAccess.takesObject(method: Method): Boolean =
    parameters(method).singleOrNull()?.let { !it.isPrimitive && !it.isArray } == true

// 两套活动都由 QQ 下发词表。挂起函数未命中时直接返回 null，不恢复 Continuation。
// 群活动的口令飞入和展开后重显是两个单独的 void 入口，不触碰消息处理和参与逻辑。
internal fun HookAccess.cloudKeywordTargets(): List<Method> {
    fun matcher(scope: String, tag: String, anchor: String, vararg inputs: Class<*>) =
        findStrings(scope, tag, anchor).filter {
            val p = parameters(it)
            !Modifier.isStatic(modifiers(it)) && returns(it) == Any::class.java &&
                p.size == inputs.size + 1 && inputs.indices.all { i -> p[i] == inputs[i] } &&
                p.last().name == "kotlin.coroutines.Continuation"
        }
    fun prompt(anchor: String) =
        findStrings("$GROUP_INTERACT.animation", "GroupInteractEntry", anchor).filter {
            !Modifier.isStatic(modifiers(it)) && returns(it) == Void.TYPE &&
                parameters(it).singleOrNull()?.name?.startsWith("$GROUP_INTERACT.data.") == true
        }
    return matcher("$INTERACTIVE.api", "InteractiveRecord", "noMatch!!") +
        matcher("$AIO.pag", "PagEasterEggRecord", "matchEasterEgg: matched keyword=", List::class.java) +
        prompt("[Anim] code flow skipped, no keyword") +
        prompt("[Anim] show bubble skipped, no keyword")
}

internal class ChatAnimations(private val engine: BusinessEngine) {
    private val h = engine.utils

    fun install() {
        engine.install(GROUP) {
            // 老版先查昵称，新版进场和推送都先入队。在排队前拦截，避免留下播放中的状态。
            val legacy = targets(QQ, "TroopEnterEffect.Controller", "showAnimation: enterEffectData", accepts = h::takesObject)
            val queue = targets("$QQ.vas.troop", "TroopEnterEffect.MgrV3", "addEffectToPlayList:", accepts = h::takesObject)
            val methods = legacy + queue
            check(methods.isNotEmpty())
            for (method in methods) engine.hook(GROUP, method) { it.result(null) }
        }

        val rules = runCatching { AnimationRules.locate(h as HostHooks) }.onFailure {
            engine.diagnostic("animation.rules", "未匹配聊天彩蛋规则", it)
        }.getOrNull()
        engine.install(EMOJI) {
            // 新版在同一个方法里展示消息结果和全屏动画。只关闭接龙消息的 canPlaySurprise。
            val chain = targets("$COMPONENT.chain", "considerPlaySurpriseAnimation", "canPlaySurprise") {
                val p = h.parameters(it)
                p.size in 1..2 && p[0].name.startsWith("$QQ.aio.msg.")
            }
            // 早期 QQ 还有单独的随机表情全屏方法。不能跳过新版的 onAnimationEnd 状态更新。
            val random = targets("$COMPONENT.anisticker", "playSurpriseAniSticker when") {
                h.parameters(it).singleOrNull()?.name == "$QQ.aio.msg.AniStickerMsgItem"
            }
            check(chain.isNotEmpty() || random.isNotEmpty() || rules != null)
            if (chain.isNotEmpty()) installChain(h.unique(chain))
            for (method in random) engine.hook(EMOJI, method) { it.result(null) }
            rules?.install(engine, EMOJI, FACE_RULE)
        }
        engine.install(KEYWORD) {
            val cloud = h.cloudKeywordTargets()
            val popups = popup("$INTERACTIVE.ui", "showInteractivePop playFile isNull") +
                popup("$AIO.pag", "showPop playFile isNull")
            check(cloud.isNotEmpty() || popups.isNotEmpty() || rules != null)
            // 先于资源加载和播放计数拦截。保留弹层拦截，覆盖已匹配但尚未展示的活动。
            for (method in cloud) engine.hook(KEYWORD, method) { it.result(null) }
            for (method in popups) engine.hook(KEYWORD, method) { call ->
                call.result(null)
                // PAG 的第三个参数是活跃状态查询，只有最后一个才是完成回调。
                call.arguments().last()?.let { h.invoke(it, "invoke") }
            }
            rules?.install(engine, KEYWORD, TEXT_RULE)
        }
    }

    private fun installChain(play: Method) {
        val item = h.parameters(play)[0]
        val canPlay = h.unique(h.invoked("$QQ.aio.msg", play).distinct().filter {
            h.owner(it) == item && h.returns(it) == Boolean::class.javaPrimitiveType &&
                h.parameters(it).isEmpty() && !Modifier.isStatic(h.modifiers(it))
        })
        engine.hook(EMOJI, canPlay) { it.result(false) }
        // 这个开关是极短的字段读取，已编译的播放方法可能内联它。
        runCatching { h.deoptimize(play) }
    }

    private fun targets(scope: String, vararg anchors: String, accepts: (Method) -> Boolean): List<Method> =
        h.findStrings(scope, *anchors).filter {
            h.returns(it) == Void.TYPE && !Modifier.isStatic(h.modifiers(it)) && accepts(it)
        }

    private fun popup(scope: String, anchor: String) = targets(scope, anchor) {
        val p = h.parameters(it)
        p.size == 4 && p[0].name == "androidx.fragment.app.Fragment" &&
            p.last().name == "kotlin.jvm.functions.Function0"
    }
}

/** QQ 的文字和表情共用彩蛋匹配器。只检查命中结果，不在每条消息的逐词循环里安装 Hook。 */
private class AnimationRules(private val match: Method, private val kind: (Any) -> Int?) {
    fun install(engine: BusinessEngine, id: String, blocked: Int) {
        engine.hook(id, match, after = true, matches = { call ->
            call.error() == null && (call.result() as? ArrayList<*>)?.isNotEmpty() == true
        }) { call ->
            val rules = call.result() as ArrayList<*>
            val kept = filterAnimationRules(rules, blocked, kind)
            // 与 QQ 未匹配任何规则时的返回值一致。
            if (kept !== rules) call.result(kept.ifEmpty { null })
        }
    }

    companion object {
        fun locate(h: HostHooks): AnimationRules {
            val match = h.unique(h.findStrings(AIO, "AioAnimationDetector", "match : rules == null").filter {
                h.returns(it) == ArrayList::class.java && !Modifier.isStatic(h.modifiers(it)) && h.takesObject(it)
            })
            val test = h.unique(h.findStrings("$AIO.egg", "getFaceString").filter {
                h.returns(it) == Boolean::class.javaPrimitiveType &&
                    h.parameters(it).contentEquals(arrayOf(String::class.java, Int::class.javaPrimitiveType))
            })
            val key = h.owner(test)
            val type = h.method(key, "", Int::class.javaPrimitiveType!!)
            val text = h.unique(h.named(key, "").filter {
                it.name != "toString" && h.returns(it) == String::class.java && h.parameters(it).isEmpty()
            })
            // 从规则读取命中词的方法定位词表和下标，同一规则可同时配置文字和表情。
            val selected = h.unique(h.invoking("", text).filter {
                it.name != "toString" && h.returns(it) == String::class.java && h.parameters(it).isEmpty() &&
                    !Modifier.isStatic(h.modifiers(it))
            })
            val rule = h.owner(selected)
            val fields = h.usedFields(selected, false).filter {
                h.owner(it) == rule && !Modifier.isStatic(h.modifiers(it))
            }
            val words = fields.single { h.fieldType(it) == ArrayList::class.java }
            val index = fields.single { h.fieldType(it) == Int::class.javaPrimitiveType }
            return AnimationRules(match) { value ->
                if (!rule.isInstance(value)) return@AnimationRules null
                val list = h.read(words, value) as? List<*> ?: return@AnimationRules null
                val word = list.getOrNull(h.read(index, value) as Int)
                if (key.isInstance(word)) h.call(type, word) as Int else null
            }
        }
    }
}

internal fun filterAnimationRules(rules: ArrayList<*>, blocked: Int, kind: (Any) -> Int?): ArrayList<*> {
    var kept: ArrayList<Any?>? = null
    for (i in rules.indices) {
        val rule = rules[i]
        if (rule != null && kind(rule) == blocked) {
            if (kept == null) kept = ArrayList(rules.subList(0, i))
        } else kept?.add(rule)
    }
    return kept ?: rules
}
