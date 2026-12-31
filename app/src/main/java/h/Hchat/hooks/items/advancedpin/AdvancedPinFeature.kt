package h.Hchat.hooks.items.advancedpin

import android.app.Activity
import android.content.ContentValues
import android.os.Handler
import android.os.Looper
import android.view.ContextMenu
import android.view.MenuItem
import android.widget.Toast
import com.Johnny.wcx.loader.compat.XC_MethodHook
import h.Hchat.event.Events
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.ConversationMenuExtension
import h.Hchat.hooks.core.ConversationMenuExtensionRegistry
import h.Hchat.hooks.core.ConversationMenuExtensionTarget
import h.Hchat.hooks.items.conversationgroup.ConversationGroupHomeProjection
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.hooks.items.quickcontactedit.ConversationMenuLocator
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

class AdvancedPinFeature : BaseFeature() {
    private var runtime: AdvancedPinRuntime? = null

    override fun featureId(): String = ID

    override fun name(): String = "高级置顶"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(AdvancedPinSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        runtime = AdvancedPinRuntime(context, ::logFeatureError)
        scheduleInstall()
        subscribe(Events.DexReady::class.java) { scheduleInstall() }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        runtime?.destroy()
        runtime = null
    }

    private fun scheduleInstall() {
        DexInstallScheduler.schedule(ID, name()) { runtime?.install() == true }
    }

    private fun logFeatureError(message: String, throwable: Throwable?) {
        logError(message, throwable)
    }

    companion object {
        const val ID = "advanced_pin"
    }
}

