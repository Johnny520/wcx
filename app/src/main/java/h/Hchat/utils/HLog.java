package h.Hchat.utils;

import com.Johnny.wcx.utils.WeLogger;

import com.Johnny.wcx.loader.compat.XposedBridge;

/**
 * Hchat 侧日志。
 *
 * 双写：XposedBridge.log（LSPosed 日志，调试用）+ WeLogger（WCX 日志 Tab，用户可直接导出）。
 * 以前 Hchat 侧的失败（脚本插件加载、DexFinder 解析……）只进 LSPosed 日志，
 * 用户只看 WCX 日志 Tab 时完全看不到，排查要两个地方对——现在一处看全。
 */
public final class HLog {
    private static final String TAG = "Hchat";

    private HLog() {
    }

    public static void e(String message) {
        WeLogger.INSTANCE.e(TAG, message);
        XposedBridge.log(new RuntimeException(message));
    }

    public static void e(String message, Throwable throwable) {
        if (throwable == null) {
            e(message);
            return;
        }
        WeLogger.INSTANCE.e(TAG, message, throwable);
        XposedBridge.log(new RuntimeException(message, throwable));
    }
}
