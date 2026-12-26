package cn.lzlnb.litebox.engine

import org.junit.Assert.*
import org.junit.Test
import cn.lzlnb.litebox.engine.GroupAction.*

class CommunityMessageTest {
    @Test fun allFifteenLongPressToolsAreListedWithoutDuplicates() {
        assertEquals(listOf("修改文本","回应表情","在线美女","提取音频","视频主页","图片外显","图片链接","好友装扮",
            "图片加解","上传头像","克隆头像","卡片代码","原始消息","声聊语音(声聊样式)","消息转发"),
            MessageAction.entries.map { it.label })
        for (host in listOf(CommunityCatalog.QQ,CommunityCatalog.TIM)) {
            val ids = CommunityCatalog.forHost(host).map { it.id }
            assertTrue("profile.avatarFunction" in ids && "message.longPressMessage" in ids)
        }
    }
    @Test fun memberIsLimitedToOwnCardAndRecall() {
        assertEquals(emptySet<GroupAction>(),GroupRights(false,false,false,false,false).allowed())
        assertEquals(setOf(RENAME,RECALL),GroupRights(false,false,true,false,false).allowed())
    }
    @Test fun adminCanOnlyModerateOrdinaryMembers() {
        val admin = GroupRights(false,true,false,false,false)
        assertEquals(setOf(MUTE,UNMUTE,KICK,RECALL,RENAME,MUTE_ALL),admin.allowed())
        assertEquals(setOf(RENAME,UNMUTE_ALL),admin.copy(targetAdmin=true,muted=true).allowed())
        assertEquals(setOf(RENAME),admin.copy(targetAdmin=null,muted=null).allowed())
        assertEquals(setOf(RENAME,RECALL,MUTE_ALL),admin.copy(self=true).allowed())
    }
    @Test fun ownerActionsMatchActualTargetState() {
        val owner = GroupRights(true,true,false,false,true)
        assertTrue(PROMOTE in owner.allowed() && DEMOTE !in owner.allowed())
        assertTrue(DEMOTE in owner.copy(targetAdmin=true).allowed())
        assertTrue(TITLE in owner.allowed())
        assertEquals(setOf(RENAME,RECALL,TITLE,UNMUTE_ALL), owner.copy(self=true).allowed())
        assertFalse(KICK in owner.copy(owner=false,admin=false).allowed())
    }
    @Test fun voiceResourceUsesOnlyTheExpectedNestedField() {
        val response = byteArrayOf(8,0,18,5,26,3,65,66,67)
        assertEquals("ABC",VoicePacket.resource(response))
        assertEquals("ABC",VoicePacket.resource(byteArrayOf(0,0,0,13)+response))
        assertThrows(IllegalArgumentException::class.java) { VoicePacket.resource(response.dropLast(1).toByteArray()) }
        assertThrows(IllegalStateException::class.java) { VoicePacket.resource(byteArrayOf(26,1,65)) }
        assertThrows(IllegalArgumentException::class.java) { VoicePacket.upload("10000","20000","missing") }
        assertTrue(VoicePacket.upload("10000","20000","01".repeat(16)).isNotEmpty())
        assertTrue(VoicePacket.publish("10000","ABC").isNotEmpty())
    }
}
