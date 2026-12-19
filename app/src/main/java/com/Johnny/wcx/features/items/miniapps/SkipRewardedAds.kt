package com.Johnny.wcx.features.items.miniapps

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.TargetProcesses
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.reflection.ClassLoaders
import org.json.JSONObject
import java.lang.reflect.Field

/**
 * 跳过小程序激励广告（移植自 BiliAdSkip 的微信小程序广告处理，适配微信 8.0.81 / 小游戏）。
 *
 * 覆盖四类广告：
 * 1. 普通激励视频：拦截 JS 桥事件 mbAd_MbRewardAd_OnClose / mbAd_MbRewardAd_UpdateVideoState，
 *    把 isEnded / isRewarded / videoState.isRewarded 强制为 true，小程序照常发奖；
 * 2. 试玩（playable）广告：拦截广告 SDK 脚本文本注入点，在 PLAYABLE_FIRST_FRAME_READY 分支后
 *    插入一段代码，延时后走 SDK 自己的完整关闭/发奖链路（置 isRewarded → emit close({isEnded:true})
 *    → 小程序发奖 → q.destroy() 通知 MB 运行时关闭广告页）；
 * 3. 直玩广告：把 AppBrandInitConfigWC 的 referrer（字段 F）里 directGameInfo.fromInfo.rewardedTime
 *    改成 1，并拦截 worker 配置消息 / patch WAGameDirectGameWorker.js 的倒计时；
 * 4. 视频号直播广告：拦截 openChannelsLive 回调（private_openChannelsLive）并把 rewardedDuration
 *    改成 999999，patch 脚本里的 openChannelsLive 包装直接回调成功。
 *
 * 注入链路（8.0.81 实测）：loadLibFiles 读基础库时，PkgReader/AssetReader 的 FD 直读会让文本补丁
 * 失效，所以先把广告 SDK 文件的 FD 读取置空，强制回退到文本读取；再在脚本注入点
 * （8.0.81 = ps1.b3.h，老版本 = e3.h）拿到即将执行的脚本文本并打补丁。
 * 补丁内部符号全部按「不混淆字符串 + 结构正则」运行时提取，不写死混淆变量名。
 */
@Feature(
    name = "跳过激励广告",
    categories = ["小程序"],
    description = "跳过小程序激励/试玩/直玩/直播广告: 广告展示后立即视为看完并发放奖励"
)
object SkipRewardedAds : SwitchFeature(), IResolveDex {

    private const val TAG = "SkipRewardedAds"
    private const val SKIP_DELAY_MS = 200

    /** 广告 SDK 文件 (commlib SDK 子包 / 资源目录), 命中才处理。 */
    private val SDK_CANDIDATES = listOf(
        "WAAppAd.js",
        "WAGameAd.js",
        "WASplashAdFloatWindow.js",
        "WASplashadWorker.js",
        "WAGameDirectGameWorker.js",
        "WAPCAdapterAppIndex.js",
        "WAPCAdapterGameIndex.js",
        "WAGame.js",
        "app-ad.js",
        "app-ad",
        "WAAd.js",
        "WASdkAd.js",
    )

    /** 混淆标识符 (webpack 局部变量/函数名, 可能含 $)。 */
    private const val ID = "[A-Za-z_$][A-Za-z0-9_$]*"

    private val LIVE_REWARDED_DURATION_RE = Regex("""("rewardedDuration"\s*:\s*)\d+""")
    private val REWARDED_TIME_RE = Regex("""("rewardedTime"\s*:)\s*-?\d+""")

    // 真正的 SDK 注入点: 广告脚本文本在这里被编译/求值。
    // 8.0.81 实测: ps1.b3.h(9 参, args[6] = 脚本文本, args[2] = 路径);
    // 老版本该类在 com.tencent.mm.plugin.appbrand.utils (e3.h)。两版都有这两个字符串, 不限制包名。
    private val methodInjectLibScript by dexMethod(allowFailure = true) {
        matcher {
            usingEqStrings("MicroMsg.JsValidationInjector", "hy: injecting file %s")
        }
    }

