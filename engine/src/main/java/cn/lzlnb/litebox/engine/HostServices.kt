package cn.lzlnb.litebox.engine

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.app.Activity
import android.widget.EditText
import cn.lzlnb.litebox.api.ShellRuntime
import java.io.File

/** QQ adapters deliberately use the same cached, guarded HookAccess as other features. */
class HostServices(private val shell:ShellRuntime,private val guard:()->Unit) {
    private val h=shell.hooks()
    private fun call(target:Any,name:String,vararg args:Any?):Any? { guard();return h.invoke(target,name,*args) }
    private fun static(type:String,name:String,vararg args:Any?):Any? { guard();val c=h.type(type);return h.call(h.unique(h.named(c,name).filter { h.parameters(it).size==args.size }),null,*args) }
    fun route(name:String):Any=static("com.tencent.mobileqq.qroute.QRoute","api",h.type(name)) ?: error("宿主服务不可用: $name")
    fun runtime():Any=call(static("com.tencent.common.app.BaseApplicationImpl","getApplication")!!,"peekAppRuntime") ?: error("宿主正在启动")
    private fun service(name:String)=call(runtime(),"getRuntimeService",h.type(name),"")!!
    private fun pictureService():Any=call(service("com.tencent.qqnt.kernel.api.IKernelService"),"getMsgService") ?: error("QQ 图片缓存服务尚未就绪")
    internal fun prefetchOriginals(record:Any) {
        guard()
        val paths=HostPictureFiles(h,::pictureService,guard)
        val type=h.type("com.tencent.qqnt.kernel.nativeinterface.RichMediaElementGetReq")
        for(element in (h.get(record,"elements") as? List<*>)?.filterNotNull().orEmpty()) {
            guard()
            if((h.get(element,"elementType") as? Number)?.toInt()!=2)continue
            val pic=h.get(element,"picElement") ?: continue
            val path=paths.path(pic,1,0) ?: continue
            val file=File(path);val size=(h.get(pic,"fileSize") as? Number)?.toLong() ?: 0L
            if(file.isFile && file.length()>0 && file.length()>=size)continue
            val request=h.create(h.constructor(type))
            h.set(request,"msgId",h.get(record,"msgId"));h.set(request,"peerUid",h.get(record,"peerUid"));h.set(request,"chatType",h.get(record,"chatType"))
            h.set(request,"elementId",h.get(element,"elementId"));h.set(request,"downloadType",1);h.set(request,"thumbSize",0)
            h.set(request,"downSourceType",1);h.set(request,"triggerType",1)
            call(route("com.tencent.qqnt.msg.api.IMsgService"),"getRichMediaElement",request)
        }
    }
    fun activity():Activity? {
        val thread=static("android.app.ActivityThread","currentActivityThread") ?: return null
        val records=h.get(thread,"mActivities") as Map<*,*>
        return records.values.firstNotNullOfOrNull { record -> if(record!=null && h.get(record,"paused")==false)h.get(record,"activity") as? Activity else null }
    }
    fun edit():EditText? {
        val root=activity()?.window?.decorView ?: return null
        return ChatInput.find(root,root.resources.getIdentifier("input","id",shell.hostPackage()))
    }
    fun contact(type:Int,uid:String,guild:String?):Any {
        guard();val c=runCatching { h.type("com.tencent.qqnt.kernelpublic.nativeinterface.Contact") }.getOrElse { h.type("com.tencent.qqnt.kernel.nativeinterface.Contact") }
        val peer=if(type !in setOf(2,4) && uid.all { it.isDigit() })convertId(uid) else uid
        return h.create(h.constructor(c,Int::class.javaPrimitiveType,String::class.java,String::class.java),type,peer,guild ?: "")
    }
    fun convertId(id:String)=call(route("com.tencent.relation.common.api.IRelationNTUinAndUidApi"),if(id.all { it.isDigit() })"getUidFromUin" else "getUinFromUid",id)?.toString().orEmpty()
    private fun callback(type:Class<*>)=h.proxy(type) { _,_->null }
    private fun util()=route("com.tencent.qqnt.msg.api.IMsgUtilApi")
    private fun local(path:String):String {
        require(path.isNotBlank() && !path.contains("://")) { "请选择本地文件" }
        val root=File(shell.moduleDirectory(),"scripts").canonicalFile
        val file=File(path).canonicalFile
        require(file.toPath().startsWith(root.toPath()) && file.isFile) { "文件应位于脚本目录中" }
        return file.path
    }
    private fun elements(text:String):ArrayList<Any> {
        val result=ArrayList<Any>();val util=util();var offset=0
        Regex("\\[(pic|atUin)=([^]\\r\\n]+)]").findAll(text).forEach { match ->
            if(match.range.first>offset)result.add(call(util,"createTextElement",text.substring(offset,match.range.first))!!)
            val value=match.groupValues[2]
            result.add(if(match.groupValues[1]=="pic")call(util,"createPicElement",local(value),true,0)!! else {
                val uin=value.substringBefore(",atText=");val all=uin=="0" || uin=="all"
                val label=if(value.contains(",atText="))value.substringAfter(",atText=") else if(all)"@全体成员 " else "@$uin "
                call(util,"createAtTextElement",label,if(all)"0" else if(uin.all { it.isDigit() })convertId(uin) else uin,if(all)1 else 2)!!
            })
            offset=match.range.last+1
        }
        if(offset<text.length)result.add(call(util,"createTextElement",text.substring(offset))!!)
        return result
    }
    fun send(contact:Any,text:String)=sendElements(contact,elements(text))
    fun sendAwait(contact:Any,text:String)=sendElements(contact,elements(text),true)
    private fun sendElements(contact:Any,elements:ArrayList<Any>,awaitResult:Boolean=false):Boolean {
        guard();require(elements.isNotEmpty()) { "这条消息没有可复读的内容" }
        val c=h.type("com.tencent.qqnt.msg.api.impl.MsgServiceImpl");val target=h.create(h.constructor(c))
        // QQ also has sendMsg(Contact, long, ArrayList, callback): arity alone is ambiguous.
        val method=h.unique(h.named(c,"sendMsg").filter { method->h.parameters(method).let { p->p.size==4 && p[0].isInstance(contact) && p[1]==ArrayList::class.java && p[2]==HashMap::class.java && p[3].name=="com.tencent.qqnt.kernel.nativeinterface.IOperateCallback" } })
        return operation(h.parameters(method).last(),awaitResult) { cb->h.call(method,target,contact,elements,HashMap<Any,Any>(),cb) }
    }
    private fun operation(type:Class<*>,awaitResult:Boolean,submit:(Any)->Unit):Boolean {
        if(!awaitResult) { submit(callback(type));return true }
        check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) { "等待发送结果不能阻塞主线程" }
        val latch=CountDownLatch(1);val result=java.util.concurrent.atomic.AtomicReference<Int?>();val detail=java.util.concurrent.atomic.AtomicReference("")
        val cb=h.proxy(type) { name,args->
            if(name=="onResult" && args.firstOrNull() is Number) {
                var code=(args[0] as Number).toInt()
                var note=args.getOrNull(1)?.toString()?.take(160) ?: ""
                if(code==0) {
                    val map=args.getOrNull(2) as? Map<*,*>
                    val failed=map?.entries?.firstNotNullOfOrNull { entry->(entry.value as? Number)?.toInt()?.takeIf { it!=0 } }
                    if(failed!=null) { code=failed;if(note.isBlank())note="消息不支持转发或被 QQ 拒绝" }
                }
                result.set(code);detail.set(note);latch.countDown()
            };null
        }
        guard();submit(cb)
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30)
        while(!latch.await(100,TimeUnit.MILLISECONDS)) { guard();check(System.nanoTime()<deadline) { "QQ 尚未返回发送结果，请先检查聊天记录，避免重复发送" } };guard()
        check(result.get()==0) { "QQ 发送失败（${result.get()}）${detail.get().takeIf { it.isNotBlank() }?.let { "：$it" } ?: ""}" };return true
    }
    fun reply(contact:Any,id:Long,text:String):Boolean { val list=elements(text);list.add(0,call(util(),"createReplyElement",id)!!);return sendElements(contact,list) }
    fun video(contact:Any,url:String)=sendElements(contact,arrayListOf(call(util(),"createVideoElement",local(url))!!))
    fun card(contact:Any,json:String):Boolean {
        val method=h.strings("com.tencent","parse error = ","ArkMsgModel");val c=h.owner(method);val model=h.create(h.constructor(c))
        val parser=h.method(c,"",Boolean::class.javaPrimitiveType,String::class.java)
        check(h.call(parser,model,json)==true) { "卡片格式无效" };return sendElements(contact,arrayListOf(call(util(),"createArkElement",model)!!))
    }
    fun recall(contact:Any,ids:ArrayList<Long>):Boolean=recallMessages(contact,ids,false)
    internal fun recallAwait(contact:Any,id:Long):Boolean=recallMessages(contact,arrayListOf(id),true)
    private fun recallMessages(contact:Any,ids:List<Long>,awaitResult:Boolean):Boolean {
        guard();val service=route("com.tencent.qqnt.msg.api.IMsgService")
        val method=h.unique(h.named(service.javaClass,"recallMsg").filter { h.parameters(it).size==3 })
        for(id in ids) { guard();operation(h.parameters(method).last(),awaitResult) { cb->h.call(method,service,contact,id,cb) } }
        return true
    }
    fun friends():List<Map<String,Any?>> {
        guard()
        if(shell.hostPackage()=="com.tencent.tim")return timFriends()
        val rows=call(route("com.tencent.qqnt.ntrelation.friendsinfo.api.IFriendsInfoService"),"getAllFriend","FriendsManager_buildNormalOrGatheredUiMapsForNT") as List<*>
        guard()
        return rows.filterNotNull().map { row->
            guard()
            linkedMapOf("uin" to h.get(row,"uin"),"uid" to h.get(row,"uid"),"nick" to h.get(row,"nick"),"remark" to h.get(row,"remark"),"categoryId" to h.get(row,"categoryId"))
        }
    }
    private fun timFriends():List<Map<String,Any?>> {
        val tabs=route("com.tencent.qqnt.ntrelation.api.IFriendsTABService")
        val app=static("com.tencent.common.app.BaseApplicationImpl","getApplication") ?: error("TIM 好友服务尚未就绪")
        val runtime=call(app,"peekAppRuntime") ?: error("TIM 好友服务尚未就绪")
        val useKernel=call(tabs,"isNtDataService") as Boolean
        if(useKernel) {
            val kernel=call(runtime,"getRuntimeService",h.type("com.tencent.qqnt.kernel.api.IKernelService"),"")
                ?: error("TIM 好友服务尚未就绪")
            val specialCare=(call(tabs,"getSpecialCareCategoryId") as Number).toInt()
            return timKernelFriends(kernel,specialCare)
        }
        val data=call(runtime,"getRuntimeService",h.type("com.tencent.mobileqq.friend.api.IFriendDataService"),"")
            ?: error("TIM 好友服务尚未就绪")
        val rows=call(data,"getAllFriends") as? List<*> ?: error("TIM 好友列表尚未就绪")
        if(rows.isEmpty())return emptyList()
        val relation=route("com.tencent.relation.common.api.IRelationNTUinAndUidApi")
        return rows.filterNotNull().map { row->
            guard()
            val uin=(h.get(row,"uin") as? String).orEmpty()
            val uid=(call(relation,"getUidFromUin",uin) as? String).orEmpty()
            linkedMapOf("uin" to uin,"uid" to uid,"nick" to (h.get(row,"name") as? String).orEmpty(),
                "remark" to (h.get(row,"remark") as? String).orEmpty(),"categoryId" to h.get(row,"groupid"))
        }
    }
    private fun timKernelFriends(kernel:Any,specialCare:Int):List<Map<String,Any?>> {
        val trace="LiteBox_friends"
        val buddy=call(kernel,"getBuddyService") ?: error("TIM 好友服务尚未就绪")
        val request=h.type("com.tencent.qqnt.kernel.nativeinterface.BuddyListReqType")
        val categories=call(buddy,"getBuddyListFromCache",trace,h.getStatic(request,"KNOMAL")) as? List<*>
            ?: error("TIM 好友列表尚未就绪")
        val uids=LinkedHashSet<String>()
        for(category in categories.filterNotNull()) {
            guard()
            if((h.get(category,"categoryId") as Number).toInt()==specialCare)continue
            val members=h.get(category,"buddyUids") as List<*>
            for(uid in members)if(uid is String && uid.isNotEmpty())uids.add(uid)
        }
        if(uids.isEmpty())return emptyList()
        val profile=call(kernel,"getProfileService") ?: error("TIM 好友资料服务尚未就绪")
        val result=ArrayList<Map<String,Any?>>(uids.size)
        for(batch in uids.chunked(256)) {
            val members=ArrayList(batch)
            val profiles=call(profile,"getCoreAndBaseInfo",trace,members) as? Map<*,*>
                ?: error("TIM 好友资料尚未就绪")
            val numbers=call(profile,"getUinByUid",trace,members) as? Map<*,*> ?: emptyMap<Any,Any>()
            for(uid in batch) {
                guard()
                val row=profiles[uid] ?: continue
                val core=h.get(row,"coreInfo")
                val base=h.get(row,"baseInfo")
                val uin=(numbers[uid] as? Number)?.toLong()?.takeIf { it>0 }
                    ?: (h.get(row,"uin") as Number).toLong().takeIf { it>0 }
                val category=base?.takeIf { h.get(row,"isBuddy")==true }?.let { h.get(it,"categoryId") } ?: -1
                result.add(linkedMapOf("uin" to uin?.toString().orEmpty(),"uid" to uid,
                    "nick" to (core?.let { h.get(it,"nick") } as? String).orEmpty(),
                    "remark" to (core?.let { h.get(it,"remark") } as? String).orEmpty(),"categoryId" to category))
            }
        }
        guard()
        return result
    }
    fun groups():List<Map<String,Any?>> {
        val rows=runCatching { call(route("com.tencent.qqnt.troop.ITroopListRepoApi"),"getSortedJoinedValidTroopInfoFromCache") as List<*> }.getOrElse { call(service("com.tencent.mobileqq.troop.api.ITroopInfoService"),"getUiTroopListWithoutBlockedTroop") as List<*> }
        return rows.filterNotNull().map { row->val group=h.get(row,"troopuin").toString();linkedMapOf("group" to group,"encryptGroup" to if(group.length<=3)group else group.take(2)+"*".repeat(group.length-3)+group.takeLast(1),"groupName" to h.get(row,"troopname"),"groupOwner" to h.get(row,"troopowneruin"),"groupAndName" to "${h.get(row,"troopname")}-$group","groupInfo" to row) }
    }
    fun members(group:String,fromServer:Boolean):List<*>? {
        check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) { "members 不能阻塞主线程" }
        val api=route("com.tencent.qqnt.troopmemberlist.ITroopMemberListRepoApi");val method=h.unique(h.named(api.javaClass,"fetchTroopMemberList").filter { h.parameters(it).size==5 });val latch=CountDownLatch(1);val result=java.util.concurrent.atomic.AtomicReference<List<*>?>()
        val cb=h.proxy(h.parameters(method).last()) { _,args->if(args.any { it==true })result.set(args.firstOrNull { it is List<*> } as? List<*>);latch.countDown();null }
        h.call(method,api,group,null,fromServer,"GroupProfileActivity",cb);latch.await(3,TimeUnit.SECONDS);guard();return result.get()
    }
    fun mute(group:String,uin:String,time:Long):Boolean {
        val api=route("com.tencent.qqnt.troop.ITroopMemberOperationRepoApi");val method=h.unique(h.named(api.javaClass,"setMemberShutUp").filter { h.parameters(it).size==6 })
        return muteResult(h.parameters(method).last(),if(time==0L)"解除禁言" else "禁言") { cb->h.call(method,api,group,if(uin.all { it.isDigit() })convertId(uin) else uin,time,null,"",cb) }
    }
    fun muteAll(group:String,mute:Boolean):Boolean {
        val api=route("com.tencent.qqnt.troop.ITroopOperationRepoApi");val method=h.unique(h.named(api.javaClass,"modifyTroopShutUpTime").filter { h.parameters(it).size==4 })
        return muteResult(h.parameters(method).last(),if(mute)"全体禁言" else "全体解禁") { cb->h.call(method,api,group,if(mute)268435455L else 0L,null,cb) }
    }
    private fun muteResult(type:Class<*>,action:String,submit:(Any)->Unit):Boolean {
        guard();check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) { "禁言操作不能阻塞主线程" }
        // QQ j/f report (success, code, detail); the bool is derived from code == 0.
        check(h.named(type,"").count { method->
            val p=h.parameters(method)
            h.returns(method)==Void.TYPE && p.size==3 && p[0]==Boolean::class.javaPrimitiveType && p[1]==Int::class.javaPrimitiveType && p[2]==String::class.java
        }==1) { "当前 QQ 不支持确认禁言结果" }
        val latch=CountDownLatch(1);val received=java.util.concurrent.atomic.AtomicBoolean()
        val result=java.util.concurrent.atomic.AtomicReference<Pair<Boolean,Int>>()
        val cb=h.proxy(type) { _,args->
            if(args.size==3 && args[0] is Boolean && args[1] is Int && (args[2]==null || args[2] is String) && received.compareAndSet(false,true)) {
                result.set(Pair(args[0] as Boolean,args[1] as Int));latch.countDown()
            };null
        }
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12)
        guard();submit(cb)
        while(latch.count!=0L) {
            guard();val remaining=deadline-System.nanoTime()
            check(remaining>0) { "QQ 未返回${action}结果，请在群资料中核实，避免重复提交" }
            latch.await(minOf(remaining,TimeUnit.MILLISECONDS.toNanos(100)),TimeUnit.NANOSECONDS)
        }
        guard();val reply=result.get()
        check(reply.first && reply.second==0) { "QQ 未确认${action}成功（结果代码 ${reply.second}）" }
        return true
    }
    private fun create(type:String)=h.create(h.constructor(h.type(type)))
    fun groupRole(group:String,uin:String,owner:Boolean):Boolean {
        val info=call(service("com.tencent.mobileqq.troop.api.ITroopInfoService"),"getTroopInfo",group)!!
        return if(owner)h.get(info,"troopowneruin").toString()==uin else (call(info,"isOwnerOrAdmin",uin) as? Boolean ?: error("群身份暂不可用"))
    }
    fun groupClockIn(group:String,uin:String):Boolean {
        guard();val type=h.type("com.tencent.mobileqq.troop.clockin.handler.TroopClockInHandler")
        val first=arrayOf(Int::class.javaPrimitiveType,String::class.java,String::class.java,Boolean::class.javaPrimitiveType)
        val second=arrayOf(String::class.java,String::class.java,Int::class.javaPrimitiveType,Boolean::class.javaPrimitiveType)
        val method=h.unique(h.findStrings("com.tencent.mobileqq.troop.clockin.handler","OidbSvc.0xeb7","troopUin").filter {
            h.owner(it)==type && (h.modifiers(it) and 8)==0 && (h.parameters(it).contentEquals(first) || h.parameters(it).contentEquals(second))
        })
        val target=h.create(h.constructor(type,h.type("com.tencent.common.app.AppInterface")),runtime())
        guard();if(h.parameters(method)[0]==Int::class.javaPrimitiveType)h.call(method,target,0,group,uin,true) else h.call(method,target,group,uin,0,true)
        return true
    }
    fun isFriend(uin:String):Boolean {
        guard()
        val result=call(create("com.tencent.mobileqq.profilecard.api.impl.ProfileCardApiImpl"),"isFriend",uin)
        guard()
        return result==true
    }
    fun zan(uin:String,count:Int):Boolean {
        val runtime=runtime();val handler=call(runtime,"getBusinessHandler",h.getStatic(h.type("com.tencent.mobileqq.app.BusinessHandlerFactory"),"CARD_HANLDER"))!!
        val friend=isFriend(uin)
        val method=h.method(h.type("com.tencent.mobileqq.app.CardHandler"),"",Void.TYPE,Long::class.javaPrimitiveType,Long::class.javaPrimitiveType,ByteArray::class.java,Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Int::class.javaPrimitiveType)
        guard();h.call(method,handler,shell.currentAccount().toLong(),uin.toLong(),byteArrayOf(12,24,0,1,6,1,49,22,1,49),if(friend)1 else 10,count.coerceIn(1,20),0);return true
    }
    fun emoji(msg:Any,id:Int,type:Int):Boolean {
        guard();check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) { "回应表情请在后台线程调用" }
        require((h.get(msg,"chatType") as Number).toInt()==2) { "当前 QQ 仅支持群消息的表情回应" }
        require((h.get(msg,"sendStatus") as Number).toInt()==2) { "这条消息尚未发送成功，不能回应" }
        val serverId=(call(route("com.tencent.qqnt.emotion.api.IAIOEmoticonApi"),"convertToServer",id,type) as Number).toInt();require(serverId>=0) { "QQ 不支持这个回应表情" }
        val api=runCatching { route("com.tencent.qqnt.aio.adapter.api.IAIOEmoReplyApi") }.getOrElse { guard();h.create(h.constructor(h.type("com.tencent.qqnt.aio.adapter.api.impl.AIOEmoReplyApiImpl"))) }
        check(call(api,"isEmoReplyOpen",(h.get(msg,"peerUin") as Number).toLong())==true) { "当前群未开启表情回应" }
        val result=java.util.concurrent.CompletableFuture<Pair<Int,String>>()
        val callback=h.proxy(h.type("com.tencent.qqnt.kernel.nativeinterface.ISetMsgEmojiLikesCallback")) { method,args->if(method=="onSetMsgEmojiLikes")result.complete(Pair((args[0] as Number).toInt(),args.getOrNull(1)?.toString() ?: ""));null }
        guard();call(api,"setEmojiLikes",msg,serverId.toString(),type,true,callback)
        val reply=try { result.get(8,TimeUnit.SECONDS) } catch(error:java.util.concurrent.TimeoutException) { throw IllegalStateException("QQ 未返回回应结果，请先检查消息，避免重复提交",error) }
        guard();check(reply.first==0) { "QQ 拒绝回应（${reply.first}）：${reply.second.take(120)}" };return true
    }
    fun pictureUrl(pic:Any):String { guard();val md5=h.get(pic,"originImageMd5").toString();val url=runCatching { h.get(pic,"originImageUrl")?.toString() }.getOrNull();return if(url.isNullOrBlank())"https://gchat.qpic.cn/gchatpic_new/0/0-0-$md5/0?term=2&is_origin=1" else if(url.startsWith('/'))"https://multimedia.nt.qq.com.cn$url" else url }
    private fun voiceDirectory()=File(shell.moduleDirectory(),"cache/voice/${shell.currentAccount()}")

    // Video audio already has a codec. Do not pass it through the script voice converter.
    fun videoVoiceAwait(contact:Any,source:File):Boolean {
        guard()
        check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) { "音频提取请在后台线程执行" }
        val track=VideoVoice.extract(source,voiceDirectory(),guard)
        var retained=false
        try {
            val format=try {
                val type=h.type("com.tencent.qqnt.kernel.nativeinterface.PttFormatType")
                (h.getStatic(type,track.formatName) as? Enum<*>)?.ordinal
            } catch (_:ReflectiveOperationException) { null }
            checkNotNull(format) { "当前版本不支持以原音轨发送语音，未发送" }
            val digest=VoiceFiles.md5(track.file,guard)
            val (element,kept)=createVoiceElement(track.file,digest,track.millis.coerceAtLeast(1000),defaultVoiceWaves(),format)
            retained=kept
            return sendElements(contact,arrayListOf(element),true)
        } finally { if(!retained)track.file.delete() }
    }
    private fun defaultVoiceWaves()=arrayListOf<Byte>(28,26,43,29,31,61,34,49,51,56,52,74,41,62,66,46,25,57,51,70,33,45,39,27,68,58,46,59,59,63)
    private fun voiceWaves(waves:List<*>?):ArrayList<Byte> {
        val amplitudes=ArrayList<Byte>(waves.orEmpty().filterIsInstance<Number>().map { it.toByte() })
        return if(amplitudes.isEmpty())defaultVoiceWaves() else amplitudes
    }
    private fun createVoiceElement(prepared:File,digest:String,millis:Int,amplitudes:ArrayList<Byte>,format:Int?=null):Pair<Any,Boolean> {
        guard()
        val element=call(util(),"createPttElement",prepared.path,millis,ArrayList(amplitudes)) ?: error("QQ 无法准备语音")
        val ptt=h.get(element,"pttElement") ?: error("QQ 无法准备语音")
        val cached=File(h.get(ptt,"filePath") as? String ?: "")
        val retained=runCatching { cached.canonicalFile==prepared.canonicalFile }.getOrDefault(false)
        check(cached.isFile && cached.length()==prepared.length()) { "QQ 语音缓存准备失败，未发送" }
        check(digest.equals(h.get(ptt,"md5HexStr")?.toString(),true) && digest.equals(VoiceFiles.md5(cached,guard),true)) { "QQ 语音缓存校验失败，未发送" }
        // createPttElement defaults to SILK even when the cached bytes are AAC or MP3.
        if(format!=null)h.set(ptt,"formatType",format)
        guard();return element to retained
    }
    private fun sendVoiceTargets(targets:List<Any>,path:String,waves:List<*>?=null,expectedSize:Long=0,expectedMd5:String?=null,awaitResult:Boolean=false,onTargetSent:(()->Unit)?=null):Boolean {
        guard();check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) { "语音请在后台线程发送" }
        val directory=voiceDirectory()
        val prepared=VoiceFiles.prepare(File(path),directory,null,guard,expectedSize,expectedMd5)
        var retained=false
        try {
            val rawMillis=VoiceFiles.silkDurationMillis(prepared,guard) ?: error("此语音格式请用宿主转发")
            require(rawMillis>0) { "语音内容为空，未发送" }
            val millis=rawMillis.coerceAtLeast(1000)
            val amplitudes=voiceWaves(waves)
            val digest=VoiceFiles.md5(prepared,guard)
            for(destination in targets) {
                guard()
                val (element,kept)=createVoiceElement(prepared,digest,millis,amplitudes)
                if(kept)retained=true
                sendElements(destination,arrayListOf(element),awaitResult)
                onTargetSent?.invoke()
            }
            return true
        } finally { if(!retained)prepared.delete() }
    }
    private fun forwardedVoicePath(record:Any,element:Any):String {
        val ptt=h.get(element,"pttElement") ?: error("语音信息不可用")
        val expectedSize=(h.get(ptt,"fileSize") as? Number)?.toLong() ?: 0L
        fun readyFile(candidate:String?):String?=candidate?.takeIf {
            val file=File(it);file.isFile && file.length()>0 && (expectedSize<=0 || file.length()==expectedSize)
        }
        fun path():String? {
            readyFile(h.get(ptt,"filePath") as? String)?.let { return it }
            val type=h.type("com.tencent.qqnt.kernel.nativeinterface.RichMediaFilePathInfo");val info=h.create(h.constructor(type))
            h.set(info,"elementType",4);h.set(info,"elementSubType",3);h.set(info,"downloadType",1);h.set(info,"thumbSize",0)
            h.set(info,"md5HexStr",h.get(ptt,"md5HexStr"));h.set(info,"fileName",h.get(ptt,"fileName"));h.set(info,"fileUuid",h.get(ptt,"fileUuid"));h.set(info,"needCreate",false)
            runCatching { h.get(ptt,"importRichMediaContext")?.let { h.set(info,"importRichMediaContext",it) } }
            runCatching { h.get(ptt,"isInApplicationDataPath")?.let { h.set(info,"isInApplicationDataPath",it) } }
            return readyFile(call(pictureService(),"assembleMobileQQRichMediaFilePath",info) as? String)
        }
        var source=path()
        if(source==null) {
            val downloaded=OriginalPictureDownload(h,::pictureService,guard,"语音").await(record,element) { source=path();source!=null }
            source=source ?: readyFile(downloaded) ?: downloaded?.takeIf { File(it).isFile && File(it).length()>0 }
        }
        return source ?: error("请先播放语音完成下载，再转发")
    }
    fun delete(record:Any):Boolean {
        val service=create("com.tencent.qqnt.msg.api.impl.MsgServiceImpl")
        call(service,"deleteMsg",contact((h.get(record,"chatType") as Number).toInt(),h.get(record,"peerUid").toString(),null),arrayListOf((h.get(record,"msgId") as Number).toLong()),null);return true
    }
    fun repeat(record:Any,awaitResult:Boolean=false):Boolean {
        guard();val account=shell.currentAccount()
        fun repeatGuard() { guard();check(shell.sessionActive() && shell.currentAccount()==account) { "QQ 账号或会话已变化，请重新复读" } }
        repeatGuard()
        val target=contact((h.get(record,"chatType") as Number).toInt(),h.get(record,"peerUid").toString(),null)
        val elements=ArrayList((h.get(record,"elements") as List<*>).filterNotNull())
        require(elements.isNotEmpty()) { "这条消息没有可复读的内容" }
        if(elements.any { (h.get(it,"elementType") as Number).toInt() in setOf(4,5,10) }) {
            repeatGuard();return forward(record,arrayListOf(target),awaitResult)
        }
        val download=OriginalPictureDownload(h,::pictureService,::repeatGuard)
        val pictures=RepeatPictures(h,{ util() },HostPictureFiles(h,::pictureService,::repeatGuard),{ File(shell.moduleDirectory(),"cache/repeat-images/$account") },download::await,::repeatGuard)
        val prepared=ArrayList(elements.map { repeatGuard();if((h.get(it,"elementType") as Number).toInt()==2)pictures.prepare(record,it) else it })
        repeatGuard();return sendElements(target,prepared,awaitResult)
    }
    fun poke(record:Any) {
        guard();val api=route("com.tencent.qqnt.aio.adapter.api.IPaiYiPaiApi")
        val type=h.type("com.tencent.qqnt.kernel.nativeinterface.MsgRecord")
        require(type.isInstance(record)) { "当前消息不支持拍一拍" }
        // The host API obtains its own cached handler; both legacy handler constructors match QQAppInterface.
        val method=h.method(api.javaClass,"sendDoubleClickReq",Void.TYPE,type)
        h.call(method,api,record)
    }
    fun aiChat(group:String,name:String) {
        guard();val bundle=android.os.Bundle().apply { putInt("key_open_ai_chat_type",1) }
        val target=create("com.tencent.qqnt.aio.adapter.api.impl.AIOStarterApiImpl")
        call(target,"navigateToAIO",activity() ?: shell.context(),2,group,name,group.toLong(),bundle)
    }
    fun groupMuted(group:String):Boolean {
        val info=call(service("com.tencent.mobileqq.troop.api.ITroopInfoService"),"getTroopInfo",group)!!
        return (h.get(info,"dwGagTimeStamp") as Number).toLong()!=0L
    }
    fun forward(record:Any,targets:ArrayList<Any>,awaitResult:Boolean=false,onSent:((Int)->Unit)?=null):Boolean {
        guard();require(targets.isNotEmpty());val source=contact((h.get(record,"chatType") as Number).toInt(),h.get(record,"peerUid").toString(),null)
        val elements=(h.get(record,"elements") as List<*>).filterNotNull()
        val voices=elements.filter { (h.get(it,"elementType") as Number).toInt()==4 }
        if(voices.isNotEmpty()) {
            require(voices.size==1 && elements.all { (h.get(it,"elementType") as Number).toInt() in setOf(4,7) }) { "混合语音消息暂不支持转发，未发送" }
            val original=voices.single();val ptt=h.get(original,"pttElement") ?: error("语音信息不可用")
            val path=forwardedVoicePath(record,original);val size=(h.get(ptt,"fileSize") as? Number)?.toLong() ?: 0L;val md5=h.get(ptt,"md5HexStr")?.toString()
            if (VoiceFiles.isSilk(File(path))) return sendVoiceTargets(targets,path,h.get(ptt,"waveAmplitudes") as? List<*>,size,md5,awaitResult) { onSent?.invoke(1) }
        }
        val target=create("com.tencent.qqnt.msg.api.impl.MsgServiceImpl");val method=h.unique(h.named(target.javaClass,"forwardMsg").filter { method->h.parameters(method).let { p->p.size==5 && p[0]==ArrayList::class.java && p[1].isInstance(source) && p[2]==ArrayList::class.java && p[3]==ArrayList::class.java && p[4].name=="com.tencent.qqnt.kernel.nativeinterface.IForwardOperateCallback" } })
        val ok=operation(h.parameters(method).last(),awaitResult) { cb->h.call(method,target,arrayListOf((h.get(record,"msgId") as Number).toLong()),source,targets,null,cb) }
        if(ok)onSent?.invoke(targets.size)
        return ok
    }
    fun avatar(path:String):Boolean {
        guard();check(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) { "头像上传不能阻塞主线程" }
        val account=shell.currentAccount()
        fun uploadGuard() { guard();check(account.isNotEmpty() && shell.sessionActive() && shell.currentAccount()==account) { "QQ 账号或会话已变化，请重新检查头像" } }
        uploadGuard();require(File(path).isFile);val requestType=h.type("com.tencent.mobileqq.transfile.TransferRequest");val request=h.create(h.constructor(requestType))
        h.set(request,"mIsUp",true);h.set(request,"mLocalPath",path);h.set(request,"mFileType",22)
        val field=h.field(requestType,"mUpCallBack");val callbackType=h.fieldType(field)
        // 9.1.70 reports its terminal result through q; the other four audited
        // versions use o. Their same-shaped r/p callbacks are not completion.
        val terminal=listOf("o","q").flatMap { name->runCatching { h.named(callbackType,name).filter { method->
            val p=h.parameters(method)
            h.returns(method)==Void.TYPE && p.size==1 && runCatching {
                h.fieldType(h.field(p[0],"a"))==Int::class.javaPrimitiveType && h.fieldType(h.field(p[0],"b"))==Int::class.javaPrimitiveType
            }.getOrDefault(false)
        }.map { name to it } }.getOrDefault(emptyList()) }
        check(terminal.size==1) { "当前 QQ 不支持确认头像上传结果" }
        val replyType=h.parameters(terminal.single().second)[0];val event=terminal.single().first
        val latch=CountDownLatch(1);val received=java.util.concurrent.atomic.AtomicBoolean();val result=java.util.concurrent.atomic.AtomicReference<Any>()
        h.write(field,request,h.proxy(callbackType) { name,args->
            if(name==event && args.size==1 && replyType.isInstance(args[0]) && received.compareAndSet(false,true)) { result.set(args[0]);latch.countDown() };null
        })
        val controllerType=h.type("com.tencent.mobileqq.transfile.api.ITransFileController");val controller=call(runtime(),"getRuntimeService",controllerType)!!
        val transfer=h.method(controllerType,"transferAsync",Boolean::class.javaPrimitiveType,requestType)
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30)
        uploadGuard();check(h.call(transfer,controller,request)==true) { "QQ 拒绝启动头像上传" }
        while(latch.count!=0L) {
            uploadGuard();val remaining=deadline-System.nanoTime()
            check(remaining>0) { "QQ 未返回头像上传结果，请先检查头像，避免重复提交" }
            latch.await(minOf(remaining,TimeUnit.MILLISECONDS.toNanos(100)),TimeUnit.NANOSECONDS)
        }
        uploadGuard();val reply=result.get();val state=(h.get(reply,"a") as Number).toInt();val code=(h.get(reply,"b") as Number).toInt()
        check(state==0) { "QQ 头像上传失败（状态 $state，错误代码 $code）" }
        return true
    }
    private fun createService(command:String):Any { guard();return h.create(h.constructor(h.type("com.tencent.qphone.base.remote.ToServiceMsg"),String::class.java,String::class.java,String::class.java),null,shell.currentAccount(),command) }
    fun groupCard(group:String,uin:String,nickname:String):Boolean {
        val message=createService("friendlist.ModifyGroupCardReq");val extra=h.get(message,"extraData") as android.os.Bundle;val info=create("friendlist.stUinInfo")
        h.set(info,"dwuin",uin.toLong());h.set(info,"sName",nickname);h.set(info,"dwFlag",1)
        extra.putLong("dwZero",0);extra.putLong("dwGroupCode",group.toLong());extra.putSerializable("vecUinInfo",arrayListOf(info));extra.putLong("dwNewSeq",0)
        call(runtime(),"sendToService",message);return true
    }
    fun groupAdmin(group:String,uin:String,enabled:Boolean):Boolean {
        val method=h.strings("com.tencent.mobileqq.app","request set troop admin. troopCode: ","delete","add","unkonwn"," memberUin: ");val c=h.owner(method);val target=h.create(h.constructor(c))
        val intent=android.content.Intent().putExtra("command",0).putExtra("operation",(if(enabled)1 else 0).toByte()).putExtra("troop_code",group).putExtra("troop_member_uin",uin)
        call(target,"init",runtime(),null);call(target,"service",intent);return true
    }
    fun kick(group:String,uin:String,reject:Boolean):Boolean {
        val api=route("com.tencent.qqnt.troop.ITroopMemberOperationRepoApi");val method=h.unique(h.named(api.javaClass,"deleteTroopMember").filter { h.parameters(it).size==4 });val infoType=h.parameters(method)[0];val info=h.create(h.constructor(infoType))
        h.write(h.fieldOfType(infoType,String::class.java),info,group);h.write(h.fieldOfType(infoType,Boolean::class.javaPrimitiveType),info,reject)
        h.call(h.method(infoType,"",Void.TYPE,String::class.java),info,uin)
        guard();h.call(method,api,info,null,"TroopMemberListActivity",callback(h.parameters(method).last()));return true
    }
    fun groupTitle(group:String,uin:String,title:String):Boolean {
        val req=create("tencent.im.oidb.cmd0x8fc.Oidb_0x8fc\$ReqBody");val member=create("tencent.im.oidb.cmd0x8fc.Oidb_0x8fc\$MemberInfo")
        fun set(target:Any,field:String,value:Any)=call(h.get(target,field)!!,"set",value)
        set(req,"uint64_group_code",group.toLong());set(member,"uint64_uin",uin.toLong());val bytes=static("com.tencent.mobileqq.pb.ByteStringMicro","copyFromUtf8",title)!!
        set(member,"bytes_uin_name",bytes);set(member,"bytes_special_title",bytes);set(member,"uint32_special_title_expire_time",-1);call(h.get(req,"rpt_mem_level_info")!!,"add",member)
        val pkg=create("tencent.im.oidb.oidb_sso\$OIDBSSOPkg");set(pkg,"uint32_command",2300);set(pkg,"uint32_service_type",2)
        val raw=call(req,"toByteArray") as ByteArray
        val byteType=h.type("com.tencent.mobileqq.pb.ByteStringMicro");val bs=h.call(h.method(byteType,"copyFrom",byteType,ByteArray::class.java),null,raw)!!;set(pkg,"bytes_bodybuffer",bs)
        val intent=h.create(h.constructor(h.type("mqq.app.NewIntent"),android.content.Context::class.java,Class::class.java),shell.context(),h.type("com.tencent.biz.ProtoServlet")) as android.content.Intent
        intent.putExtra("cmd","OidbSvc.0x8fc_2").putExtra("data",call(pkg,"toByteArray") as ByteArray);call(runtime(),"startServlet",intent);return true
    }

    fun original(record: Any, pic: Any): File {
        guard()
        val element = (h.get(record,"elements") as List<*>).filterNotNull().first {
            runCatching { h.get(it,"picElement") === pic }.getOrDefault(false)
        }
        val files = HostPictureFiles(h,::pictureService,guard)
        val expected = (h.get(pic,"fileSize") as? Number)?.toLong() ?: 0L
        fun cached() = sequenceOf(
            runCatching { h.get(pic,"sourcePath") as? String }.getOrNull(),
            runCatching { files.path(pic,1,0) }.getOrNull()
        ).filterNotNull().map(::File).firstOrNull { it.isFile && it.length() > 0 && it.length() >= expected }
        cached()?.let { return it }
        val path = OriginalPictureDownload(h,::pictureService,guard).await(record,element) { cached() != null }
        guard()
        return cached() ?: path?.let(::File)?.takeIf { it.isFile && it.length() > 0 && it.length() >= expected }
            ?: error("请先在聊天中加载原图")
    }
    fun sendPicture(target: Any, image: File) {
        guard()
        check(image.isFile && image.length() > 0)
        sendElements(target,arrayListOf(call(util(),"createPicElement",image.path,true,0)!!),true)
    }
    internal fun compose(text: String, files: Map<String,File>): List<Any> {
        val result = arrayListOf<Any>()
        var last = 0
        for (match in Regex("\\[pic=([^]\\r\\n]+)]").findAll(text)) {
            val file = files[match.groupValues[1]]?.takeIf { it.isFile } ?: continue
            if (last < match.range.first) result.add(call(util(),"createTextElement",text.substring(last,match.range.first))!!)
            result.add(call(util(),"createPicElement",file.path,true,0)!!)
            last = match.range.last + 1
        }
        if (last < text.length) result.add(call(util(),"createTextElement",text.substring(last))!!)
        return result
    }
}
