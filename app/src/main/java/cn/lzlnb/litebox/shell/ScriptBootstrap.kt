package cn.lzlnb.litebox.shell

internal object ScriptBootstrap { val source = """
import java.util.Date;
import java.text.SimpleDateFormat;
import android.app.Dialog;
Toast(message) { return scriptUtils.showToast("[" + scriptId + "] " + message); }
Toast(message, duration) { return scriptUtils.showToast("[" + scriptId + "] " + message, duration); }
getAppPath() { return scriptUtils.getAppPath(); }
getScriptPath() { return scriptUtils.getScriptPath(); }
getPackageName() { return scriptUtils.getPackageName(); }
isTim() { return scriptUtils.isTim(); }
load(scriptPath) { scriptUtils.loadScript(scriptPath); }
getThreadActivity() { return scriptUtils.getThreadActivity(); }
runOnMainThread(code) { return scriptUtils.runOnMainThread(code); }
isMainThread() { return scriptUtils.isMainThread(); }
read(filePath) { return scriptUtils.readFile(filePath); }
write(filePath, content) { return scriptUtils.writeFile(filePath, content); }
exists(filePath) { return scriptUtils.fileExists(filePath); }
del(filePath) { return scriptUtils.deleteFile(filePath); }
copy(sourcePath, targetPath) { return scriptUtils.copyFile(sourcePath, targetPath); }
log(message) { return scriptUtils.writeLog(message != null ? message.toString() : "null"); }
debug(message) { return scriptUtils.debug(message != null ? message.toString() : "null"); }
info(message) { return scriptUtils.info(message != null ? message.toString() : "null"); }
error(message) { return scriptUtils.error(message != null ? message.toString() : "null"); }
setData(key, value) { return scriptUtils.setData(key, value); }
getData(key) { return scriptUtils.getData(key); }
getString(key, defaultValue) { return scriptUtils.getString(key, defaultValue); }
getInt(key, defaultValue) { return scriptUtils.getInt(key, defaultValue); }
now() { return scriptUtils.getCurrentTimestamp(); }
time() { return scriptUtils.getCurrentTimeMillis(); }
sleep(millis) { return scriptUtils.sleep(millis); }
format(String pattern, Object... args) { return scriptUtils.format(pattern, args); }
getContact() { return scriptUtils.getCurrentContact(); }
getEdit() { return scriptUtils.getEditText(); }
send(contact, text) { return scriptUtils.sendMsg(contact, text); }
sendText(text) { return scriptUtils.sendMsg(scriptUtils.getCurrentContact(), text); }
sendText(contact, text) { return scriptUtils.sendMsg(contact, text); }
reply(contact, msgId, text) { return scriptUtils.sendReplyMsg(contact, msgId, text); }
card(contact, card) { return sendInstance.Card(contact, card); }
contact(type, peerUid) { return sendInstance.getContact(type, peerUid, null); }
video(contact, url) { return sendInstance.send_Video(contact, url); }
recall(contact, msgIds) { return scriptUtils.recallMessage(contact, msgIds); }
mute(groupId, uin, time) { return scriptUtils.muteGroupMember(groupId, uin, time); }
muteAll(groupId, mute) { return scriptUtils.muteGroupAll(groupId, mute); }
zan(uin, count) { return scriptUtils.sendZan(uin, count); }
isOwner(groupId, uin) { return scriptUtils.isGroupOwner(groupId, uin); }
isAdmin(groupId, uin) { return scriptUtils.isGroupAdmin(groupId, uin); }
isManager(groupId, uin) { return scriptUtils.isGroupManager(groupId, uin); }
addItem(displayName, functionName) { return scriptUtils.addItem(displayName, functionName); }
removeItem(displayName) { return scriptUtils.removeItem(displayName); }
clearItems() { return scriptUtils.clearItems(); }
clearAllItems() { return scriptUtils.clearAllItems(); }
getItemFunction(displayName) { return scriptUtils.getItemFunction(displayName); }
addMsgItem(displayName, functionName) { return scriptUtils.addMessageMenuItem(displayName, functionName); }
rmMsgItem(displayName) { return scriptUtils.removeMessageMenuItem(displayName); }
addAvatarItem(displayName, functionName) { return scriptUtils.addAvatarItem(displayName, functionName); }
addAvatarItem(displayName, functionName, category) { return scriptUtils.addAvatarItem(displayName, functionName, category); }
rmAvatarItem(displayName) { return scriptUtils.removeAvatarItem(displayName); }
getAvatarItems() { return scriptUtils.getAvatarItems(); }
setAvatarItemColor(itemKey, color) { return scriptUtils.setAvatarItemColor(itemKey, color); }
setAvatarItemColors(colorMap) { return scriptUtils.setAvatarItemColors(colorMap); }
friends() { return scriptUtils.getFriendList(); }
groups() { return scriptUtils.getGroupList(); }
cvUinUid(id) { return scriptUtils.cvUinUid(id); }
members(troopUin, fromServer) { return scriptUtils.getTroopMemberList(troopUin, fromServer); }
emoji(msg,id,type) { return scriptUtils.replyWithEmoji(msg,id,type); }
getpic(pic) { return scriptUtils.getPicUrl(pic); }
getContext() { return context; }
getActivity() { return scriptUtils.getThreadActivity(); }
""".trimIndent() }
