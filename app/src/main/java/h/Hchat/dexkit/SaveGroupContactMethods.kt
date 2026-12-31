package h.Hchat.dexkit

import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.utils.KavaReflector
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Method

/** 微信群详情页「保存到通讯录」共用的原生入口。 */
internal class SaveGroupContactMethods private constructor(
    val roomService: Method,
    val update: Method,
    val unset: Method
) {
    companion object {
        private const val CACHE = "room_contact.v1"

        fun resolve(context: FeatureContext): SaveGroupContactMethods {
            val host = context.hostContext()
            val loader = context.hostClassLoader()
            val key = DexMethodCache.runtimeKey(host, loader)
            val prefs = DexMethodCache.prefs(host, "Hchat_group_contact_cache")
            val cached = DexMethodCache.loadList(prefs, key, loader, CACHE)
            from(cached)?.let { return it }
            DexMethodCache.clear(prefs, key, CACHE)
            var found: SaveGroupContactMethods? = null
            DexInstallScheduler.runDexKitTask {
                found = discover(context)
            }
            val methods = checkNotNull(found) { "微信保存群聊入口未就绪，请稍后重试" }
            DexMethodCache.saveList(prefs, key, CACHE, listOf(methods.roomService, methods.update, methods.unset))
            return methods
        }

        private fun discover(context: FeatureContext): SaveGroupContactMethods? {
            val loader = context.hostClassLoader()
            fun find(vararg anchors: String) = context.dexKitBridge().findMethod(FindMethod().apply {
                matcher(MethodMatcher().apply { usingEqStrings(*anchors) })
            })

            val click = find("room_save_to_contact", "room_placed_to_the_top").singleOrNull {
                it.declaredClassName == "com.tencent.mm.chatroom.ui.ChatroomInfoUI" &&
                    it.paramCount == 2 && it.returnTypeName == "boolean"
            } ?: return null
            val calls = click.invokes.associateBy { it.descriptor }
            val factory = find("MicroMsg.RoomServiceFactory", "get NotNullChatRoom %s")
                .singleOrNull { it.descriptor in calls } ?: return null
            val unset = find("MicroMsg.RContact", "unSetContact!! user:%s oldType:%d [%s]")
                .singleOrNull { it.descriptor in calls } ?: return null
            val update = calls.values.singleOrNull {
                it.declaredClassName == factory.returnTypeName && it.returnTypeName == "void" &&
                    it.paramCount == 2 && it.paramTypeNames[0].startsWith("com.tencent.mm.storage.") &&
                    it.paramTypeNames[1] == "boolean"
            } ?: return null
            return from(listOf(factory, update, unset).map { it.getMethodInstance(loader) })
        }

        private fun from(methods: List<Method>): SaveGroupContactMethods? {
            if (methods.size != 3 || methods.any { KavaReflector.isStatic(it) }) return null
            val (factory, update, unset) = methods
            val parameters = update.parameterTypes
            if (factory.parameterTypes.singleOrNull() != String::class.java ||
                factory.returnType != update.declaringClass || !factory.returnType.isInterface ||
                update.returnType != Void.TYPE || parameters.size != 2 || parameters[1] != Boolean::class.javaPrimitiveType ||
                !parameters[0].name.startsWith("com.tencent.mm.storage.") ||
                !unset.declaringClass.isAssignableFrom(parameters[0]) ||
                unset.returnType != Void.TYPE || unset.parameterTypes.isNotEmpty()
            ) return null
            return SaveGroupContactMethods(factory, update, unset)
        }
    }
}
