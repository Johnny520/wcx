package h.Hchat.hooks.items.emojilimit

import com.Johnny.wcx.loader.compat.XC_MethodHook
import com.Johnny.wcx.preferences.WePrefs
import h.Hchat.dexkit.DexMethodCache
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Method
import java.lang.reflect.Modifier

class EmojiCollectionLimitFeature : BaseFeature() {
    override fun featureId() = ID
    override fun name() = "扩展表情收藏上限"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(object : SimpleFeatureSettingsProvider(
            ID, name(), "将本机收藏上限提高到 5000", FeatureSettingsProvider.CATEGORY_PRACTICAL
        ) {})
    }

    override fun onFeatureInstall(context: FeatureContext) {
        // 直接读宿主 PackageInfo，不依赖 WeChatApis.version() 的 DexKit 解析时序
        val info = runCatching {
            @Suppress("DEPRECATION")
            context.hostContext().packageManager.getPackageInfo("com.tencent.mm", 0)
        }.getOrNull() ?: return
        val versionCode = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P)
                info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        }.getOrDefault(0L)
        val target = EmojiCollectionLimitPolicy.target(info.packageName, info.versionName, versionCode)
            ?: return

        // Install the hook on supported hosts so the switch can take effect during this process.
        DexInstallScheduler.schedule(ID, name()) { installLimitHook(context, target) }
    }

    private fun installLimitHook(context: FeatureContext, target: EmojiCollectionLimitTarget): Boolean {
        val host = context.hostContext()
        val loader = context.hostClassLoader()
        val prefs = DexMethodCache.prefs(host, "Hchat_emoji_collection_limit_method_cache")
        val runtimeKey = DexMethodCache.runtimeKey(host, loader)
        val cached = DexMethodCache.load(prefs, runtimeKey, loader, CACHE_METHOD)
            ?.takeIf { isLimitGetter(it, target) }
        // The storage full check, collection manager and album picker share this getter.
        val method = cached ?: context.dexKitBridge().findMethod(
            FindMethod().matcher(
                MethodMatcher().declaredClass(target.getterClass).name("a").paramCount(0)
                    .returnType("int").usingEqStrings(EmojiCollectionLimitPolicy.ANCHOR_STRING)
            )
        ).singleOrNull()?.getMethodInstance(loader)?.takeIf { isLimitGetter(it, target) }
        if (method == null) {
            DexMethodCache.clear(prefs, runtimeKey, CACHE_METHOD)
            logError("未匹配收藏上限方法 ${target.getterClass}.a()I，跳过 Hook", null)
            return false
        }

        HookRegistry.get().hook(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (WePrefs.getBoolOrDef(KEY_WCX_ENABLE, false)) param.result = EXPANDED_LIMIT
            }
        })
        if (cached == null) DexMethodCache.save(prefs, runtimeKey, CACHE_METHOD, method)
        return true
    }

    private fun isLimitGetter(method: Method, target: EmojiCollectionLimitTarget): Boolean =
        method.declaringClass.name == target.getterClass && method.name == "a" && method.parameterCount == 0 &&
            method.returnType == Int::class.javaPrimitiveType && Modifier.isPublic(method.modifiers) &&
            Modifier.isStatic(method.modifiers)

    companion object {
        const val ID = "emoji_collection_limit"
        const val KEY_WCX_ENABLE = "emoji_collection_limit_5000"
        const val KEY_ENABLED = "enabled"
        const val DEFAULT_ENABLED = false
        private const val EXPANDED_LIMIT = 5000
        private const val CACHE_METHOD = "limit_getter_v1"
    }
}

internal data class EmojiCollectionLimitTarget(
    val versionName: String,
    val versionCode: Long,
    val getterClass: String
)

internal object EmojiCollectionLimitPolicy {
    const val PACKAGE_NAME = "com.tencent.mm"
    const val ANCHOR_STRING = "CustomEmojiMaxSize"

    private val targets = listOf(
        EmojiCollectionLimitTarget("8.0.80", 3220L, "tr.a0"),
        EmojiCollectionLimitTarget("8.0.81", 3240L, "cs.b0")
    )

    fun target(packageName: String?, versionName: String?, versionCode: Long): EmojiCollectionLimitTarget? {
        if (packageName != PACKAGE_NAME) return null
        return targets.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }
    }
}
