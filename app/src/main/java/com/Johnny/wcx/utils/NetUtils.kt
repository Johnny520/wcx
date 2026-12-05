package com.Johnny.wcx.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 网络状态工具。
 */
object NetUtils {

    /** 当前网络是否为 WiFi（含以太网）。取不到时按 false 处理，调用方自行决定降级。 */
    fun isWifi(): Boolean = runCatching {
        val ctx = HostInfo.application
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)
}
