package h.Hchat.hooks.items.conversationtabs

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
internal data class ConversationTabIconPreset(
    val key: String,
    val label: String,
    val outlined: ImageVector,
    val filled: ImageVector,
    val badgeDotColor: Color? = null
)

internal object ConversationTabIcons {
    const val KEY_ALL = "sf:all"
    const val KEY_UNREAD = "sf:unread"
    const val KEY_GROUP = "sf:group"
    const val KEY_PRIVATE = "sf:private"
    const val KEY_OFFICIAL = "sf:official"
    const val KEY_STAR = "sf:star"
    const val KEY_FOLDER = "sf:folder"
    const val KEY_HEART = "sf:heart"
    const val KEY_BRIEFCASE = "sf:briefcase"
    const val KEY_PIN = "sf:pin"
    const val KEY_BELL = "sf:bell"
    const val KEY_SPARKLES = "sf:sparkles"

    private val iosBadgeRed = Color(0xFFFF3B30)

    val presets: List<ConversationTabIconPreset> by lazy {
        listOf(
            ConversationTabIconPreset(KEY_ALL, "全部", buildAllOutlined(), buildAllFilled()),
            ConversationTabIconPreset(KEY_UNREAD, "未读", buildUnreadOutlined(), buildUnreadFilled(), iosBadgeRed),
            ConversationTabIconPreset(KEY_GROUP, "群聊", buildGroupOutlined(), buildGroupFilled()),
            ConversationTabIconPreset(KEY_PRIVATE, "私聊", buildPrivateOutlined(), buildPrivateFilled()),
            ConversationTabIconPreset(KEY_OFFICIAL, "公众号", buildOfficialOutlined(), buildOfficialFilled()),
            ConversationTabIconPreset(KEY_STAR, "星标", buildStarOutlined(), buildStarFilled()),
            ConversationTabIconPreset(KEY_FOLDER, "分组", buildFolderOutlined(), buildFolderFilled()),
            ConversationTabIconPreset(KEY_HEART, "关心", buildHeartOutlined(), buildHeartFilled()),
            ConversationTabIconPreset(KEY_BRIEFCASE, "工作", buildBriefcaseOutlined(), buildBriefcaseFilled()),
            ConversationTabIconPreset(KEY_PIN, "置顶", buildPinOutlined(), buildPinFilled()),
            ConversationTabIconPreset(KEY_BELL, "提醒", buildBellOutlined(), buildBellFilled()),
            ConversationTabIconPreset(KEY_SPARKLES, "精选", buildSparklesOutlined(), buildSparklesFilled())
        )
    }

    private val presetByKey: Map<String, ConversationTabIconPreset> by lazy {
        presets.associateBy { it.key }
    }

    fun defaultKeyFor(kind: ConversationTabKind): String = when (kind) {
        ConversationTabKind.ALL -> KEY_ALL
        ConversationTabKind.UNREAD -> KEY_UNREAD
        ConversationTabKind.GROUP -> KEY_GROUP
        ConversationTabKind.PRIVATE -> KEY_PRIVATE
        ConversationTabKind.OFFICIAL -> KEY_OFFICIAL
        ConversationTabKind.CUSTOM -> KEY_STAR
    }

    fun isBuiltInOrLegacyDefault(icon: String): Boolean {
        val trimmed = icon.trim()
        return trimmed.isEmpty() ||
            trimmed.startsWith("sf:") ||
            trimmed == "💬" || trimmed == "🔔" || trimmed == "👥" ||
            trimmed == "👤" || trimmed == "📰" || trimmed == "⭐"
    }

    fun resolvePreset(icon: String, kind: ConversationTabKind): ConversationTabIconPreset? {
        val trimmed = icon.trim()
        if (trimmed.isEmpty()) return presetByKey[defaultKeyFor(kind)]
        presetByKey[trimmed]?.let { return it }
        return when (trimmed) {
            "💬" -> presetByKey[KEY_ALL]
            "🔔" -> presetByKey[if (kind == ConversationTabKind.UNREAD) KEY_UNREAD else KEY_BELL]
            "👥" -> presetByKey[KEY_GROUP]
            "👤" -> presetByKey[KEY_PRIVATE]
            "📰" -> presetByKey[KEY_OFFICIAL]
            "⭐" -> presetByKey[KEY_STAR]
            else -> null
        }
    }

