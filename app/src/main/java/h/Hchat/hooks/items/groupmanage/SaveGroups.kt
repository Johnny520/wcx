package h.Hchat.hooks.items.groupmanage

import android.database.Cursor
import h.Hchat.dexkit.SaveGroupContactMethods
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.media.WeChatInternalServices
import h.Hchat.hooks.api.model.WeChatContact
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.utils.HLog
import h.Hchat.utils.KavaReflector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal object SaveGroups {
    @Volatile private var context: FeatureContext? = null

    fun init(context: FeatureContext) {
        this.context = context
    }

    fun destroy() {
        context = null
    }

    fun scan(account: String): List<WeChatContact> = readGroupCandidates(account, GroupMembership.ACTIVE)

    fun validate(account: String, ids: Set<String>): Boolean {
        if (ids.isEmpty() || account.isBlank() || account != currentGroupAccount()) return false
        val groups = readGroupCandidates(account, GroupMembership.ACTIVE, ids)
        return groups.mapTo(hashSetOf()) { it.wxId } == ids
    }

    suspend fun save(account: String, id: String, canContinue: () -> Boolean): Boolean =
        update(account, id, save = true, canContinue)

    suspend fun unsave(account: String, id: String, canContinue: () -> Boolean): Boolean =
        update(account, id, save = false, canContinue)

    private suspend fun update(account: String, id: String, save: Boolean, canContinue: () -> Boolean): Boolean {
        val runtime = context ?: return false
        if (account.isBlank() || account != currentGroupAccount()) return false
        var target = "ChatroomInfoUI.room_save_to_contact"
        try {
            val methods = SaveGroupContactMethods.resolve(runtime)
            if (context !== runtime || !canContinue()) return false
            target = methods.roomService.toString()
            val factory = checkNotNull(WeChatInternalServices.getService(
                runtime.dexFinder(), methods.roomService.declaringClass
            )) { "微信群聊服务尚未就绪" }
            val service = checkNotNull(KavaReflector.invokeOrThrow(methods.roomService, factory, id))

            // 首次定位可能耗时，拿到原生入口后再复查群状态和 Contact，防止保存或清理过期的目标。
            val membership = if (save) GroupMembership.ACTIVE else GroupMembership.INVALID
            val group = readGroupCandidates(account, membership, setOf(id)).singleOrNull() ?: return false
            if (group.wxId != id) return false
            if (!save && group.type and 1 == 0) return true
            val contactClass = methods.update.parameterTypes[0]
            target = contactClass.name + ".convertFrom(Cursor)"
            val contact = loadContact(contactClass, id) ?: return false
            if (KavaReflector.readField(contact, "field_username") != id ||
                KavaReflector.readField(contact, "field_type") != group.type ||
                context !== runtime || account != currentGroupAccount() || !canContinue()
            ) return false

            // 微信取消保存时先清除内存 Contact 的标志，再交给相应群类型的服务持久化并同步。
            if (!save) {
                target = methods.unset.toString()
                KavaReflector.invokeOrThrow(methods.unset, contact)
                if (context !== runtime || account != currentGroupAccount() || !canContinue()) return false
            }
            target = methods.update.toString()
            KavaReflector.invokeOrThrow(methods.update, service, contact, save)
            // 企业群取消保存可能只提交异步操作。只重读状态，绝不重复调用更新入口。
            val retries = if (!save && id.endsWith("@im.chatroom")) 8 else 0
            for (attempt in 0..retries) {
                if (attempt > 0) delay(250L)
                if (context !== runtime || account != currentGroupAccount() || !canContinue()) return false
                val type = WeChatApis.database()?.queryFirstString(
                    "SELECT type FROM rcontact WHERE username=? LIMIT 1", arrayOf(id), "type"
                )?.toIntOrNull() ?: return false
                if ((type and 1 != 0) == save) return account == currentGroupAccount()
            }
            return false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            HLog.e("[Hchat:GroupManagement] 群通讯录更新失败 version=${WeChatApis.version()?.versionName()} " +
                "save=$save target=$target", error)
            return false
        }
    }

    // 微信会先修改传入的 Contact。用完整记录构造独立对象，提交失败时避免污染共享联系人。
    private fun loadContact(contactClass: Class<*>, id: String): Any? {
        val constructor = checkNotNull(KavaReflector.findConstructor(contactClass))
        val convert = checkNotNull(KavaReflector.findMethodRecursive(contactClass, "convertFrom", Cursor::class.java))
        val cursor = WeChatApis.database()?.rawQuery(
            "SELECT rowid AS rowid, * FROM rcontact WHERE username = ?", arrayOf(id)
        ) ?: return null
        return cursor.use {
            if (!it.moveToNext()) return null
            val contact = checkNotNull(KavaReflector.newInstance(constructor))
            KavaReflector.invokeOrThrow(convert, contact, it)
            if (it.moveToNext()) null else contact
        }
    }
}
