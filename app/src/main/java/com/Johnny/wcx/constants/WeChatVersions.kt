package com.Johnny.wcx.constants

object WeChatVersions {
    // —— 实际适配范围（与 README「适配版本」/ docs/getting-started.md 保持同步）——
    /** 推荐使用：功能完整适配并经过测试 */
    const val ADAPTED_RECOMMENDED_RANGE = "8.0.77 ~ 8.0.81"
    /** 维护中：基本可用，如有问题欢迎反馈 */
    const val ADAPTED_MAINTENANCE_RANGE = "8.0.69 ~ 8.0.76"
    /** 最低支持版本，低于该版本不推荐使用 */
    const val ADAPTED_MIN_VERSION = "8.0.69"

    // Read from the official 微信 APK manifest (package com.tencent.mm).
    // 下面是版本识别常量（含仅用于版本判断的历史版本号），不代表均已适配。
    // 8.0.81 = 3240 / 8.0.80 = 3220（官网 arm64 安装包实测）。
    const val MM_8_0_81 = 3240
    const val MM_8_0_80 = 3220
    const val MM_8_0_79 = 3200
    const val MM_8_0_76 = 3180
    const val MM_8_0_72 = 3100
    const val MM_8_0_71 = 3080
    const val MM_8_0_70 = 3060
    const val MM_8_0_69 = 3040
    const val MM_8_0_67 = 3000
    const val MM_8_0_66 = 2980
    const val MM_8_0_66_PLAY = 2963
    const val MM_8_0_65 = 2960
    const val MM_8_0_64 = 2940
    const val MM_8_0_63 = 2920
    const val MM_8_0_62 = 2900
    const val MM_8_0_61 = 2880
    const val MM_8_0_60 = 2860
    const val MM_8_0_58 = 2840
    const val MM_8_0_57 = 2820
    const val MM_8_0_56 = 2800
    const val MM_8_0_49 = 2600
    const val MM_8_0_48_PLAY = 2583
    const val MM_8_0_43 = 2480
}
