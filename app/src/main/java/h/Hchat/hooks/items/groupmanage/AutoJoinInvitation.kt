package h.Hchat.hooks.items.groupmanage

import android.util.Xml
import h.Hchat.hooks.api.model.WeChatMessage
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder

internal class AutoJoinInvitation private constructor(val url: String, val ticket: String) {
    fun resolvedUrlProblem(value: String): String? {
        if (!value.startsWith(HTTPS_ENDPOINT) && !value.startsWith(SZ_CONFIRM_ENDPOINT)) {
            return "确认地址的协议、域名或路径不匹配"
        }
        val resolvedTicket = readTicket(value, allowExtraParameters = true) ?: return "确认地址或票据格式无效"
        return if (resolvedTicket == ticket) null else "确认地址的票据与原邀请不一致"
    }

    companion object {
        private const val INVITE_PATH = "/cgi-bin/mmsupport-bin/addchatroombyinvite"
        private const val ENDPOINT = "support.weixin.qq.com$INVITE_PATH"
        private const val SZ_CONFIRM_ENDPOINT = "https://szsupport.weixin.qq.com$INVITE_PATH?"
        private const val HTTPS_ENDPOINT = "https://$ENDPOINT?"
        private const val HTTP_ENDPOINT = "http://$ENDPOINT?"
        private const val MAX_AGE_MS = 300_000L
        private const val FUTURE_TOLERANCE_MS = 30_000L
        private val cardFields = setOf("title", "type", "action", "url")
        private val inviteTitles = setOf("邀请你加入群聊", "Group Chat Invitation")
        private val validTicket = Regex("[A-Za-z0-9_+/-]{8,4096}={0,2}")
        private val parameterName = Regex("[A-Za-z0-9_.-]+")

        fun mayContainInvite(content: String): Boolean =
            content.length <= 65_536 && ENDPOINT in content

        fun parse(
            message: WeChatMessage,
            enabledSince: Long,
            now: Long,
            fromLiveAddMsg: Boolean = false
        ): AutoJoinInvitation? {
            if (!message.isIncoming() || !message.isPrivateChat() || !message.isApp()) return null
            if (message.msgSvrId <= 0L || message.selfWxId.isBlank() || message.talker == message.selfWxId) return null
            // AddMsg 创建时间以秒计，仅允许同一秒的瞬时事件进入数据库核验。
            val earliest = if (fromLiveAddMsg) enabledSince / 1000 * 1000 else enabledSince
            if (enabledSince <= 0L || enabledSince > now || message.createTime < earliest ||
                message.createTime !in (now - MAX_AGE_MS)..(now + FUTURE_TOLERANCE_MS)
            ) return null
            val content = message.content
            if (!mayContainInvite(content) || content.contains("<!DOCTYPE", true)) return null
            val url = try {
                readCard(content) ?: return null
            } catch (_: Exception) {
                // 畸形 XML 的解析异常可能携带邀请链接。
                return null
            }
            if (!url.startsWith(HTTPS_ENDPOINT) && !url.startsWith(HTTP_ENDPOINT)) return null
            return AutoJoinInvitation(url, readTicket(url, allowExtraParameters = false) ?: return null)
        }

        // 只读取唯一的 msg/appmsg 下的直属字段，并读完文档，避免后续出现重复卡片或字段。
        private fun readCard(content: String): String? {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(content))
            if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != "msg") return null
            if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != "appmsg") return null
            if (parser.getNamespaceCount(2) != 0) return null
            val attributes = mutableSetOf<String>()
            for (i in 0 until parser.attributeCount) {
                val name = parser.getAttributeName(i)
                if (!attributes.add(name) || name == "appid" && parser.getAttributeValue(i).isNotEmpty()) return null
            }
            val fields = mutableMapOf<String, String>()
            var inCard = true
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.END_TAG && parser.depth == 2) inCard = false
                if (parser.eventType == XmlPullParser.TEXT && parser.depth < 2 && !parser.isWhitespace) return null
                if (parser.eventType != XmlPullParser.START_TAG) continue
                val name = parser.name
                if (parser.depth !in 2..32 || name == "appmsg" || name == "msg" ||
                    name == "refermsg" || name == "recorditem"
                ) return null
                if (inCard && parser.depth == 3 && name in cardFields) {
                    if (name in fields || parser.getNamespaceCount(3) != 0) return null
                    fields[name] = parser.nextText()
                }
            }
            if (parser.depth != 0 || fields["type"] != "5" || fields["title"] !in inviteTitles) return null
            if ("action" in fields && fields["action"] != "view") return null
            return fields["url"]
        }

        // 微信解析可返回深圳支持域名。确认仍要求 HTTPS、相同路径和原邀请的 ticket。
        private fun readTicket(value: String, allowExtraParameters: Boolean): String? {
            if (value.length > 16_384 || '#' in value || ';' in value) return null
            val query = try {
                URI(value).rawQuery ?: return null
            } catch (_: java.net.URISyntaxException) {
                return null
            }
            if (!allowExtraParameters && '&' in query) return null
            var ticket: String? = null
            for (part in query.splitToSequence('&')) {
                val name = part.substringBefore('=')
                if (!parameterName.matches(name)) return null
                if (!name.equals("ticket", ignoreCase = true)) continue
                if (name != "ticket" || ticket != null) return null
                val raw = part.substringAfter('=', "")
                val decoded = URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
                if (!validTicket.matches(decoded)) return null
                ticket = decoded
            }
            return ticket
        }
    }
}
