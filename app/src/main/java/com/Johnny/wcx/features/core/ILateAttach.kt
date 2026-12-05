package com.Johnny.wcx.features.core

/**
 * 功能装载完成后的「补挂」回调（在主线程调用）。
 *
 * v349 起功能装载被挪到后台线程 —— 之前主线程同步注册几百个 hook 实测卡 13s+，
 * 直接触发启动 ANR。代价是冷启动时微信的界面可能先于 hook 建好：
 * 「对已存在的 View 应用样式 / 注入子 View」类功能会错过创建时机，表现为
 * 「刚启动时是默认样子，杀掉微信重开或等下一次布局才恢复」。
 *
 * 实现本接口的功能会在装载完成后收到一次回调，可对当前已存在的宿主 UI 补一次应用。
 */
interface ILateAttach {
    /** 在主线程调用；只对已成功 startup 的功能调用。实现需自行 runCatching。 */
    fun onLoaderReady()
}