    // 远程 commlib reader: 返回 AssetFileDescriptor 给 V8 直读, 文本补丁无效。
    // 置 null 后 loadLibFiles 回退到字符串读取路径。8.0.81 方法名 t(String)。
    private val methodPkgReaderH0 by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.plugin.appbrand.appcache")
        matcher {
            paramTypes("java.lang.String")
            returnType("android.content.res.AssetFileDescriptor")
            declaredClass {
                usingEqStrings("PkgReader[%d] [%s]")
            }
        }
    }

    // 本地 assets reader 同样处理 (老版本基础库)。
    private val methodAssetReaderH0 by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.plugin.appbrand.appcache")
        matcher {
            paramTypes("java.lang.String")
            returnType("android.content.res.AssetFileDescriptor")
            declaredClass {
                usingEqStrings("AssetReader[%d][%s]")
            }
        }
    }

    override val shouldLoadInCurrentProcess
        get() = TargetProcesses.isInMain || TargetProcesses.currentType == TargetProcesses.PROC_APPBRAND

    override fun onEnable() {
        val inAppBrand = TargetProcesses.currentType == TargetProcesses.PROC_APPBRAND
        WeLogger.i(TAG, "开始安装小程序激励广告 hook (appbrand=$inAppBrand)")

        runCatching { hookBridge() }.onFailure { WeLogger.e(TAG, "hook bridge 失败", it) }
        runCatching { hookDirectAdConfig() }.onFailure { WeLogger.e(TAG, "hook direct ad config 失败", it) }
        runCatching { hookWorkerMessages() }.onFailure { WeLogger.e(TAG, "hook worker messages 失败", it) }
        runCatching { hookSdkInjector() }.onFailure { WeLogger.e(TAG, "hook sdk injector 失败", it) }
        runCatching { hookNewScriptLoaders() }.onFailure { WeLogger.e(TAG, "hook new script loaders 失败", it) }
    }

    // ---------------- 桥事件：普通激励视频发奖 / 直播广告回调 ----------------

    private fun hookBridge() {
        val bridge = hostClass("com.tencent.mm.appbrand.commonjni.AppBrandJsBridgeBinding")
        if (bridge == null) {
            WeLogger.w(TAG, "AppBrandJsBridgeBinding 类不存在，跳过 bridge hook")
            return
        }

        var subHooked = 0
        bridge.declaredMethods.filter { it.name == "subscribeHandler" }.forEach { m ->
            runCatching {
                m.hookBefore {
                    val type = args.getOrNull(0) as? String ?: return@hookBefore
                    val raw = args.getOrNull(1) as? String ?: return@hookBefore
                    when {
                        type == "mbAd_MbRewardAd_OnClose" -> {
                            // 视频激励广告关闭：强制 isEnded/isRewarded=true，没看完也发奖
                            args[1] = forceJsonReward(raw, "data")
                            WeLogger.i(TAG, "videoad OnClose forced isEnded=true")
                        }
                        type == "mbAd_MbRewardAd_UpdateVideoState" -> {
                            // 视频状态更新：强制 videoState.isRewarded/isEnded=true（兜底路径）
                            args[1] = forceVideoReward(raw)
                            WeLogger.i(TAG, "videoad UpdateVideoState forced isRewarded=true")
                        }
                        type.startsWith("mbAd_") -> WeLogger.d(TAG, "bridge event $type")
                    }
                }
                subHooked++
            }.onFailure { WeLogger.w(TAG, "hook subscribeHandler 失败: ${it.message}") }
        }
        WeLogger.i(TAG, "subscribeHandler hooks=$subHooked")

        // 视频号直播广告走 JS API 回调：把 rewardedDuration 改成 999999 直接满足奖励条件
        var cbHooked = 0
        bridge.declaredMethods.filter { it.name == "invokeCallbackHandler" }.forEach { m ->
            runCatching {
                m.hookBefore {
                    val a = args ?: return@hookBefore
                    for (i in a.indices) {
                        val s = a[i] as? String ?: continue
                        if (!s.contains("private_openChannelsLive")) continue
                        if (s.contains("rewardedDuration")) {
                            val patched = LIVE_REWARDED_DURATION_RE.replace(s) {
                                it.groupValues[1] + "999999"
                            }
                            if (patched != s) {
                                a[i] = patched
                                WeLogger.i(TAG, "live callback rewardedDuration forced=999999")
                            }
                        }
                    }
                }
                cbHooked++
            }.onFailure { WeLogger.w(TAG, "hook invokeCallbackHandler 失败: ${it.message}") }
        }
        WeLogger.i(TAG, "invokeCallbackHandler hooks=$cbHooked")
    }

    /** 把 JSON 里 field 字段（缺省顶层）的 isEnded / isRewarded 强制 true。 */
    private fun forceJsonReward(raw: String, field: String): String {
        return runCatching {
            val j = JSONObject(raw)
            val target = j.optJSONObject(field) ?: j
            target.put("isEnded", true)
            target.put("isRewarded", true)
            j.toString()
        }.getOrDefault(raw)
    }

    /** UpdateVideoState: 把 videoState.isRewarded / isEnded 强制 true。 */
    private fun forceVideoReward(raw: String): String {
        return runCatching {
            val j = JSONObject(raw)
            val vs = j.optJSONObject("videoState") ?: j
            vs.put("isRewarded", true)
            vs.put("isEnded", true)
            j.toString()
        }.getOrDefault(raw)
    }

    // ---------------- 直玩广告：配置 / worker 消息 ----------------

    private fun hookDirectAdConfig() {
        val cfg = hostClass("com.tencent.mm.plugin.appbrand.config.AppBrandInitConfigWC")
        if (cfg == null) {
            WeLogger.w(TAG, "AppBrandInitConfigWC 类不存在，跳过直玩配置 hook")
            return
        }
        var hooked = 0
        cfg.declaredConstructors.forEach { ctor ->
            runCatching {
                ctor.hookAfter {
                    runCatching {
                        val obj = thisObject ?: return@runCatching
                        // 8.0.81: referrer 对象在字段 F
                        val ref = findFieldInHierarchy(obj.javaClass, "F")?.get(obj) ?: return@runCatching
                        mutateDirectReferrer(ref)
                    }.onFailure { WeLogger.w(TAG, "direct config read fail: ${it.message}") }
                }
                hooked++
            }.onFailure { WeLogger.w(TAG, "hook AppBrandInitConfigWC 构造器失败: ${it.message}") }
        }
        WeLogger.i(TAG, "direct config hooks=$hooked")
    }

    private fun mutateDirectReferrer(ref: Any) {
        for (fieldName in arrayOf("g", "f")) {
            runCatching {
                val f = findFieldInHierarchy(ref.javaClass, fieldName) ?: return@runCatching
                val v = f.get(ref) as? String ?: return@runCatching
                if (!v.contains("directGameInfo")) return@runCatching
                val root = JSONObject(v)
                val dgi = root.optJSONObject("directGameInfo") ?: return@runCatching
                val fi = dgi.optJSONObject("fromInfo") ?: return@runCatching
                val old = fi.optInt("rewardedTime", -1)
                fi.put("rewardedTime", 1)
                f.set(ref, root.toString())
                WeLogger.i(TAG, "direct config rewardedTime $old->1 field=$fieldName")
            }.onFailure { WeLogger.w(TAG, "direct config parse fail field=$fieldName: ${it.message}") }
        }
    }

    private fun hookWorkerMessages() {
        val worker = hostClass("com.tencent.mm.plugin.appbrand.wa")
        if (worker == null) {
            WeLogger.w(TAG, "com.tencent.mm.plugin.appbrand.wa 不存在，跳过 worker 消息 hook")
            return
        }
        var hooked = 0
        worker.declaredMethods.filter { it.name == "postMsgToWorker" }.forEach { m ->
            runCatching {
                m.hookBefore {
                    val a = args ?: return@hookBefore
                    for (i in a.indices) {
                        val s = a[i] as? String ?: continue
                        if (!s.contains("directGameInfo")) continue
                        val patched = REWARDED_TIME_RE.replace(s) { it.groupValues[1] + "1" }
                        if (patched != s) {
                            a[i] = patched
                            WeLogger.i(TAG, "worker direct cfg rewardedTime->1 args=${a.size}")
                        }
                    }
                }
                hooked++
            }.onFailure { WeLogger.w(TAG, "hook postMsgToWorker 失败: ${it.message}") }
        }
        WeLogger.i(TAG, "worker message hooks=$hooked")
    }

    // ---------------- 广告 SDK 文本注入点 + FD 读取拦截 ----------------

    private fun hookSdkInjector() {
        if (methodInjectLibScript.isPlaceholder) {
            WeLogger.w(TAG, "SDK 注入点锚点未命中，跳过 injector hook")
        } else {
            runCatching {
                methodInjectLibScript.hookBefore {
                    val path = args.getOrNull(2) as? String ?: return@hookBefore
                    if (!isSdkCandidate(path)) return@hookBefore
                    val script = args.getOrNull(6) as? String ?: return@hookBefore
                    val patched = patchAdSdk(path, script)
                    if (patched != script) {
                        args[6] = patched
                        WeLogger.i(
                            TAG,
                            "inject SDK path=$path size=${script.length} delta=${patched.length - script.length}"
                        )
                    }
                }
            }.onFailure { WeLogger.e(TAG, "hook injector 失败", it) }
        }

        // FD 直读置空，强制走文本注入路径
        listOf("PkgReader" to methodPkgReaderH0, "AssetReader" to methodAssetReaderH0).forEach { (label, d) ->
            if (d.isPlaceholder) {
                WeLogger.w(TAG, "$label FD reader 锚点未命中，跳过")
                return@forEach
            }
            runCatching {
                d.hookBefore {
                    val path = args.getOrNull(0) as? String ?: return@hookBefore
                    if (isSdkCandidate(path)) {
                        result = null
                        WeLogger.i(TAG, "fd bypass -> text path: $path")
                    }
                }
            }.onFailure { WeLogger.e(TAG, "hook $label FD reader 失败", it) }
        }
    }

    /**
     * 新版基础库可能不再经过 SDK 注入点，而是直接从 assets / AbsReader 读文本：
     * - os1.f.f(String) 读 wxa_library/NativeGlobal-WAGame.js
     * - AbsReader.n(String) 读基础库文本
     * 返回 String 的方法挂 after 补一次补丁；je.a.h0() 仅记录 WAGameAppServiceWC init。
     */
    private fun hookNewScriptLoaders() {
        installTextLoader("os1.f", "f")
        installTextLoader("com.tencent.mm.plugin.appbrand.appcache.AbsReader", "n")
        runCatching {
            val cls = hostClass("je.a") ?: return@runCatching
            var n = 0
            cls.declaredMethods
                .filter { it.name == "h0" && it.parameterCount == 0 }
                .forEach { m ->
                    runCatching {
                        m.hookBefore { WeLogger.i(TAG, "WAGameAppServiceWC.init observed") }
                        n++
                    }
                }
            WeLogger.i(TAG, "je.a.h0 hooks=$n")
        }.onFailure { WeLogger.w(TAG, "hook je.a.h0 失败: ${it.message}") }
    }

    private fun installTextLoader(className: String, methodName: String) {
        val cls = hostClass(className) ?: return
        var hooked = 0
        cls.declaredMethods
            .filter { m ->
                m.name == methodName && m.parameterCount == 1 &&
                    m.parameterTypes[0] == String::class.java &&
                    m.returnType == String::class.java
            }
            .forEach { m ->
                runCatching {
                    m.hookAfter {
                        val path = args.getOrNull(0) as? String ?: return@hookAfter
                        if (!isSdkCandidate(path)) return@hookAfter
                        val content = result as? String ?: return@hookAfter
                        val patched = patchAdSdk(path, content)
                        if (patched != content) result = patched
                    }
                    hooked++
                }.onFailure { WeLogger.w(TAG, "hook $className.$methodName 失败: ${it.message}") }
            }
        if (hooked > 0) WeLogger.i(TAG, "text loader hooked: $className.$methodName x$hooked")
    }

    // ---------------- JS SDK 文本补丁 ----------------

    private fun isSdkCandidate(path: String): Boolean {
        val name = path.substringAfterLast('/')
        if (name in SDK_CANDIDATES) return true
        // 只兜底微信官方 WA 开头的广告脚本，避免 lazy_load.js / download.js 等普通脚本被反复扫描
        if (!name.startsWith("WA") || !name.endsWith(".js")) return false
        return name.lowercase().contains("ad")
    }

    private fun patchAdSdk(path: String, original: String): String {
        return try {
            var content = patchDirectAd(path, original)
            content = patchLiveAd(path, content)

            val m = Regex("""($ID)="PLAYABLE_FIRST_FRAME_READY"""").find(content)
            if (m == null) {
                WeLogger.d(TAG, "patch skipped (no PLAYABLE_FIRST_FRAME_READY) path=$path")
                return content
            }
            val ox = m.groupValues[1]

            val reward = findRewardSetter(content)
            if (reward == null) {
                WeLogger.w(TAG, "patch skipped (no reward setter) path=$path")
                return content
            }
            val close = findCloseFlow(content)
            if (close == null) {
                WeLogger.w(TAG, "patch skipped (no close flow) path=$path")
                return content
            }
            if (!hasMbChannel(content)) {
                WeLogger.w(TAG, "patch skipped (no mb channel) path=$path")
                return content
            }

            val skip = buildSkip(reward, close)
            val needles = listOf(
                "emitter.emit($ox);break;",
                "emitter.emit(\"$ox\");break;",
            )
            val needle = needles.firstOrNull { content.contains(it) }
            if (needle == null) {
                WeLogger.w(TAG, "patch skipped (no injection point) ox=$ox path=$path")
                return content
            }
            val patched = content.replace(
                needle,
                needle.substring(0, needle.length - 7) + "," + skip + ";break;"
            )
            WeLogger.i(
                TAG,
                "sdk patched path=$path ox=$ox reward=$reward close=$close delta=${patched.length - content.length}"
            )
            patched
        } catch (t: Throwable) {
            WeLogger.e(TAG, "patch err: ${t.message}", t)
            original
        }
    }

    /** 直玩广告补丁：独立于 PLAYABLE_FIRST_FRAME_READY 逻辑，适用于 WAGameDirectGameWorker.js 等脚本。 */
    private fun patchDirectAd(path: String, content: String): String {
        var patched = content
        val directCountdown =
            "if(s<a){var l=Math.ceil((a-s)/5);t.emitter.emit(Q,l),xa.call(this,l)}else"
        if (patched.contains(directCountdown)) {
            patched = patched.replace(
                directCountdown,
                "if(0&&s<a){var l=Math.ceil((a-s)/5);t.emitter.emit(Q,l),xa.call(this,l)}else"
            )
            WeLogger.i(TAG, "direct countdown patched path=$path")
        }
        val directExpose =
            "case\"DirectAdViewExpose\":n.adReady=!0,n.adReadyTimer&&(clearTimeout(n.adReadyTimer),n.adReadyTimer=null)," +
                "(0,u.updateDirectAdStatus)({status:r.DirectStatus.InMask,isInMask:!0});break;"
        if (patched.contains(directExpose)) {
            patched = patched.replace(
                directExpose,
                directExpose.substring(0, directExpose.length - 7) + ";this._settleReward();break;"
            )
            WeLogger.i(TAG, "direct host expose-settle patched path=$path")
        }
        // DirectGame worker 的倒计时来自 appLaunchInfo.referrerInfo.privateExtraData.directGameInfo.fromInfo.rewardedTime
        val wgCfg = "r.onReady((()=>{u.postMsgToWorker(m,{__cmd__:\"updateWxConfigInfo\""
        if (patched.contains(wgCfg)) {
            val inject =
                "try{var _wt=r?.appLaunchInfo?.referrerInfo?.privateExtraData?.directGameInfo?.fromInfo;" +
                    "if(_wt)_wt.rewardedTime=1;}catch(_e){}"
            patched = patched.replace(wgCfg, "r.onReady((()=>{" + inject + "u.postMsgToWorker(m,{__cmd__:\"updateWxConfigInfo\"")
            WeLogger.i(TAG, "direct worker rewardedTime=1 patched path=$path")
        }
        return patched
    }

    /**
     * 视频号直播广告：WAGameAd/WAAppAd 的 openChannelsLive 包装。
     * 不打开直播间，直接回调成功并发奖；仅处理带 rewardTime 的广告调用。
     */
    private fun patchLiveAd(path: String, content: String): String {
        return try {
            if (content.contains("_liveFake")) return content
            val anchor = "rewardTime:h,productId:u,...g})=>{"
            val wg = anchor + "_s(\"private_openChannelsLive\",{feedId:"
            val wa = anchor + "By(\"private_openChannelsLive\",{feedId:"
            var patched = content
            if (patched.contains(wg)) {
                val repl = anchor + "if(h){var _liveFake={errMsg:\"private_openChannelsLive:ok\"," +
                    "rewardedDuration:999999,feedbackInfo:[],closeType:1};" +
                    "bs(_liveFake,\"private_openChannelsLive\",{success:e,fail:t,complete:a});return;}" +
                    "_s(\"private_openChannelsLive\",{feedId:"
                patched = patched.replace(wg, repl)
                WeLogger.i(TAG, "live ad bypass patched path=$path api=_s")
            } else if (patched.contains(wa)) {
                val repl = anchor + "if(h){var _liveFake={errMsg:\"private_openChannelsLive:ok\"," +
                    "rewardedDuration:999999,feedbackInfo:[],closeType:1};" +
                    "\$y(_liveFake,\"private_openChannelsLive\",{success:e,fail:t,complete:a});return;}" +
                    "By(\"private_openChannelsLive\",{feedId:"
                patched = patched.replace(wa, repl)
                WeLogger.i(TAG, "live ad bypass patched path=$path api=By")
            }
            patched
        } catch (t: Throwable) {
            WeLogger.e(TAG, "live ad patch err: ${t.message}", t)
            content
        }
    }

    private fun findRewardSetter(content: String): String? {
        val re = Regex("""($ID)=function\(e,t=!1\)\{var a=$ID\(this\)""")
        return re.findAll(content).firstOrNull { m ->
            val start = m.range.last + 1
            val frag = content.substring(start, minOf(start + 400, content.length))
            frag.contains("isRewarded=!0") && frag.contains("countDown")
        }?.groupValues?.get(1)
    }

    private fun findCloseFlow(content: String): String? {
        val re = Regex("""($ID)=async function\(e=0\)\{if\($ID\.call\(this\)\)throw""")
        return re.findAll(content).firstOrNull { m ->
            val start = m.range.last + 1
            val frag = content.substring(start, minOf(start + 6000, content.length))
            frag.contains("lastAdIsEnded")
        }?.groupValues?.get(1)
    }

    private fun hasMbChannel(content: String): Boolean {
        return Regex("""\.mb=new $ID\(""").containsMatchIn(content) && content.contains(".mbId")
    }

    private fun buildSkip(reward: String, close: String): String {
        val key = "__wxad_" + java.lang.Long.toHexString(System.nanoTime() xor (System.currentTimeMillis() shl 20))
        return "setTimeout((()=>{try{var w=globalThis;var g=w['" + key + "']=w['" + key + "']||{};" +
            "var q=t.mb;if(q&&q.mbId){var id=t.adProxy?.data?.traceid;" +
            "if(!id){id='x'+Date.now()+'_'+Math.random();}" +
            "if(!g[id]){g[id]=1;" +
            "t.isEnded=!0," +
            reward + ".call(this,0,!0),Promise.resolve(" + close + ".call(this)).catch(function(){})," +
            "Promise.resolve(q.destroy()).catch(function(){}).then(function(){try{if(t.mb===q)t.mb=null}catch(_){}})" +
            "}}}catch(_){}}),$SKIP_DELAY_MS)"
    }

    // ---------------- 反射辅助 ----------------

    private fun hostClass(name: String): Class<*>? =
        runCatching { Class.forName(name, false, ClassLoaders.HOST) }.getOrNull()

    private fun findFieldInHierarchy(cls: Class<*>, name: String): Field? {
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            val f = runCatching { c.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (f != null) return f
            c = c.superclass
        }
        return null
    }
}
