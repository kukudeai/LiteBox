package cn.lzlnb.litebox.engine

import cn.lzlnb.litebox.api.HookAccess

/** Legacy public field names are part of the BeanShell callback ABI. */
class ScriptMessage(record:Any,h:HookAccess,host:HostServices,picture:(Any)->String = { host.pictureUrl(it) }) {
    @JvmField val msg=record
    @JvmField var senderUin=h.get(record,"senderUin").toString()
    @JvmField val peerUid=h.get(record,"peerUid").toString()
    @JvmField var sendNickName=h.get(record,"sendNickName")?.toString() ?: ""
    @JvmField val chatType=(h.get(record,"chatType") as Number).toInt()
    @JvmField val Contact=host.contact(chatType,peerUid,"")
    @JvmField val MySent=(h.get(record,"sendType") as Number).toInt()==1
    @JvmField var Content=""
    @JvmField val AtList=LinkedHashMap<Long,String>()
    @JvmField var isTxt=false
    @JvmField var isImg=false
    @JvmField var isCard=false
    @JvmField var isImg_txt=false
    @JvmField var isAudio=false
    @JvmField var isFile=false
    @JvmField var isReply=false
    @JvmField var msgType=0
    init {
        var imageContent="";var cardContent=""
        for(element in h.get(record,"elements") as List<*>) if(element!=null) {
            val text=runCatching { h.get(element,"textElement") }.getOrNull()
            if(text!=null) { isTxt=true;val content=h.get(text,"content").toString();Content+=content
                if(runCatching { (h.get(text,"atType") as Number).toInt()==2 }.getOrDefault(false)) {
                    val uin=runCatching { (h.get(text,"atUid") as Number).toLong() }.getOrElse { runCatching { h.get(text,"atNtUin").toString().toLong() }.getOrDefault(0L) }
                    if(uin!=0L)AtList[uin]=content.trim().removePrefix("@").trim()
                }
            }
            runCatching { h.get(element,"picElement") }.getOrNull()?.let { isImg=true;imageContent=runCatching { picture(it) }.getOrElse { _->host.pictureUrl(it) } }
            runCatching { h.get(element,"arkElement") }.getOrNull()?.let { isCard=true;cardContent=h.get(it,"bytesData")?.toString() ?: "" }
            if(runCatching { h.get(element,"pttElement") }.getOrNull()!=null)isAudio=true
            if(runCatching { h.get(element,"fileElement") }.getOrNull()!=null)isFile=true
            if(runCatching { h.get(element,"replyElement") }.getOrNull()!=null)isReply=true
        }
        isImg_txt=isTxt && isImg
        if(isImg)Content=imageContent
        if(isCard)Content=cardContent
        val type=(h.get(record,"msgType") as Number).toInt()
        msgType=when { type==5->8;type==7->7;isReply->6;type==3||isFile->5;isAudio->4;isImg_txt->3;isCard->2;isTxt||isImg->1;else->0 }
        if(type==5) {
            val event=record.toString()
            Regex("\\buin=(\\d+)").find(event)?.groupValues?.get(1)?.let { senderUin=it }
            Regex("\\bnm=([^,}\\]]+)").find(event)?.groupValues?.get(1)?.let { sendNickName=it }
        }
    }
}