private class AdvancedPinRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private data class PinTarget(val activity: Activity, val talker: String)

    private val prefs = HchatStorage.preferences(context.hostContext(), AdvancedPinSettings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private val hookedMethods = ConcurrentHashMap.newKeySet<Method>()
    private val bindings = Collections.synchronizedMap(WeakHashMap<MenuItem, PinTarget>())
    private var menuExtension: ConversationMenuExtension? = null

    @Synchronized
    fun install(): Boolean {
        val create = ConversationMenuLocator.menuCreateMethod(context, logger) ?: return false
        val installed = hook(create, object : XC_MethodHook() {
            override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                addMenuItem(param)
            }
        })
        ensureMenuExtension()
        if (!installed) logger("高级置顶会话菜单 Hook 安装失败", null)
        return installed
    }

    fun destroy() {
        menuExtension?.let(ConversationMenuExtensionRegistry::unregister)
        menuExtension = null
        bindings.clear()
    }

    private fun ensureMenuExtension() {
        if (menuExtension != null) return
        val extension = object : ConversationMenuExtension {
            override val itemId: Int = MENU_ITEM_ID
            override val order: Int = 80

            override fun isVisible(target: ConversationMenuExtensionTarget): Boolean =
                enabled() && target.talker.isNotBlank() &&
                    !target.activity.isFinishing && !target.activity.isDestroyed

            override fun title(target: ConversationMenuExtensionTarget): String =
                if (isAdvancedPinned(target.talker)) "取消高级置顶" else "高级置顶"

            override fun onClick(target: ConversationMenuExtensionTarget) {
                if (!enabled()) return
                main.post { toggle(PinTarget(target.activity, target.talker)) }
            }
        }
        ConversationMenuExtensionRegistry.register(extension)
        menuExtension = extension
    }

    private fun addMenuItem(param: XC_MethodHook.MethodHookParam) {
        if (!enabled()) return
        val menu = param.args?.getOrNull(0) as? ContextMenu ?: return
        if (!installMenuClickHook(param.thisObject)) return
        val target = resolveTarget(param.thisObject) ?: return
        menu.removeItem(MENU_ITEM_ID)
        val title = if (isAdvancedPinned(target.talker)) "取消高级置顶" else "高级置顶"
        val groupId = runCatching { menu.getItem(0).groupId }.getOrDefault(0)
        val item = menu.add(groupId, MENU_ITEM_ID, 0, title)
        moveMenuItemToFront(menu, item, MENU_ITEM_ID)
        bindings[item] = target
    }

    private fun installMenuClickHook(listener: Any?): Boolean {
        listener ?: return false
        val method = KavaReflector.declaredFields(listener.javaClass)
            .asSequence()
            .filterNot { Modifier.isStatic(it.modifiers) }
            .mapNotNull { field -> KavaReflector.readField(field, listener) }
            .mapNotNull { callback ->
                KavaReflector.findMethod(
                    callback.javaClass,
                    "onMMMenuItemSelected",
                    MenuItem::class.java,
                    Integer.TYPE
                )
            }
            .firstOrNull { candidate ->
                candidate.returnType == Void.TYPE &&
                    candidate.declaringClass.name.startsWith("com.tencent.mm.ui.conversation.")
            } ?: return false
        return hook(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                handleMenuClick(param)
            }
        })
    }

    private fun handleMenuClick(param: XC_MethodHook.MethodHookParam) {
        if (!enabled()) return
        val item = param.args?.getOrNull(0) as? MenuItem ?: return
        if (item.itemId != MENU_ITEM_ID) return
        val target = bindings.remove(item) ?: return
        param.result = null
        main.post { toggle(target) }
    }

    private fun resolveTarget(listener: Any?): PinTarget? {
        listener ?: return null
        val fields = KavaReflector.declaredFields(listener.javaClass)
        val activity = fields.asSequence()
            .filter { Activity::class.java.isAssignableFrom(it.type) }
            .mapNotNull { KavaReflector.readField(it, listener) as? Activity }
            .firstOrNull() ?: return null
        val conversations = WeChatApis.conversations() ?: return null
        val talker = fields.asSequence()
            .filter { it.type == String::class.java }
            .mapNotNull { KavaReflector.readField(it, listener) as? String }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .firstOrNull { value ->
                runCatching { conversations.getConversation(value) != null }.getOrDefault(false)
            } ?: return null
        return PinTarget(activity, talker)
    }

    private fun isAdvancedPinned(talker: String): Boolean {
        return readFlag(talker) == AdvancedPinSettings.ADVANCED_PIN_FLAG
    }

    private fun readFlag(talker: String): Long? {
        val database = WeChatApis.database() ?: return null
        val rows = runCatching {
            database.query(
                "SELECT flag FROM rconversation WHERE username=? LIMIT 1",
                arrayOf(talker)
            )
        }.getOrNull() ?: return null
        return (rows.firstOrNull()?.get("flag") as? Number)?.toLong()
    }

    private fun toggle(target: PinTarget) {
        if (!enabled()) return
        val database = WeChatApis.database()
        if (database == null) {
            toast(target.activity, "数据库不可用")
            return
        }
        val current = readFlag(target.talker)
        if (current == null) {
            toast(target.activity, "会话不存在")
            return
        }
        val values = ContentValues()
        val originalKey = AdvancedPinSettings.KEY_ORIGINAL_FLAG_PREFIX + target.talker
        val pinned = current == AdvancedPinSettings.ADVANCED_PIN_FLAG
        if (pinned) {
            val restore = if (prefs.contains(originalKey)) prefs.getLong(originalKey, 0L) else 0L
            values.put("flag", restore)
            prefs.edit().remove(originalKey).apply()
        } else {
            prefs.edit().putLong(originalKey, current).apply()
            values.put("flag", AdvancedPinSettings.ADVANCED_PIN_FLAG)
        }
        val rows = runCatching {
            database.update("rconversation", values, "username=?", arrayOf(target.talker))
        }.getOrDefault(0)
        if (rows <= 0) {
            toast(target.activity, if (pinned) "取消高级置顶失败" else "高级置顶失败")
            return
        }
        runCatching { ConversationGroupHomeProjection.refresh() }
        toast(target.activity, if (pinned) "已取消高级置顶" else "已高级置顶")
    }

    private fun moveMenuItemToFront(menu: ContextMenu, item: MenuItem, targetItemId: Int) {
        var current: Class<*>? = menu.javaClass
        while (current != null && current != Any::class.java) {
            for (field in KavaReflector.declaredFields(current)) {
                if (!java.util.List::class.java.isAssignableFrom(field.type)) continue
                @Suppress("UNCHECKED_CAST")
                val items = KavaReflector.readField(field, menu) as? MutableList<Any?> ?: continue
                val index = items.indexOfFirst { candidate ->
                    candidate === item || (candidate as? MenuItem)?.itemId == targetItemId
                }
                if (index > 0) {
                    runCatching {
                        val moved = items.removeAt(index)
                        items.add(0, moved)
                    }
                }
                if (index >= 0) return
            }
            current = current.superclass
        }
    }

    private fun enabled(): Boolean =
        prefs.getBoolean(AdvancedPinSettings.KEY_ENABLE, AdvancedPinSettings.DEFAULT_ENABLE)

    private fun hook(method: Method, callback: XC_MethodHook): Boolean {
        if (Modifier.isAbstract(method.modifiers) || method.declaringClass.isInterface) return false
        if (!hookedMethods.add(method)) return true
        return runCatching {
            HookRegistry.get().hook(KavaReflector.accessible(method) ?: method, callback)
            true
        }.getOrElse {
            hookedMethods.remove(method)
            logger("安装高级置顶 Hook 失败: ${method.toGenericString()}", it)
            false
        }
    }

    private fun toast(activity: Activity?, message: String) {
        val target = activity?.takeUnless { it.isFinishing || it.isDestroyed } ?: return
        Toast.makeText(target.applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val MENU_ITEM_ID = 0x4841504E
    }
}