    private fun sfIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply(block).build()

    private fun ImageVector.Builder.sfStroke(
        width: Float = 1.75f,
        block: PathBuilder.() -> Unit
    ) {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block
        )
    }

    private fun ImageVector.Builder.sfFill(
        fillType: PathFillType = PathFillType.NonZero,
        block: PathBuilder.() -> Unit
    ) {
        path(
            fill = SolidColor(Color.Black),
            pathFillType = fillType,
            pathBuilder = block
        )
    }

    private fun buildAllOutlined(): ImageVector = sfIcon("sf_all_o") {
        sfStroke {
            moveTo(3.2f, 10.0f)
            curveTo(3.2f, 6.9f, 5.9f, 4.5f, 9.4f, 4.5f)
            curveTo(12.9f, 4.5f, 15.6f, 6.9f, 15.6f, 10.0f)
            curveTo(15.6f, 13.1f, 12.9f, 15.5f, 9.4f, 15.5f)
            curveTo(8.3f, 15.5f, 7.2f, 15.25f, 6.3f, 14.8f)
            lineTo(3.5f, 15.7f)
            lineTo(4.3f, 13.1f)
            curveTo(3.6f, 12.2f, 3.2f, 11.15f, 3.2f, 10.0f)
            close()
        }
        sfStroke {
            moveTo(15.4f, 8.7f)
            curveTo(18.5f, 9.1f, 20.8f, 11.3f, 20.8f, 14.1f)
            curveTo(20.8f, 15.2f, 20.4f, 16.25f, 19.7f, 17.1f)
            lineTo(20.4f, 19.4f)
            lineTo(17.9f, 18.6f)
            curveTo(17.0f, 19.0f, 16.0f, 19.25f, 14.9f, 19.25f)
            curveTo(12.2f, 19.25f, 10.0f, 17.75f, 9.4f, 15.6f)
        }
    }

    private fun buildAllFilled(): ImageVector = sfIcon("sf_all_f") {
        sfFill {
            moveTo(9.4f, 4.2f)
            curveTo(5.7f, 4.2f, 2.8f, 6.75f, 2.8f, 10.0f)
            curveTo(2.8f, 11.2f, 3.2f, 12.3f, 3.9f, 13.25f)
            lineTo(3.0f, 16.05f)
            curveTo(2.9f, 16.35f, 3.2f, 16.65f, 3.5f, 16.55f)
            lineTo(6.45f, 15.6f)
            curveTo(7.35f, 16.0f, 8.35f, 16.2f, 9.4f, 16.2f)
            curveTo(13.1f, 16.2f, 16.0f, 13.55f, 16.0f, 10.0f)
            curveTo(16.0f, 6.75f, 13.1f, 4.2f, 9.4f, 4.2f)
            close()
        }
        sfFill {
            moveTo(16.8f, 8.85f)
            curveTo(17.2f, 9.6f, 17.4f, 10.45f, 17.4f, 11.35f)
            curveTo(17.4f, 14.7f, 14.55f, 17.4f, 10.65f, 17.6f)
            curveTo(11.65f, 18.85f, 13.2f, 19.6f, 15.0f, 19.6f)
            curveTo(16.0f, 19.6f, 16.95f, 19.38f, 17.8f, 18.98f)
            lineTo(20.5f, 19.85f)
            curveTo(20.8f, 19.95f, 21.08f, 19.67f, 20.98f, 19.37f)
            lineTo(20.22f, 16.95f)
            curveTo(20.85f, 16.1f, 21.2f, 15.1f, 21.2f, 14.0f)
            curveTo(21.2f, 11.45f, 19.35f, 9.4f, 16.8f, 8.85f)
            close()
        }
    }

    private fun buildUnreadOutlined(): ImageVector = sfIcon("sf_unread_o") {
        sfStroke {
            moveTo(13.5f, 4.3f)
            curveTo(12.95f, 4.23f, 12.38f, 4.2f, 11.8f, 4.2f)
            curveTo(7.15f, 4.2f, 3.5f, 7.35f, 3.5f, 11.35f)
            curveTo(3.5f, 12.85f, 4.0f, 14.25f, 4.9f, 15.4f)
            lineTo(3.85f, 19.15f)
            lineTo(7.75f, 17.95f)
            curveTo(8.98f, 18.48f, 10.35f, 18.75f, 11.8f, 18.75f)
            curveTo(16.45f, 18.75f, 20.1f, 15.55f, 20.1f, 11.55f)
            curveTo(20.1f, 11.0f, 20.03f, 10.45f, 19.9f, 9.95f)
        }
    }

    private fun buildUnreadFilled(): ImageVector = sfIcon("sf_unread_f") {
        sfFill(PathFillType.EvenOdd) {
            moveTo(11.8f, 4.0f)
            curveTo(7.0f, 4.0f, 3.2f, 7.25f, 3.2f, 11.35f)
            curveTo(3.2f, 12.9f, 3.72f, 14.32f, 4.62f, 15.5f)
            lineTo(3.45f, 19.3f)
            curveTo(3.34f, 19.65f, 3.67f, 19.97f, 4.02f, 19.86f)
            lineTo(7.85f, 18.65f)
            curveTo(9.05f, 19.12f, 10.4f, 19.38f, 11.8f, 19.38f)
            curveTo(16.6f, 19.38f, 20.4f, 16.05f, 20.4f, 11.6f)
            curveTo(20.4f, 10.9f, 20.28f, 10.22f, 20.06f, 9.58f)
            curveTo(19.55f, 9.8f, 18.98f, 9.92f, 18.4f, 9.92f)
            curveTo(16.1f, 9.92f, 14.25f, 8.05f, 14.25f, 5.75f)
            curveTo(14.25f, 5.15f, 14.38f, 4.58f, 14.62f, 4.06f)
            curveTo(13.72f, 4.02f, 12.78f, 4.0f, 11.8f, 4.0f)
            close()
        }
    }

    private fun buildGroupOutlined(): ImageVector = sfIcon("sf_group_o") {
        sfStroke {
            moveTo(9.5f, 5.2f)
            curveTo(11.3f, 5.2f, 12.75f, 6.65f, 12.75f, 8.45f)
            curveTo(12.75f, 10.25f, 11.3f, 11.7f, 9.5f, 11.7f)
            curveTo(7.7f, 11.7f, 6.25f, 10.25f, 6.25f, 8.45f)
            curveTo(6.25f, 6.65f, 7.7f, 5.2f, 9.5f, 5.2f)
            close()
        }
        sfStroke {
            moveTo(3.2f, 19.1f)
            curveTo(3.2f, 15.9f, 5.95f, 14.0f, 9.5f, 14.0f)
            curveTo(13.05f, 14.0f, 15.8f, 15.9f, 15.8f, 19.1f)
        }
        sfStroke {
            moveTo(15.4f, 6.3f)
            curveTo(16.85f, 6.3f, 18.0f, 7.45f, 18.0f, 8.9f)
            curveTo(18.0f, 10.35f, 16.85f, 11.5f, 15.4f, 11.5f)
        }
        sfStroke {
            moveTo(16.6f, 14.2f)
            curveTo(19.1f, 14.55f, 20.8f, 16.25f, 20.8f, 18.8f)
        }
    }

    private fun buildGroupFilled(): ImageVector = sfIcon("sf_group_f") {
        sfFill {
            moveTo(9.4f, 4.9f)
            curveTo(11.45f, 4.9f, 13.05f, 6.5f, 13.05f, 8.55f)
            curveTo(13.05f, 10.6f, 11.45f, 12.2f, 9.4f, 12.2f)
            curveTo(7.35f, 12.2f, 5.75f, 10.6f, 5.75f, 8.55f)
            curveTo(5.75f, 6.5f, 7.35f, 4.9f, 9.4f, 4.9f)
            close()
            moveTo(2.9f, 19.0f)
            curveTo(2.9f, 15.65f, 5.8f, 13.65f, 9.4f, 13.65f)
            curveTo(13.0f, 13.65f, 15.9f, 15.65f, 15.9f, 19.0f)
            curveTo(15.9f, 19.5f, 15.5f, 19.85f, 15.0f, 19.85f)
            lineTo(3.8f, 19.85f)
            curveTo(3.3f, 19.85f, 2.9f, 19.5f, 2.9f, 19.0f)
            close()
        }
        sfFill {
            moveTo(15.65f, 6.0f)
            curveTo(17.3f, 6.0f, 18.6f, 7.3f, 18.6f, 8.95f)
            curveTo(18.6f, 10.6f, 17.3f, 11.9f, 15.65f, 11.9f)
            curveTo(14.95f, 11.9f, 14.3f, 11.65f, 13.82f, 11.25f)
            curveTo(14.35f, 10.45f, 14.65f, 9.5f, 14.65f, 8.5f)
            curveTo(14.65f, 7.65f, 14.42f, 6.88f, 14.04f, 6.22f)
            curveTo(14.52f, 6.08f, 15.08f, 6.0f, 15.65f, 6.0f)
            close()
            moveTo(15.9f, 13.85f)
            curveTo(18.85f, 14.05f, 21.1f, 15.75f, 21.1f, 18.65f)
            curveTo(21.1f, 19.15f, 20.72f, 19.5f, 20.22f, 19.5f)
            lineTo(17.15f, 19.5f)
            curveTo(17.32f, 18.95f, 17.4f, 18.35f, 17.4f, 17.7f)
            curveTo(17.4f, 16.15f, 16.82f, 14.8f, 15.9f, 13.85f)
            close()
        }
    }

    private fun buildPrivateOutlined(): ImageVector = sfIcon("sf_private_o") {
        sfStroke {
            moveTo(12.0f, 4.8f)
            curveTo(14.05f, 4.8f, 15.7f, 6.45f, 15.7f, 8.5f)
            curveTo(15.7f, 10.55f, 14.05f, 12.2f, 12.0f, 12.2f)
            curveTo(9.95f, 12.2f, 8.3f, 10.55f, 8.3f, 8.5f)
            curveTo(8.3f, 6.45f, 9.95f, 4.8f, 12.0f, 4.8f)
            close()
        }
        sfStroke {
            moveTo(4.8f, 19.4f)
            curveTo(4.8f, 16.05f, 7.95f, 14.15f, 12.0f, 14.15f)
            curveTo(16.05f, 14.15f, 19.2f, 16.05f, 19.2f, 19.4f)
        }
    }

    private fun buildPrivateFilled(): ImageVector = sfIcon("sf_private_f") {
        sfFill {
            moveTo(12.0f, 4.4f)
            curveTo(14.3f, 4.4f, 16.1f, 6.2f, 16.1f, 8.5f)
            curveTo(16.1f, 10.8f, 14.3f, 12.6f, 12.0f, 12.6f)
            curveTo(9.7f, 12.6f, 7.9f, 10.8f, 7.9f, 8.5f)
            curveTo(7.9f, 6.2f, 9.7f, 4.4f, 12.0f, 4.4f)
            close()
            moveTo(4.4f, 19.15f)
            curveTo(4.4f, 15.65f, 7.75f, 13.75f, 12.0f, 13.75f)
            curveTo(16.25f, 13.75f, 19.6f, 15.65f, 19.6f, 19.15f)
            curveTo(19.6f, 19.65f, 19.2f, 20.0f, 18.7f, 20.0f)
            lineTo(5.3f, 20.0f)
            curveTo(4.8f, 20.0f, 4.4f, 19.65f, 4.4f, 19.15f)
            close()
        }
    }

    private fun buildOfficialOutlined(): ImageVector = sfIcon("sf_official_o") {
        sfStroke {
            moveTo(5.5f, 4.5f)
            lineTo(18.5f, 4.5f)
            curveTo(19.6f, 4.5f, 20.5f, 5.4f, 20.5f, 6.5f)
            lineTo(20.5f, 17.5f)
            curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
            lineTo(5.5f, 19.5f)
            curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
            lineTo(3.5f, 6.5f)
            curveTo(3.5f, 5.4f, 4.4f, 4.5f, 5.5f, 4.5f)
            close()
        }
        sfStroke(width = 1.6f) {
            moveTo(7.3f, 8.6f)
            lineTo(11.3f, 8.6f)
            lineTo(11.3f, 12.4f)
            lineTo(7.3f, 12.4f)
            close()
            moveTo(14.3f, 8.8f)
            lineTo(17.1f, 8.8f)
            moveTo(14.3f, 12.2f)
            lineTo(17.1f, 12.2f)
            moveTo(7.3f, 15.8f)
            lineTo(17.1f, 15.8f)
        }
    }

    private fun buildOfficialFilled(): ImageVector = sfIcon("sf_official_f") {
        sfFill(PathFillType.EvenOdd) {
            moveTo(5.5f, 4.1f)
            lineTo(18.5f, 4.1f)
            curveTo(19.85f, 4.1f, 20.9f, 5.15f, 20.9f, 6.5f)
            lineTo(20.9f, 17.5f)
            curveTo(20.9f, 18.85f, 19.85f, 19.9f, 18.5f, 19.9f)
            lineTo(5.5f, 19.9f)
            curveTo(4.15f, 19.9f, 3.1f, 18.85f, 3.1f, 17.5f)
            lineTo(3.1f, 6.5f)
            curveTo(3.1f, 5.15f, 4.15f, 4.1f, 5.5f, 4.1f)
            close()
            moveTo(6.8f, 7.6f)
            lineTo(11.6f, 7.6f)
            lineTo(11.6f, 12.5f)
            lineTo(6.8f, 12.5f)
            close()
            moveTo(13.8f, 8.1f)
            lineTo(17.4f, 8.1f)
            lineTo(17.4f, 9.6f)
            lineTo(13.8f, 9.6f)
            close()
            moveTo(13.8f, 11.0f)
            lineTo(17.4f, 11.0f)
            lineTo(17.4f, 12.5f)
            lineTo(13.8f, 12.5f)
            close()
            moveTo(6.8f, 14.9f)
            lineTo(17.4f, 14.9f)
            lineTo(17.4f, 16.4f)
            lineTo(6.8f, 16.4f)
            close()
        }
    }

    private fun buildStarOutlined(): ImageVector = sfIcon("sf_star_o") {
        sfStroke {
            moveTo(12.0f, 3.7f)
            lineTo(14.48f, 8.75f)
            lineTo(20.05f, 9.55f)
            lineTo(16.02f, 13.48f)
            lineTo(16.97f, 19.02f)
            lineTo(12.0f, 16.4f)
            lineTo(7.03f, 19.02f)
            lineTo(7.98f, 13.48f)
            lineTo(3.95f, 9.55f)
            lineTo(9.52f, 8.75f)
            close()
        }
    }

    private fun buildStarFilled(): ImageVector = sfIcon("sf_star_f") {
        sfFill {
            moveTo(12.0f, 3.2f)
            lineTo(14.72f, 8.55f)
            lineTo(20.65f, 9.42f)
            lineTo(16.35f, 13.6f)
            lineTo(17.36f, 19.5f)
            lineTo(12.0f, 16.68f)
            lineTo(6.64f, 19.5f)
            lineTo(7.65f, 13.6f)
            lineTo(3.35f, 9.42f)
            lineTo(9.28f, 8.55f)
            close()
        }
    }

    private fun buildFolderOutlined(): ImageVector = sfIcon("sf_folder_o") {
        sfStroke {
            moveTo(3.5f, 7.2f)
            curveTo(3.5f, 6.0f, 4.45f, 5.1f, 5.6f, 5.1f)
            lineTo(9.4f, 5.1f)
            lineTo(11.3f, 7.2f)
            lineTo(18.4f, 7.2f)
            curveTo(19.55f, 7.2f, 20.5f, 8.15f, 20.5f, 9.3f)
            lineTo(20.5f, 17.2f)
            curveTo(20.5f, 18.35f, 19.55f, 19.3f, 18.4f, 19.3f)
            lineTo(5.6f, 19.3f)
            curveTo(4.45f, 19.3f, 3.5f, 18.35f, 3.5f, 17.2f)
            close()
        }
    }

    private fun buildFolderFilled(): ImageVector = sfIcon("sf_folder_f") {
        sfFill {
            moveTo(3.1f, 7.1f)
            curveTo(3.1f, 5.75f, 4.2f, 4.7f, 5.55f, 4.7f)
            lineTo(9.55f, 4.7f)
            lineTo(11.45f, 6.85f)
            lineTo(18.45f, 6.85f)
            curveTo(19.8f, 6.85f, 20.9f, 7.95f, 20.9f, 9.3f)
            lineTo(20.9f, 17.25f)
            curveTo(20.9f, 18.6f, 19.8f, 19.7f, 18.45f, 19.7f)
            lineTo(5.55f, 19.7f)
            curveTo(4.2f, 19.7f, 3.1f, 18.6f, 3.1f, 17.25f)
            close()
        }
    }

    private fun buildHeartOutlined(): ImageVector = sfIcon("sf_heart_o") {
        sfStroke {
            moveTo(12.0f, 19.4f)
            curveTo(12.0f, 19.4f, 4.2f, 14.5f, 4.2f, 9.25f)
            curveTo(4.2f, 6.75f, 6.15f, 4.85f, 8.5f, 4.85f)
            curveTo(10.05f, 4.85f, 11.35f, 5.65f, 12.0f, 6.9f)
            curveTo(12.65f, 5.65f, 13.95f, 4.85f, 15.5f, 4.85f)
            curveTo(17.85f, 4.85f, 19.8f, 6.75f, 19.8f, 9.25f)
            curveTo(19.8f, 14.5f, 12.0f, 19.4f, 12.0f, 19.4f)
            close()
        }
    }

    private fun buildHeartFilled(): ImageVector = sfIcon("sf_heart_f") {
        sfFill {
            moveTo(12.0f, 20.0f)
            curveTo(11.6f, 20.0f, 3.6f, 14.95f, 3.6f, 9.2f)
            curveTo(3.6f, 6.45f, 5.8f, 4.35f, 8.45f, 4.35f)
            curveTo(10.05f, 4.35f, 11.4f, 5.18f, 12.0f, 6.45f)
            curveTo(12.6f, 5.18f, 13.95f, 4.35f, 15.55f, 4.35f)
            curveTo(18.2f, 4.35f, 20.4f, 6.45f, 20.4f, 9.2f)
            curveTo(20.4f, 14.95f, 12.4f, 20.0f, 12.0f, 20.0f)
            close()
        }
    }

    private fun buildBriefcaseOutlined(): ImageVector = sfIcon("sf_briefcase_o") {
        sfStroke {
            moveTo(5.2f, 7.6f)
            lineTo(18.8f, 7.6f)
            curveTo(19.9f, 7.6f, 20.7f, 8.45f, 20.7f, 9.5f)
            lineTo(20.7f, 17.5f)
            curveTo(20.7f, 18.55f, 19.9f, 19.4f, 18.8f, 19.4f)
            lineTo(5.2f, 19.4f)
            curveTo(4.1f, 19.4f, 3.3f, 18.55f, 3.3f, 17.5f)
            lineTo(3.3f, 9.5f)
            curveTo(3.3f, 8.45f, 4.1f, 7.6f, 5.2f, 7.6f)
            close()
        }
        sfStroke {
            moveTo(8.8f, 7.6f)
            lineTo(8.8f, 5.8f)
            curveTo(8.8f, 4.95f, 9.45f, 4.3f, 10.3f, 4.3f)
            lineTo(13.7f, 4.3f)
            curveTo(14.55f, 4.3f, 15.2f, 4.95f, 15.2f, 5.8f)
            lineTo(15.2f, 7.6f)
            moveTo(3.6f, 12.6f)
            lineTo(20.4f, 12.6f)
        }
    }

    private fun buildBriefcaseFilled(): ImageVector = sfIcon("sf_briefcase_f") {
        sfStroke(width = 1.85f) {
            moveTo(8.8f, 7.4f)
            lineTo(8.8f, 5.8f)
            curveTo(8.8f, 4.95f, 9.45f, 4.3f, 10.3f, 4.3f)
            lineTo(13.7f, 4.3f)
            curveTo(14.55f, 4.3f, 15.2f, 4.95f, 15.2f, 5.8f)
            lineTo(15.2f, 7.4f)
        }
        sfFill(PathFillType.EvenOdd) {
            moveTo(5.2f, 7.2f)
            lineTo(18.8f, 7.2f)
            curveTo(20.05f, 7.2f, 21.0f, 8.15f, 21.0f, 9.4f)
            lineTo(21.0f, 17.6f)
            curveTo(21.0f, 18.85f, 20.05f, 19.8f, 18.8f, 19.8f)
            lineTo(5.2f, 19.8f)
            curveTo(3.95f, 19.8f, 3.0f, 18.85f, 3.0f, 17.6f)
            lineTo(3.0f, 9.4f)
            curveTo(3.0f, 8.15f, 3.95f, 7.2f, 5.2f, 7.2f)
            close()
            moveTo(3.0f, 12.1f)
            lineTo(21.0f, 12.1f)
            lineTo(21.0f, 13.5f)
            lineTo(3.0f, 13.5f)
            close()
        }
    }

    private fun buildPinOutlined(): ImageVector = sfIcon("sf_pin_o") {
        sfStroke {
            moveTo(14.6f, 4.2f)
            lineTo(19.8f, 9.4f)
            lineTo(18.2f, 11.0f)
            lineTo(16.9f, 9.7f)
            lineTo(13.2f, 13.4f)
            lineTo(14.5f, 14.7f)
            lineTo(13.0f, 16.2f)
            lineTo(7.8f, 11.0f)
            lineTo(9.3f, 9.5f)
            lineTo(10.6f, 10.8f)
            lineTo(14.3f, 7.1f)
            lineTo(13.0f, 5.8f)
            close()
            moveTo(10.2f, 13.8f)
            lineTo(4.6f, 19.4f)
        }
    }

    private fun buildPinFilled(): ImageVector = sfIcon("sf_pin_f") {
        sfFill {
            moveTo(14.6f, 3.6f)
            lineTo(20.4f, 9.4f)
            lineTo(18.5f, 11.3f)
            lineTo(17.1f, 9.9f)
            lineTo(13.6f, 13.4f)
            lineTo(15.0f, 14.8f)
            lineTo(13.2f, 16.6f)
            lineTo(7.4f, 10.8f)
            lineTo(9.2f, 9.0f)
            lineTo(10.6f, 10.4f)
            lineTo(14.1f, 6.9f)
            lineTo(12.7f, 5.5f)
            close()
        }
        sfStroke(width = 2.0f) {
            moveTo(10.2f, 13.8f)
            lineTo(4.6f, 19.4f)
        }
    }

    private fun buildBellOutlined(): ImageVector = sfIcon("sf_bell_o") {
        sfStroke {
            moveTo(18.0f, 15.6f)
            lineTo(18.0f, 10.6f)
            curveTo(18.0f, 7.3f, 15.4f, 4.7f, 12.0f, 4.7f)
            curveTo(8.6f, 4.7f, 6.0f, 7.3f, 6.0f, 10.6f)
            lineTo(6.0f, 15.6f)
            lineTo(4.2f, 17.4f)
            lineTo(19.8f, 17.4f)
            close()
            moveTo(9.7f, 17.6f)
            curveTo(9.9f, 19.0f, 10.85f, 19.9f, 12.0f, 19.9f)
            curveTo(13.15f, 19.9f, 14.1f, 19.0f, 14.3f, 17.6f)
        }
    }

    private fun buildBellFilled(): ImageVector = sfIcon("sf_bell_f") {
        sfFill {
            moveTo(12.0f, 4.1f)
            curveTo(8.35f, 4.1f, 5.6f, 6.9f, 5.6f, 10.55f)
            lineTo(5.6f, 15.1f)
            lineTo(3.75f, 17.0f)
            curveTo(3.35f, 17.4f, 3.65f, 18.05f, 4.2f, 18.05f)
            lineTo(19.8f, 18.05f)
            curveTo(20.35f, 18.05f, 20.65f, 17.4f, 20.25f, 17.0f)
            lineTo(18.4f, 15.1f)
            lineTo(18.4f, 10.55f)
            curveTo(18.4f, 6.9f, 15.65f, 4.1f, 12.0f, 4.1f)
            close()
            moveTo(9.55f, 18.75f)
            curveTo(9.85f, 19.8f, 10.82f, 20.45f, 12.0f, 20.45f)
            curveTo(13.18f, 20.45f, 14.15f, 19.8f, 14.45f, 18.75f)
            close()
        }
    }

    private fun buildSparklesOutlined(): ImageVector = sfIcon("sf_sparkles_o") {
        sfStroke(width = 1.65f) {
            moveTo(10.5f, 3.8f)
            curveTo(11.1f, 8.2f, 12.3f, 9.4f, 16.7f, 10.0f)
            curveTo(12.3f, 10.6f, 11.1f, 11.8f, 10.5f, 16.2f)
            curveTo(9.9f, 11.8f, 8.7f, 10.6f, 4.3f, 10.0f)
            curveTo(8.7f, 9.4f, 9.9f, 8.2f, 10.5f, 3.8f)
            close()
            moveTo(17.7f, 13.8f)
            curveTo(18.0f, 15.9f, 18.6f, 16.5f, 20.7f, 16.8f)
            curveTo(18.6f, 17.1f, 18.0f, 17.7f, 17.7f, 19.8f)
            curveTo(17.4f, 17.7f, 16.8f, 17.1f, 14.7f, 16.8f)
            curveTo(16.8f, 16.5f, 17.4f, 15.9f, 17.7f, 13.8f)
            close()
        }
    }

    private fun buildSparklesFilled(): ImageVector = sfIcon("sf_sparkles_f") {
        sfFill {
            moveTo(10.5f, 3.2f)
            curveTo(11.15f, 8.0f, 12.5f, 9.35f, 17.3f, 10.0f)
            curveTo(12.5f, 10.65f, 11.15f, 12.0f, 10.5f, 16.8f)
            curveTo(9.85f, 12.0f, 8.5f, 10.65f, 3.7f, 10.0f)
            curveTo(8.5f, 9.35f, 9.85f, 8.0f, 10.5f, 3.2f)
            close()
            moveTo(17.7f, 13.4f)
            curveTo(18.05f, 15.75f, 18.75f, 16.45f, 21.1f, 16.8f)
            curveTo(18.75f, 17.15f, 18.05f, 17.85f, 17.7f, 20.2f)
            curveTo(17.35f, 17.85f, 16.65f, 17.15f, 14.3f, 16.8f)
            curveTo(16.65f, 16.45f, 17.35f, 15.75f, 17.7f, 13.4f)
            close()
        }
    }
}

