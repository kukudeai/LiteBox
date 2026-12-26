package cn.lzlnb.litebox.engine

import org.json.JSONObject

/** Parse only the recall contract. Never infer identities by decoding arbitrary PB bytes. */
internal object RecallPayload {
    data class Event(val peer:String,val seq:Long,val record:JSONObject)
    private val identityPattern=Regex("(?:[1-9][0-9]{4,19}|u_[A-Za-z0-9_-]{8,64})")
    fun identity(value:String):String = value.takeIf(identityPattern::matches) ?: ""
    private fun one(data:ByteArray,n:Int):ProtoWire.Field? = ProtoWire.fields(data).filter { it.number==n }.let { require(it.size<=1);it.singleOrNull() }
    private fun children(data:ByteArray,n:Int):List<ByteArray> = ProtoWire.fields(data).filter { it.number==n }.map { require(it.wire==2);data.copyOfRange(it.value,it.end) }
    private fun scalar(data:ByteArray,n:Int,default:Long=0):Long = one(data,n)?.let { require(it.wire==0);it.scalar } ?: default
    private fun person(data:ByteArray,n:Int):String = one(data,n)?.let { field ->
        identity(when(field.wire) { 0->field.scalar.toString();2->data.copyOfRange(field.value,field.end).toString(Charsets.UTF_8);else->error("Invalid recall identity") })
    } ?: ""
    fun record(role:Int,operator:String,author:String,group:Boolean,legacy:Boolean=false):JSONObject {
        require(role in 0..2)
        return JSONObject().put("role",role).put("operator",identity(operator)).put("author",identity(author)).put("group",group).put("legacy",legacy)
    }
    fun stored(value:Any):JSONObject? = runCatching {
        if(value is Number) return@runCatching record(value.toInt(),"","",true,true)
        require(value is JSONObject)
        record(value.getInt("role"),value.optString("operator"),value.optString("author"),value.optBoolean("group",true),value.optBoolean("legacy"))
            .put("presentation",if(value.optString("presentation")=="local")"local" else "badge")
    }.getOrNull()
    fun events(bytes:ByteArray):List<Event> {
        val message=ProtoWire.bytes(bytes,1);val header=ProtoWire.bytes(message,2)
        val kind=ProtoWire.number(header,1);val sub=ProtoWire.number(header,2)
        if(!(kind==732L && sub==17L || kind==528L && sub==138L))return emptyList()
        val body=ProtoWire.bytes(ProtoWire.bytes(message,3),2)
        val result=ArrayList<Event>()
        if(kind==732L) {
            require(body.size>=7);val data=body.copyOfRange(7,body.size)
            val peer=scalar(data,4).toString();require(identity(peer)==peer)
            val node=children(data,11).single()
            val rawRole=scalar(node,7);require(rawRole in 0..2);val role=rawRole.toInt()
            val operator=person(node,1)
            // The legacy numeric contract has a separate administrator UIN (tag 8).
            // NT uses a UID in tag 1; author (metadata tag 6) is never an administrator fallback.
            val admin=if(role!=0 && one(node,8)?.wire==0)person(node,8) else ""
            val actor=admin.ifEmpty { operator }
            for(meta in children(node,3)) {
                val seq=scalar(meta,1);require(seq>0)
                val author=person(meta,6)
                result.add(Event(peer,seq,record(role,actor,author,true)))
            }
        } else {
            val meta=ProtoWire.bytes(message,1);val peer=person(meta,2);require(peer.isNotEmpty())
            for(node in children(body,1)) {
                val seq=scalar(node,20);require(seq>0)
                // Private recalls have no administrator: the saved message's sender is
                // authoritative. NT tag 1's actor semantics are not documented in Java DEX.
                result.add(Event(peer,seq,record(0,"","",false)))
            }
        }
        require(result.size in 1..512 && result.map { it.peer+":"+it.seq }.distinct().size==result.size)
        return result
    }
}
