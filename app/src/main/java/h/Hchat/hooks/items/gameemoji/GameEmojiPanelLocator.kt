package h.Hchat.hooks.items.gameemoji

import android.content.Context
import android.view.View
import h.Hchat.dexkit.DexMethodCache
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.utils.KavaReflector
import java.lang.reflect.Method

internal data class GameEmojiPanelMethods(val click: Method, val longClick: Method, val preview: Method)

internal object GameEmojiPanelLocator {
    private const val CACHE = "panel_gestures_v1"

    fun locate(context: FeatureContext): GameEmojiPanelMethods? {
        val loader = context.hostClassLoader()
        val host = context.hostContext()
        val prefs = DexMethodCache.prefs(host, "Hchat_game_emoji_method_cache")
        val key = DexMethodCache.runtimeKey(host, loader)
        val saved = DexMethodCache.loadList(prefs, key, loader, CACHE)
        if (saved.size == 3) {
            val (click, longClick, preview) = saved
            if (isClick(click) && isClick(longClick) && click != longClick &&
                click.declaringClass == longClick.declaringClass &&
                click.parameterTypes.contentEquals(longClick.parameterTypes) && isPreview(preview)
            ) return GameEmojiPanelMethods(click, longClick, preview)
        }

        // 74、77、80 的 a/b 与其它版本相反，按随机表情调用链区分点按和长按。
        val bridge = context.dexBridgeHolder()
        val target = bridge.findMethodsByStrings("MicroMsg.EmojiPanelClickListener", "getRandomEmoji(...)")
            .singleOrNull() ?: return null
        val callbacks = KavaReflector.declaredMethods(KavaReflector.loadClass(target.className, loader))
            .filter(::isClick)
        val click = callbacks.singleOrNull { it.name == target.methodName } ?: return null
        val longClick = callbacks.singleOrNull {
            it != click && it.parameterTypes.contentEquals(click.parameterTypes)
        } ?: return null
        val popup = bridge.findClassesByStrings("MicroMsg.EmojiOperatePopupHelper").singleOrNull() ?: return null
        val preview = KavaReflector.declaredMethods(KavaReflector.loadClass(popup, loader))
            .singleOrNull(::isPreview) ?: return null
        DexMethodCache.saveList(prefs, key, CACHE, listOf(click, longClick, preview))
        return GameEmojiPanelMethods(click, longClick, preview)
    }

    private fun isClick(method: Method): Boolean {
        val args = method.parameterTypes
        return !KavaReflector.isStatic(method) && !KavaReflector.isAbstract(method) &&
            method.returnType == Void.TYPE && args.size == 4 && args[0] == View::class.java &&
            args[1] == Context::class.java && args[2] == Integer.TYPE && !args[3].isPrimitive
    }

    private fun isPreview(method: Method): Boolean =
        !KavaReflector.isStatic(method) && !KavaReflector.isAbstract(method) &&
            method.returnType == Boolean::class.javaPrimitiveType &&
            method.parameterTypes.contentEquals(arrayOf(View::class.java, Any::class.java))
}
