package h.Hchat.hooks.items.linkparse

import h.Hchat.hooks.core.BaseFeature
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.ui.SimpleFeatureSettingsProvider

class LinkParseFeature : BaseFeature() {
    private var runtime: LinkParseRuntime? = null
    override fun featureId() = ID
    override fun name() = "链接解析"
    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(LinkParseSettingsProvider())
    }
    override fun onFeatureInstall(context: FeatureContext) {
        runtime = LinkParseRuntime(context).also { it.install { subscription -> trackSubscription(subscription) } }
        activeRuntime = runtime
    }
    override fun onFeatureDestroy(context: FeatureContext) {
        runtime?.destroy()
        runtime = null
        activeRuntime = null
    }
    companion object {
        const val ID = "link_parse"
        @Volatile private var activeRuntime: LinkParseRuntime? = null

        /** 供长按预览页「发送」复用，避免另起一条不兼容的发送链路。 */
        fun sendVideo(talker: String, path: String): Boolean =
            activeRuntime?.sendVideoNow(talker, path) ?: false
    }
}

private class LinkParseSettingsProvider : SimpleFeatureSettingsProvider(
    LinkParseFeature.ID, "链接解析", "识别抖音、小红书公开作品链接", FeatureSettingsProvider.CATEGORY_PRACTICAL
)
