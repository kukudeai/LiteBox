package cn.lzlnb.litebox.engine

import android.content.Intent
import android.app.Notification
import android.app.NotificationManager
import android.net.Uri
import android.view.View
import cn.lzlnb.litebox.api.ShellRuntime
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Each host process has its own feature list and local preferences. */
class BusinessEngine(val shell: ShellRuntime, val settings: LocalSettings) {
    internal val utils = shell.hooks()
    internal val messages = MessageBindings(this)
    @Volatile var openMessage: ((MessageTarget) -> Unit)? = null
    @Volatile var scriptEvents: ScriptEvents? = null
    internal val options = ConcurrentHashMap<String, JSONObject>()
    private val states = ConcurrentHashMap<String, String>()
    private val reasons = ConcurrentHashMap<String, String>()
    private val boot = settings.features.associate { it.id to settings.active(it.id) }
    private val flags = ConcurrentHashMap(boot)
    @Volatile private var flashingImages: FlashingImageBlocking? = null
    @Volatile private lateinit var friendFeed: FriendFeed
    private companion object { const val DOWNLOAD_REDIRECT = "file.downloadRedirect" }

    internal fun diagnostic(stage: String, message: String, failure: Throwable? = null,
                            @Suppress("UNUSED_PARAMETER") positionsOnly: Boolean = false) {
        if (BuildConfig.DEBUG && failure != null)
            android.util.Log.d("LiteBox", "$stage $message (" + failure.javaClass.simpleName + ")")
    }

    fun status(id: String): String {
        if (settings.requiresRestart(id) && boot[id] != settings.active(id)) return "完整重启后生效"
        return when (states[id]) {
            "ready" -> ""
            "pending" -> "开启后重启"
            null -> "正在适配"
            else -> reasons[id] ?: "当前版本暂不支持"
        }
    }
    fun refresh() {
        for (spec in settings.features) {
            options[spec.id] = settings.options(spec)
            if (!spec.restart) flags[spec.id] = settings.active(spec.id)
        }
        if (::friendFeed.isInitialized) friendFeed.refresh()
        flashingImages?.refresh()
    }
    internal fun restartConfigured(id: String) = boot[id] == true
    internal fun deferUntilRestart(id: String) { states[id] = "pending" }
    internal fun earlyConfigured(id: String) = flags[id] == true
    internal fun enabled(id: String) = earlyConfigured(id) && states[id] == "ready" && shell.sessionActive()

