package cn.lzlnb.litebox.engine

import org.json.JSONObject
import org.json.JSONArray

/** Synchronous host memory caches only: binding a message must never start a name request. */
internal class RecallNames(private val engine:BusinessEngine) {
    private val h=engine.utils
    private val host=HostServices(engine.shell) { check(engine.shell.sessionActive()) }
    private var account=""
    private val names=object:LinkedHashMap<String,Pair<Long,String>>() { override fun removeEldestEntry(entry:MutableMap.MutableEntry<String,Pair<Long,String>>?)=size>512 }
    private fun field(value:Any,name:String):String=runCatching { h.get(value,name)?.toString().orEmpty() }.getOrDefault("")
    private fun clean(value:String):String=value.filter { !it.isISOControl() && it !in '\u202a'..'\u202e' && it !in '\u2066'..'\u2069' }.trim().take(80)
    private fun uin(value:String):String {
        if(value.isEmpty() || value.all { it.isDigit() })return value
        return runCatching { RecallPayload.identity(h.invoke(host.route("com.tencent.relation.common.api.IRelationNTUinAndUidApi"),"getUinFromUid",value)?.toString().orEmpty()) }.getOrDefault("").takeIf { it.all { c->c.isDigit() } }.orEmpty()
    }
    private fun cached(group:String,person:String):String {
        if(group.isEmpty() || person.isEmpty())return ""
        val key="$group:$person";val now=android.os.SystemClock.elapsedRealtime()
        names[key]?.let { if(now-it.first<if(it.second.isEmpty())10000 else 180000)return it.second }
        val name=runCatching {
            val api=host.route("com.tencent.qqnt.troopmemberlist.ITroopMemberListRepoApi")
            val info=h.invoke(api,"getTroopMemberFromCache",group,person,null,"LiteBoxRecall") ?: return@runCatching ""
            listOf("troopnick","friendnick").firstNotNullOfOrNull { clean(field(info,it)).takeIf { text->text.isNotEmpty() } }.orEmpty()
        }.getOrDefault("")
        names[key]=now to name;return name
    }
    private fun notice(prefix:String,name:String,suffix:String,uin:String,uid:String):JSONObject {
        val items=JSONArray()
        if(prefix.isNotEmpty())items.put(JSONObject().put("type","nor").put("txt",prefix).put("col","1"))
        if(name.isNotEmpty())items.put(if(uin.isNotEmpty())JSONObject().put("type","qq").put("uin",uin).put("uid",uid).put("nm",name) else JSONObject().put("type","nor").put("txt",name).put("col","1"))
        if(suffix.isNotEmpty())items.put(JSONObject().put("type","nor").put("txt",suffix).put("col","1"))
        return JSONObject().put("text",prefix+name+suffix).put("items",items).put("uin",uin)
    }
    fun notice(recall:JSONObject,message:Any):JSONObject {
        val current=engine.shell.currentAccount()
        if(account!=current) { account=current;names.clear() }
        val role=recall.optInt("role")
        val sender=RecallPayload.identity(field(message,"senderUin"))
        val senderUid=RecallPayload.identity(field(message,"senderUid"))
        val operator=recall.optString("operator")
        // Old administrator journals have no actor. Never substitute the message's author.
        val roleName=when(role){1->"管理员";2->"群主";else->""}
        if(operator.isEmpty() && role!=0)return notice("该消息被${roleName}撤回","","","","")
        val actor=operator.ifEmpty { recall.optString("author").ifEmpty { senderUid.ifEmpty { sender } } }
        val actorUin=uin(actor).ifEmpty { if(actor==senderUid)sender else "" }
        val uid=if(actor.startsWith("u_"))actor else runCatching { RecallPayload.identity(h.invoke(host.route("com.tencent.relation.common.api.IRelationNTUinAndUidApi"),"getUidFromUin",actorUin)?.toString().orEmpty()).takeIf { it.startsWith("u_") }.orEmpty() }.getOrDefault("")
        val author=recall.optString("author").ifEmpty { senderUid.ifEmpty { sender } }
        val own=actor.isNotEmpty() && (actor==author || actor==senderUid && author==sender || actorUin.isNotEmpty() && actorUin==if(author==senderUid)sender else uin(author))
        if(own)return notice("该消息被","自己","撤回",actorUin,uid)
        val group=if(recall.optBoolean("group"))field(message,"peerUid") else ""
        val cached=cached(group,actorUin)
        val ownName=if(actor==senderUid || actorUin.isNotEmpty() && actorUin==sender)clean(field(message,"sendNickName")) else ""
        val name=cached.ifEmpty { ownName }.ifEmpty { if(actorUin.isNotEmpty())"QQ $actorUin" else "" }
        if(name.isEmpty())return notice("该消息被${roleName.ifEmpty { "对方" }}撤回","","","","")
        return notice("该消息被${roleName}",name,"撤回",actorUin,uid)
    }
}
