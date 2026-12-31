package h.Hchat.hooks.items.legacychatinput

import com.Johnny.wcx.loader.compat.XC_MethodHook
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.core.HookRegistry
import com.Johnny.wcx.preferences.WePrefs
import h.Hchat.utils.KavaReflector

class LegacyChatInputFeature : BaseFeature() {
    override fun featureId(): String = ID

    override fun name(): String = "恢复旧版聊天输入框"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(LegacyChatInputSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        // WCX 的 libxposed 入口没有 LoadPackageParam，直接从 hostContext 取包名；
        // HchatBootstrap 只在微信主进程运行，进程判断只在能拿到 lpparam 时做。
        val packageName = context.hostContext().packageName
        if (!packageName.startsWith(WECHAT_PACKAGE_PREFIX)) return
        val processName = context.loadPackageParam()?.processName
        if (processName != null && processName != packageName) return

        val versionCode = runCatching {
            context.hostContext().packageManager.getPackageInfo(packageName, 0).versionCode
        }.getOrElse {
            logError("读取微信版本失败，旧版输入框 Hook 未安装", it)
            return
        }
        val host = LegacyChatInputPolicy.host(versionCode) ?: return

        val classLoader = context.hostClassLoader()
        val configManagerClass = KavaReflector.loadClass(host.configManagerClass, classLoader)
        val configBaseClass = KavaReflector.loadClass(host.configBaseClass, classLoader)
        val inputBarConfigClass = KavaReflector.loadClass(
            LegacyChatInputPolicy.INPUT_BAR_CONFIG_CLASS_NAME,
            classLoader
        )
        if (configManagerClass == null || configBaseClass == null || inputBarConfigClass == null) {
            logError("微信 ${host.versionName} 输入栏配置类未找到，旧版输入框 Hook 未安装", null)
            return
        }
        if (!configBaseClass.isAssignableFrom(inputBarConfigClass)) {
            logError("输入栏配置类与配置读取方法参数不匹配，旧版输入框 Hook 未安装", null)
            return
        }

        val readMethods = runCatching {
            KavaReflector.declaredMethods(configManagerClass).filter { method ->
                method.name == CONFIG_READ_METHOD &&
                    method.returnType == Integer.TYPE &&
                    method.parameterTypes.contentEquals(arrayOf(configBaseClass))
            }
        }.getOrElse {
            logError("定位微信输入栏配置读取方法失败", it)
            return
        }
        val readMethod = readMethods.singleOrNull() ?: run {
            logError(
                "微信输入栏配置读取方法不唯一或不存在: " +
                    "${host.configManagerClass}#$CONFIG_READ_METHOD(${configBaseClass.name}):int",
                null
            )
            return
        }
        runCatching {
            HookRegistry.get().hook(readMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val config = param.args?.firstOrNull() ?: return
                    // WCX 设置页统一用 WePrefs，开关可即时生效，不依赖 Hchat 独立 prefs
                    val enabled = WePrefs.getBoolOrDef(KEY_WCX_ENABLE, false)
                    if (LegacyChatInputPolicy.shouldForceLegacy(
                            enabled = enabled,
                            versionCode = versionCode,
                            configClassName = config.javaClass.name
                        )
                    ) {
                        param.result = 0
                    }
                }
            })
        }.onFailure {
            logError("安装微信原生旧版输入栏配置 Hook 失败", it)
        }
    }

    companion object {
        const val ID = "restore_legacy_chat_input"
        const val KEY_WCX_ENABLE = "legacy_chat_input_restore"

        private const val WECHAT_PACKAGE_PREFIX = "com.tencent.mm"
        private const val CONFIG_READ_METHOD = "c"
    }
}

internal data class LegacyChatInputHost(
    val versionName: String,
    val versionCode: Int,
    val configManagerClass: String,
    val configBaseClass: String
)

internal object LegacyChatInputPolicy {
    const val INPUT_BAR_CONFIG_CLASS_NAME =
        "com.tencent.mm.repairer.config.chatting.RepairerConfigInputBarVoiceInput"

    private val hosts = listOf(
        LegacyChatInputHost("8.0.80", 3220, "tc2.e", "ee5.e"),
        LegacyChatInputHost("8.0.81", 3240, "pf2.e", "aj5.e")
    )

    fun host(versionCode: Int): LegacyChatInputHost? =
        hosts.firstOrNull { it.versionCode == versionCode }

    fun supportsVersion(versionCode: Int): Boolean = host(versionCode) != null

    fun shouldForceLegacy(enabled: Boolean, versionCode: Int, configClassName: String): Boolean =
        enabled && supportsVersion(versionCode) && configClassName == INPUT_BAR_CONFIG_CLASS_NAME
}
