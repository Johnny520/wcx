package com.Johnny.wcx.features.hchat

import android.content.Context
import com.Johnny.wcx.constants.PackageNames
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.reflection.ClassLoaders
import h.Hchat.dexkit.DexBridgeHolder
import h.Hchat.dexkit.DexFinder
import h.Hchat.event.EventBus
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.Feature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.hooks.api.core.WechatApiFeature
import h.Hchat.hooks.items.emojilimit.EmojiCollectionLimitFeature
import h.Hchat.hooks.items.groupleave.GroupLeaveMonitorFeature
import h.Hchat.hooks.items.payment.core.AutoRedPacketFeature
import h.Hchat.hooks.items.payment.gift.AutoGiftFeature
import h.Hchat.hooks.items.floatingchatfooter.FloatingChatFooterFeature
import h.Hchat.hooks.items.floatingchattopbar.FloatingChatTopBarFeature
import h.Hchat.hooks.items.grouprename.GroupRenameMonitorFeature
import h.Hchat.hooks.items.legacychatinput.LegacyChatInputFeature
import h.Hchat.hooks.items.linkparse.LinkParseFeature
import h.Hchat.hooks.items.quicktoolbar.QuickToolbarFeature
import h.Hchat.hooks.items.script.ScriptPluginFeature
import h.Hchat.hooks.items.zombiecheck.ZombieCheckFeature
import h.Hchat.loader.utils.NativeLibraryLoader
import h.Hchat.preferences.ConfigStore
import h.Hchat.ui.UIRegistry
import com.Johnny.wcx.loader.compat.XC_LoadPackage
import h.Hchat.dexkit.DexKitQueryBridge
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.DexKitCacheBridge

/**
 * WCX 侧的 Hchat 脚本子系统引导。
 *
 * 设计原则（可插拔）：
 * - 只安装脚本链路的最小集合：[WechatApiFeature]（微信公共 API）+ [ScriptPluginFeature]（脚本插件）。
 *   Hchat 其余 Feature（会话分组/防撤回/自动回复等）一律不装，避免与 WCX 现有同名功能双 Hook 冲突。
 * - 引导只新增、不修改 WCX 既有初始化：拿掉本文件与 [com.Johnny.wcx.loader.startup.WeLauncher] 里的
 *   一行调用，脚本子系统即完全下线，其余功能零影响。
 * - 32 位进程直接跳过（Hchat 的 Proot/silk 等原生库只有 arm64-v8a）。
 *
 * 初始化顺序对齐上游 FeatureManager.installAll 语义：
 * 1) Native 库（dexkit/silk）；2) DexKit 后台任务内构建 DexFinder/DexBridgeHolder/FeatureContext；
 * 3) 全部 Feature 先 onInit（注册 settings provider）再 install；4) markDexBridgeReady 放行 BRIDGE 阶段任务。
 */
object HchatBootstrap {

    private const val TAG = "[WCX:HchatBootstrap]"

    /** 已完成引导标记（供诊断页查询，只读）。 */
    @Volatile
    var bootstrapped: Boolean = false
        private set

    /** 实验室里由本引导按 WePrefs 开关按需安装的 Hchat Feature。 */
    val LAB_SWITCH_KEYS = setOf(
        "glass_top_bar_enable", "glass_bottom_bar_enable",
        "glass_quick_toolbar_enable", "auto_gift_enable"
    )

    @Volatile private var runtimeContext: FeatureContext? = null
    private val labFeatures = java.util.concurrent.ConcurrentHashMap<String, BaseFeature>()

    /** 实验室开关变化时即时安装/卸载对应 Feature，无需重启微信。 */
    fun setLabSwitch(key: String, enabled: Boolean) {
        if (key !in LAB_SWITCH_KEYS) return
        val ctx = runtimeContext ?: return
        val factory: () -> BaseFeature = when (key) {
            "glass_top_bar_enable" -> ::FloatingChatTopBarFeature
            "glass_bottom_bar_enable" -> ::FloatingChatFooterFeature
            "glass_quick_toolbar_enable" -> ::QuickToolbarFeature
            "auto_gift_enable" -> ::AutoGiftFeature
            else -> return
        }
        runCatching {
            if (enabled) {
                if (!labFeatures.containsKey(key)) {
                    val feature = factory()
                    feature.onInit(ctx)
                    feature.install(ctx)
                    labFeatures[key] = feature
                    WeLogger.i(TAG, "实验室开关即时安装: $key")
                }
            } else {
                labFeatures.remove(key)?.let { feature ->
                    feature.onDestroy(ctx)
                    WeLogger.i(TAG, "实验室开关即时卸载: $key")
                }
            }
        }.onFailure { WeLogger.e(TAG, "实验室开关切换失败: $key", it) }
    }

