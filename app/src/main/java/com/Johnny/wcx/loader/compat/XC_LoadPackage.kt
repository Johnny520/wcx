package com.Johnny.wcx.loader.compat

import android.content.pm.ApplicationInfo

/** legacy callbacks.XC_LoadPackage.LoadPackageParam 兼容容器。 */
class XC_LoadPackage {
    class LoadPackageParam {
        @JvmField var packageName: String = ""
        @JvmField var processName: String = ""
        @JvmField var classLoader: ClassLoader? = null
        @JvmField var appInfo: ApplicationInfo? = null
        @JvmField var isFirstApplication: Boolean = false
    }
}

/** legacy callbacks.XCallback 常量兼容。 */
object XCallback {
    const val PRIORITY_LOWEST = XC_MethodHook.PRIORITY_LOWEST
    const val PRIORITY_HIGHEST = XC_MethodHook.PRIORITY_HIGHEST
    const val PRIORITY_DEFAULT = XC_MethodHook.PRIORITY_DEFAULT
}