@Composable
internal fun ConversationTabIconGlyph(
    icon: String,
    kind: ConversationTabKind,
    bitmap: Bitmap?,
    selected: Boolean,
    tintColor: Color,
    size: Dp = 15.dp,
    showBadgeDot: Boolean = true,
    modifier: Modifier = Modifier
) {
    if (bitmap != null) {
        val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(4.dp))
        )
        return
    }
    val preset = remember(icon, kind) { ConversationTabIcons.resolvePreset(icon, kind) }
    if (preset != null) {
        val vector = if (selected) preset.filled else preset.outlined
        val painter = rememberVectorPainter(vector)
        Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
            Image(
                painter = painter,
                contentDescription = null,
                colorFilter = ColorFilter.tint(tintColor),
                modifier = Modifier.fillMaxSize()
            )
            val badgeColor = preset.badgeDotColor
            if (showBadgeDot && badgeColor != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val r = this.size.minDimension * 0.145f
                    drawCircle(
                        color = badgeColor,
                        radius = r,
                        center = Offset(this.size.width * 0.775f, this.size.height * 0.24f)
                    )
                }
            }
        }
    } else {
        BasicText(
            text = icon,
            maxLines = 1,
            style = TextStyle(
                color = tintColor,
                fontSize = (size.value * 0.88f).sp,
                textAlign = TextAlign.Center
            ),
            modifier = modifier
        )
    }
}