    fun install(hostContext: Context) {
        if (!android.os.Process.is64Bit()) {
            WeLogger.i(TAG, "32 位进程，跳过 Hchat 脚本子系统引导")
            return
        }
        Thread({
            try {
                val moduleClassLoader: ClassLoader = HchatBootstrap::class.java.classLoader
                    ?: ClassLoaders.MODULE

                // 1. Native 库：dexkit 必需；silk 可选（语音编码，失败只降级不影响脚本）。
                val nll = NativeLibraryLoader()
                nll.loadDexKit(hostContext, moduleClassLoader)
                runCatching { nll.loadSilkCodec(hostContext, moduleClassLoader) }

                // 2. 模块自身 Context（上游用固定包名 h.Hchat；WCX 模块包名不同，用 PackageNames.MODULE）。
                val moduleContext: Context = runCatching {
                    hostContext.createPackageContext(
                        PackageNames.MODULE,
                        Context.CONTEXT_IGNORE_SECURITY or Context.CONTEXT_INCLUDE_CODE
                    )
                }.getOrNull() ?: hostContext

                val configStore = ConfigStore(hostContext)

                // 3. DexKit 解析在后台任务中完成（DexInstallScheduler 统一生成代保护）。
                //    宿主微信的 apk 路径与 ClassLoader 直接从 hostContext 获取
                //    （WCX 的 StartupAgent 加载链没有 XC_LoadPackage.LoadPackageParam，
                //    这里按上游 FeatureContext 的要求合成一个等价的 LoadPackageParam）。
                DexInstallScheduler.runDexKitTask {
                    try {
                        val apkPath = hostContext.applicationInfo.sourceDir
                        val hostClassLoader = hostContext.classLoader
                        // WCX 的 libxposed 加载链没有 LoadPackageParam；api-82 jar 里该类构造器均不可用
                        // （无参与 (String) 都不存在）。优先取 legacy 入口缓存的真实 lpparam，
                        // 取不到就传 null（LegacyChatInputFeature 已改为不依赖 lpparam）。
                        // standard(API 102) flavor 不含 xp51 legacy 入口，用反射探测，
                        // 仅在 legacy flavor 存在该类时转换真实 lpparam，standard 直接降级为 null。
                        val lpparam = runCatching {
                            val entry = Class.forName("com.Johnny.wcx.loader.entry.xp51.Xp51HookEntry")
                            val legacy = entry.getMethod("getLoadPackageParam").invoke(null) ?: return@runCatching null
                            fun legacyField(name: String): Any? =
                                runCatching { legacy.javaClass.getField(name).get(legacy) }.getOrNull()
                            com.Johnny.wcx.loader.compat.XC_LoadPackage.LoadPackageParam().apply {
                                packageName = legacyField("packageName") as? String ?: ""
                                processName = legacyField("processName") as? String ?: ""
                                classLoader = legacyField("classLoader") as? ClassLoader
                                appInfo = legacyField("appInfo") as? android.content.pm.ApplicationInfo
                                isFirstApplication = (legacyField("isFirstApplication") as? Boolean) == true
                            }
                        }.getOrNull()
                        // DexFinder / DexBridgeHolder 走官方空闲回收托管（30 秒空闲释放 native 资源）
                        DexKitCacheBridge.idleTimeoutMillis = 30_000L
                        val queryBridge = DexKitQueryBridge("wcx-boot:" + apkPath.hashCode(), apkPath)
                        val finder = DexFinder(queryBridge, hostClassLoader, hostContext)
                        val bridgeHolder = DexBridgeHolder(queryBridge, finder, hostClassLoader, apkPath)
                        // FeatureContext 仍保留标准桥，供各 Feature 安装期一次性查询
                        val dexKit = DexKitBridge.create(apkPath)
                        val context = FeatureContext(
                            hostContext,
                            moduleContext,
                            hostClassLoader,
                            lpparam,
                            dexKit,
                            finder,
                            EventBus.get(),
                            configStore,
                            bridgeHolder,
                            UIRegistry.get()
                        )
                        runtimeContext = context

                        // 4. 只装脚本最小集：先 onInit（注册设置 provider），再 install。
                        // 群成员变动提醒 = Hchat 的「进退群监控」（上游 groupleave 包完整实现：
                        // 退群/进群检测 + 用自己账号发文本/卡片/媒体 + 监听群名单 + 延迟 + @群成员）。
                        // 它自己的开关在设置页里（GroupLeaveMonitorSettings.KEY_ENABLE，默认关），
                        // 这里只负责把 Feature 装上，不改变默认行为。
                        // GroupRenameMonitorFeature = 群名称变更监控（同上，默认关）。
                        // 上游 MiuiX 液态玻璃增强（默认全关，与 WCX 自研悬浮顶栏/底栏二选一）
                        val glassFeatures = buildList {
                            if (WePrefs.getBoolOrDef("glass_top_bar_enable", false)) add(FloatingChatTopBarFeature())
                            if (WePrefs.getBoolOrDef("glass_bottom_bar_enable", false)) add(FloatingChatFooterFeature())
                            if (WePrefs.getBoolOrDef("glass_quick_toolbar_enable", false)) add(QuickToolbarFeature())
                        }
                        val giftFeature = if (WePrefs.getBoolOrDef("auto_gift_enable", false))
                            listOf(AutoGiftFeature()) else emptyList()
                        val features = listOf(
                            WechatApiFeature(),
                            ScriptPluginFeature(),
                            GroupLeaveMonitorFeature(),
                            GroupRenameMonitorFeature(),
                            // 自动抢红包（模板引擎）：设置页即 h/Hchat 的 RedPacketMiuixPage
                            //（多模板/按群绑定/关键词/避让时段/通知/祝福/自动回复），
                            // 引擎开关由模板页「自动抢红包」控制（hb_auto_enable，默认关）。
                            AutoRedPacketFeature(),
                            // 微信 8.0.80/8.0.81：恢复旧版聊天输入框、表情收藏上限 5000（开关在设置页，默认关）
                            LegacyChatInputFeature(),
                            EmojiCollectionLimitFeature(),
                            // 抖音/小红书链接解析（总开关默认关，设置入口在「实验室功能」）
                            LinkParseFeature(),
                            // 僵尸粉检测（Hchat 整套页面与引擎；总开关在僵尸粉检测设置页，默认关）
                            ZombieCheckFeature(),
                        )
                        val allFeatures = features + glassFeatures + giftFeature
                        val initialized = ArrayList<Feature>(allFeatures.size)
                        for (feature in allFeatures) {
                            try {
                                feature.onInit(context)
                                initialized.add(feature)
                            } catch (t: Throwable) {
                                WeLogger.e(TAG, "onInit 失败: ${feature.featureId()}", t)
                            }
                        }
                        for (feature in initialized) {
                            try {
                                val enabled = runCatching { feature.isEnabled(context) }.getOrDefault(true)
                                if (!enabled) {
                                    WeLogger.i(TAG, "feature 未启用，跳过: ${feature.featureId()}")
                                    continue
                                }
                                feature.install(context)
                                if (feature is BaseFeature) {
                                    val labKey = when (feature) {
                                        is FloatingChatTopBarFeature -> "glass_top_bar_enable"
                                        is FloatingChatFooterFeature -> "glass_bottom_bar_enable"
                                        is QuickToolbarFeature -> "glass_quick_toolbar_enable"
                                        is AutoGiftFeature -> "auto_gift_enable"
                                        else -> null
                                    }
                                    if (labKey != null) labFeatures[labKey] = feature
                                }
                                WeLogger.i(TAG, "feature 已安装: ${feature.featureId()}")
                            } catch (t: Throwable) {
                                WeLogger.e(TAG, "install 失败: ${feature.featureId()}", t)
                            }
                        }

                        // 5. 放行 BRIDGE 阶段的延迟任务（微信 API resolveAll / 数据库解析）。
                        DexInstallScheduler.markDexBridgeReady()
                        bootstrapped = true
                        WeLogger.i(TAG, "Hchat 脚本子系统引导完成")
                    } catch (t: Throwable) {
                        WeLogger.e(TAG, "DexKit 阶段引导失败: ${t.message}", t)
                    }
                }
            } catch (t: Throwable) {
                WeLogger.e(TAG, "引导失败: ${t.message}", t)
            }
        }, "WCX-HchatInit").apply { isDaemon = true }.start()
    }
}