    fun start() {
        refresh()
        EarlyFeatures(this).install()
        installDownloads()
        Thread({
            try {
                installFeatures()
                installDexFeatures()
                ChatAnimations(this).install()
                ChatTools(this).install()
                ScriptBindings(this).install()
                messages.install()
                OriginalImageLoading(this).install()
                RecallFeatures(this).install()
            } catch (failure: Throwable) {
                diagnostic("engine", "加载失败", failure)
            } finally {
                utils.finishDiscovery()
                for (spec in settings.features) {
                    if (states.putIfAbsent(spec.id, "unavailable") == null)
                        reasons[spec.id] = "当前版本暂不支持"
                }
            }
        }, "LiteBox-Community").apply { isDaemon = true; start() }
    }
    internal fun install(id: String, block: () -> Unit) {
        if (id !in boot) return
        utils.begin()
        try { block(); utils.commit(); states[id] = "ready" }
        catch (failure: Throwable) { diagnostic("feature.install.$id","安装失败",failure);utils.rollback(); states[id] = "unavailable"; reasons[id] = when(failure) {
            is ClassNotFoundException -> "当前宿主没有所需类"
            is NoSuchMethodException -> "方法签名未匹配或结果不唯一"
            is NoSuchFieldException -> "当前宿主字段结构不匹配"
            else -> "适配初始化失败（${failure.javaClass.simpleName}）"
        } }
    }
    internal fun adapterStatus(id: String, available: Boolean) {
        if (available) states[id] = "ready" else markUnsupported(id,"当前版本没有可用的入口")
    }
    internal fun markUnsupported(id:String,reason:String) {
        diagnostic("feature.unsupported.$id",reason)
        states[id]="unsupported";reasons[id]=reason
    }
    internal fun hook(id: String, member: java.lang.reflect.Member, after: Boolean = false,
                      matches: ((ShellRuntime.HookCall) -> Boolean)? = null, block: (ShellRuntime.HookCall) -> Unit) {
        val callback = ShellRuntime.HookCallback { call ->
            try {
                if (enabled(id) && (matches == null || matches(call))) block(call)
            } catch (failure: Throwable) {
                diagnostic("feature.execute.$id","执行失败",failure,true)
                states[id] = "error"; reasons[id] = "运行时适配失败，已停用该功能（${failure.javaClass.simpleName}）"
            }
        }
        utils.hook(member, if(after) null else callback, if(after) callback else null)
    }
    private fun method(name: String, member: String, returns: Class<*>, vararg args: Class<*>) = utils.method(utils.type(name),member,returns,*args)
    private fun constant(id: String, name: String, members: List<String>, value: Boolean) = install(id) {
        val type = utils.type(name)
        val methods = members.map { member -> utils.unique(utils.named(type, member).filter { utils.returns(it) == Boolean::class.javaPrimitiveType }) }
        methods.forEach { m -> hook(id,m) { it.result(value) } }
    }
    private fun installDownloads() {
        install(DOWNLOAD_REDIRECT) {
            val target=utils.unique(utils.named(utils.type("com.tencent.qqnt.kernel.api.impl.KernelServiceImpl"),"getInitSessionMobilePathConfig").filter { (utils.parameters(it).size==0 || utils.parameters(it).contentEquals(arrayOf(String::class.java))) && utils.returns(it).name=="com.tencent.qqnt.kernel.nativeinterface.InitSessionMobilePathConfig" })
            val configType=utils.returns(target)
            val filePath=utils.field(configType,"mobileQqFilePath")
            // 9.1.70 has only the main file path; later kernels add the application-data path.
            val appDataPath=try { utils.field(configType,"mobileQqAplicationDataFilePath") } catch(_:NoSuchFieldException) { null }
            val paths=listOfNotNull(filePath,appDataPath)
            check(paths.all { utils.fieldType(it)==String::class.java }) { "下载目录字段类型不匹配" }
            hook(DOWNLOAD_REDIRECT, target, after = true) { call ->
                val result = call.result() ?: return@hook
                val defaultPath = "/storage/emulated/0/Download/QQ/"
                val path = options[DOWNLOAD_REDIRECT]?.optString("savePath", defaultPath)?.trim()
                    ?.ifEmpty { defaultPath } ?: defaultPath
                val directory = File(path)
                if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                    diagnostic("feature.directory.$DOWNLOAD_REDIRECT", "无法创建下载目录，继续使用宿主目录")
                    return@hook
                }
                val savePath = path.trimEnd('/') + "/"
                for (field in paths) utils.write(field, result, savePath)
            }
        }
    }
    private fun installFeatures() {
        flashingImages = FlashingImageBlocking(this).also { it.installKnown() }
        constant("ui.blockPokeAnimation", "com.tencent.qqnt.aio.adapter.api.impl.AIOPokeApiImpl", listOf("vasPokeResExist", "isBigResReady"), false)
        val legacy9170=shell.hostPackage()=="com.tencent.mobileqq" && shell.hostVersion()=="9.1.70"
        val avatarSwitch="com.tencent.mobileqq.ai.avatar.api.impl.AIAvatarSwitchApiImpl"
        if(legacy9170 && runCatching { utils.type(avatarSwitch) }.exceptionOrNull() is ClassNotFoundException) {
            states["ui.blockQQShowAvatar"]="not-applicable";reasons["ui.blockQQShowAvatar"]="QQ 9.1.70 未包含新版 QQ 秀头像开关"
        } else constant("ui.blockQQShowAvatar",avatarSwitch,listOf("isAllEnable"),false)
        constant("media.emojiAsImage", "com.tencent.qqnt.aio.adapter.api.impl.RichMediaBrowserApiImpl", listOf("checkIsFavPicAndShowPreview"), false)
        val onlineStatus="com.tencent.mobileqq.onlinestatus.api.impl.OnlineStatusStableTABServiceImpl"
        if(legacy9170 && runCatching { utils.type(onlineStatus) }.exceptionOrNull() is ClassNotFoundException) {
            states["ui.forceNewOnlineStatus"]="not-applicable";reasons["ui.forceNewOnlineStatus"]="QQ 9.1.70 未包含新版在线状态实验服务"
        } else constant("ui.forceNewOnlineStatus",onlineStatus,listOf("isExperiment"),true)
        if (shell.hostPackage() == "com.tencent.mobileqq") install("ui.cancelMiniProgram") {
            val target = method("com.qqnt.widget.smartrefreshlayout.layout.SmartRefreshLayout","",Void.TYPE,Float::class.javaPrimitiveType!!,Boolean::class.javaPrimitiveType!!)
            hook("ui.cancelMiniProgram",target) { call -> if ((call.arguments()[0] as Float)>450f) call.arguments()[0]=450f }
        }
        install("message.replyRemoveAt") {
            val ext=utils.constructor(utils.type("com.tencent.qqnt.kernel.nativeinterface.AnonymousExtInfo"))
            val type=utils.type("com.tencent.mobileqq.aio.event.AIOMsgSendEvent\$MsgOnClickReplyEvent")
            val constructor=utils.constructors(type).filter { c ->
                val p=utils.parameters(c)
                p.isNotEmpty() && p[0].name=="com.tencent.mobileqq.aio.msg.AIOMsgItem" && (p.size==1 || (p.size==3 && p[1]==Int::class.javaPrimitiveType && p[2]==Boolean::class.javaPrimitiveType))
            }.single()
            val getter=utils.unique(utils.named(utils.parameters(constructor)[0],"getMsgRecord").filter { utils.parameters(it).size==0 })
            utils.requireFields(utils.returns(getter),"anonymousExtInfo")
            hook("message.replyRemoveAt",constructor) { call -> utils.call(getter,call.arguments()[0])?.let { utils.set(it,"anonymousExtInfo",utils.create(ext)) } }
        }
        install("ui.oldGroupNotification") {
            val type=utils.type("com.tencent.mobileqq.troop.api.impl.LaunchTroopSysMsgUIUtilApiImpl")
            val target=utils.unique(utils.named(type,"launchTroopNotificationWithRcmdFragment").filter { utils.returns(it)==Void.TYPE && utils.parameters(it).size==1 })
            val replacement=utils.method(type,"launchTroopNotificationFragment",Void.TYPE,*utils.parameters(target))
            hook("ui.oldGroupNotification",target) { call -> utils.call(replacement,call.receiver(),*call.arguments()); call.result(null) }
        }
        install("security.useSystemBrowser") {
            val target=method("com.tencent.mobileqq.text.style.LinkSpan","",Void.TYPE,View::class.java,String::class.java)
            hook("security.useSystemBrowser",target) { call ->
                val raw=(call.arguments()[1] as? String)?.trim() ?: return@hook
                val value=if(raw.startsWith("https://") || raw.startsWith("http://")) raw else if(raw.matches(Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}.*"))) "https://$raw" else return@hook
                val uri=Uri.parse(value)
                if(uri.host.isNullOrEmpty() || uri.userInfo!=null) return@hook
                (call.arguments()[0] as View).context.startActivity(Intent(Intent.ACTION_VIEW,uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                call.result(null)
            }
        }
        friendFeed=FriendFeed(this);friendFeed.install()
        installOutgoing()
        if (shell.hostPackage() != "com.tencent.mobileqq") install("security.blockNotification") {
            val target=utils.method(NotificationManager::class.java,"notify",Void.TYPE,String::class.java,Int::class.javaPrimitiveType,Notification::class.java)
            hook("security.blockNotification",target){ call ->
                val notification=call.arguments()[2] as? Notification ?: return@hook
                val text=notification.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return@hook
                val config=options["security.blockNotification"] ?: return@hook
                val rules=mapOf("blockNewFile" to "有新文件","blockMentioned" to "有人@我","blockMentionAll" to "@全体成员","blockNewAnnouncement" to "新公告","blockGroupTodo" to "群待办")
                if(rules.any { (key,keyword)->config.optBoolean(key) && text.contains(keyword) })call.result(null)
            }
        }

        install("ui.blockQzoneAds") {
            val names=listOf("com.qzone.reborn.feedx.itemview.ad.QZoneAdVideoFeedItemView","com.qzone.reborn.feedx.itemview.ad.QZoneAdBaseFeedItemView","com.qzone.reborn.feedpro.itemview.ad.QZoneAdBaseMediaFeedProItemView","com.qzone.reborn.feedpro.itemview.ad.card.QZoneCardAdFeedProItemView")
            val types=names.mapNotNull { runCatching { utils.type(it) }.getOrNull() }.filter { View::class.java.isAssignableFrom(it) }
            check(types.isNotEmpty())
            for(type in types)for(c in utils.constructors(type))hook("ui.blockQzoneAds",c,true){call ->
                val view=call.receiver() as View;view.visibility=View.GONE;view.layoutParams?.let { it.width=0;it.height=0;view.layoutParams=it };view.isEnabled=false;view.isClickable=false
            }
            // Feed constructors do not cover the separate detail-comment ad slots.
            // Both detail ABIs exist in all five sampled QQ versions; retain the
            // feed adapter if another host omits either detail implementation.
            for((name,data) in listOf(
                "com.qzone.reborn.feedpro.widget.comment.QZoneFeedProDetailBottomAdBlockView" to "com.tencent.gdtad.aditem.GdtAd",
                "com.qzone.reborn.feedx.presenter.detailcomment.QZoneFeedxDetailAdBlockView" to "com.qzone.proxy.feedcomponent.model.BusinessFeedData")) {
                val detail=runCatching {
                    val type=utils.type(name)
                    runCatching { utils.method(type,"bindData",Void.TYPE,Any::class.java,Int::class.javaPrimitiveType!!) }
                        // In 9.1.70 bindData is a synthetic bridge. Hook its
                        // concrete typed delegate instead of the filtered bridge.
                        .getOrElse { utils.method(type,"",Void.TYPE,utils.type(data),Int::class.javaPrimitiveType!!) }
                }.getOrNull()
                if(detail!=null)hook("ui.blockQzoneAds",detail) { it.result(null) }
            }
        }
    }
    private fun resizeOutgoingPicture(picture:Any,chatType:Int) {
        val width=(utils.get(picture,"picWidth") as Number).toInt()
        val height=(utils.get(picture,"picHeight") as Number).toInt()
        if(width<=0 || height<=0)return

        // Integer arithmetic keeps a second pass at the kernel boundary exactly idempotent.
        val longest=maxOf(width,height).toLong()
        val displayWidth=(width.toLong()*1080/longest).toInt().coerceAtLeast(1)
        val displayHeight=(height.toLong()*1080/longest).toInt().coerceAtLeast(1)
        utils.set(picture,"picWidth",displayWidth)
        utils.set(picture,"picHeight",displayHeight)
        if(chatType!=4) {
            utils.set(picture,"picSubType",0)
            utils.set(picture,"picType",1000)
        }
    }
    private fun installOutgoing() {
        val specs=listOf(
            Triple("message.smallEmoji","FaceElement",listOf("faceType")),
            Triple("media.voiceChangeStyle","PttElement",listOf("voiceChangeType")),
            Triple("media.imageRatio","PicElement",listOf("picWidth","picHeight","picSubType","picType","fileName")),
            Triple("media.imageDisplay","PicElement",listOf("summary")),
            Triple("file.fileRename","FileElement",listOf("filePath","fileName")))
        for((id,elementType,fields) in specs) install(id) {
            val contacts=setOfNotNull(
                runCatching { utils.type("com.tencent.qqnt.kernelpublic.nativeinterface.Contact") }.getOrNull(),
                runCatching { utils.type("com.tencent.qqnt.kernel.nativeinterface.Contact") }.getOrNull())
            val service=utils.type("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService\$CppProxy")
            val send=utils.unique(utils.named(service,"sendMsg").filter { utils.parameters(it).size>=3 && java.util.List::class.java.isAssignableFrom(utils.parameters(it)[2]) && utils.parameters(it)[1] in contacts })
            val element=utils.type("com.tencent.qqnt.kernel.nativeinterface.$elementType"); utils.requireFields(element,*fields.toTypedArray())
            val wrapper=utils.type("com.tencent.qqnt.kernel.nativeinterface.MsgElement")
            val field=when(elementType) {"FaceElement"->"faceElement";"PttElement"->"pttElement";"PicElement"->"picElement";else->"fileElement"}
            utils.requireFields(wrapper,field)
            if(id=="media.imageRatio") {
                val facade=utils.type("com.tencent.qqnt.msg.api.impl.MsgServiceImpl")
                val prepare=utils.unique(utils.named(facade,"sendMsg").filter { method ->
                    val parameters=utils.parameters(method)
                    utils.returns(method)==Void.TYPE && parameters.size==4 &&
                        parameters[0] in contacts &&
                        parameters[1]==ArrayList::class.java && parameters[2]==HashMap::class.java &&
                        parameters[3].name=="com.tencent.qqnt.kernel.nativeinterface.IOperateCallback"
                })
                // Repeat creates a fresh PicElement. Resize it before QQ prepares the outgoing message.
                hook(id,prepare) { call ->
                    val chatType=(utils.get(call.arguments()[0],"chatType") as Number).toInt()
                    (call.arguments()[1] as? List<*>)?.filterNotNull()?.forEach { item ->
                        utils.get(item,field)?.let { picture -> resizeOutgoingPicture(picture,chatType) }
                    }
                }
                val displaySize=utils.unique(utils.findSignature(
                    "com.tencent.mobileqq.aio.msglist.holder.base.util",utils.type("kotlin.Pair"),
                    element,Boolean::class.javaPrimitiveType!!))
                val extraType=runCatching { utils.field(element,"picElemExtraType") }.getOrNull()
                hook(id,displaySize) { call ->
                    val picture=call.arguments()[0] ?: return@hook
                    val fileName=utils.get(picture,"fileName") as? String ?: return@hook
                    if(!fileName.endsWith(".gif",true) ||
                        (utils.get(picture,"picType") as? Number)?.toInt()!=1000 ||
                        (utils.get(picture,"picSubType") as Number).toInt()!=0)return@hook
                    val width=(utils.get(picture,"picWidth") as Number).toInt()
                    val height=(utils.get(picture,"picHeight") as Number).toInt()
                    if(width<=0 || height<=0 || maxOf(width,height)!=1080)return@hook

                    // This helper only calculates dimensions. A temporary descriptor bypasses its
                    // case-sensitive .gif emoji cap while the original still selects GIF playback.
                    val displayPicture=utils.copy(picture)
                    utils.set(displayPicture,"fileName",fileName.dropLast(3)+"GIF")
                    if(extraType!=null && (utils.read(extraType,displayPicture) as? Number)?.toInt()==3)
                        utils.write(extraType,displayPicture,0)
                    call.arguments()[0]=displayPicture
                }
            }
            hook(id,send) { call ->
                (call.arguments()[2] as? List<*>)?.filterNotNull()?.forEach { item -> utils.get(item,field)?.let { value -> when(id) {
                    "message.smallEmoji" -> utils.set(value,"faceType",2)
                    "media.voiceChangeStyle" -> utils.set(value,"voiceChangeType",2)
                    "media.imageDisplay" -> utils.set(value,"summary",options[id]?.optString("caption","[图片]") ?: "[图片]")
                    "media.imageRatio" -> resizeOutgoingPicture(value,(utils.get(call.arguments()[1],"chatType") as Number).toInt())
                    "file.fileRename" -> {
                        val name=utils.get(value,"fileName") as? String ?: ""
                        if(name.endsWith(".apk",true) || name.endsWith(".apk.1",true)) {
                            val path=utils.get(value,"filePath") as? String ?: ""
                            val pm=shell.context().packageManager
                            val pkg=pm.getPackageArchiveInfo(path,0)
                            pkg?.applicationInfo?.let { app -> app.sourceDir=path;app.publicSourceDir=path
                                val label=app.loadLabel(pm).toString().replace(Regex("[\\\\/:*?\"<>|]"),"_").take(80)
                                utils.set(value,"fileName","${label}_${pkg.versionName ?: "0"}.APK") }
                        }
                    }
                } } }
            }
        }
    }
    private fun installDexFeatures() {
        flashingImages?.installFallback()
        if (shell.hostPackage() == CommunityCatalog.QQ) install(GroupNotifications.ID) {
            GroupNotifications(this).install()
        }
        if(shell.hostPackage()=="com.tencent.mobileqq") install("ui.hideMayKnow") {
            val target=utils.strings("com.tencent.mobileqq.activity.contacts.topentry","banner_recomlist_exp")
            check(utils.returns(target)==Void.TYPE); hook("ui.hideMayKnow",target) { it.result(null) }
        }
        if (shell.hostPackage() == "com.tencent.tim") install("ui.timShowAvatar") {
            TimAvatars(this).install()
        }
    }
}
