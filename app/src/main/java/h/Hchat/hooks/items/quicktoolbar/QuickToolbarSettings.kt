package h.Hchat.hooks.items.quicktoolbar

import android.content.Context
import android.content.SharedPreferences
import h.Hchat.preferences.HchatStorage
import org.json.JSONArray
import org.json.JSONObject

data class QuickToolbarKnownItem(
    val key: String,
    val label: String
)

data class QuickToolbarConfig(
    val enabled: Boolean,
    val glassEnabled: Boolean,
    val blurRadius: Int,
    val glassAlpha: Int,
    val refraction: Int,
    val dispersion: Boolean,
    val iconSize: Int,
    val barHeight: Int,
    val showLabels: Boolean,
    val cornerRadius: Int,
    val bottomGap: Int,
    val horizontalMargin: Int,
    val hapticEnabled: Boolean,
    val itemOrder: List<String>,
    val hiddenItems: Set<String>
)

object QuickToolbarSettings {
    const val FEATURE_ID = "quick_toolbar"
    const val PREFS_NAME = "Hchat_quick_toolbar_config"

    const val KEY_ENABLE = "enable"
    const val KEY_GLASS = "glass_enabled"
    const val KEY_BLUR_RADIUS = "blur_radius"
    const val KEY_GLASS_ALPHA = "glass_alpha"
    const val KEY_REFRACTION = "refraction"
    const val KEY_DISPERSION = "dispersion"
    const val KEY_ICON_SIZE = "icon_size"
    const val KEY_BAR_HEIGHT = "bar_height"
    const val KEY_SHOW_LABELS = "show_labels"
    const val KEY_CORNER_RADIUS = "corner_radius"
    const val KEY_BOTTOM_GAP = "bottom_gap"
    const val KEY_HORIZONTAL_MARGIN = "horizontal_margin"
    const val KEY_HAPTIC = "haptic_enabled"
    const val KEY_ITEM_ORDER = "item_order"
    const val KEY_HIDDEN_ITEMS = "hidden_items"
    const val KEY_KNOWN_ITEMS = "known_items"
    const val KEY_STYLE_VERSION = "style_version"

    const val CURRENT_STYLE_VERSION = 6

    const val DEFAULT_ENABLE = false
    const val DEFAULT_GLASS = true
    const val DEFAULT_BLUR_RADIUS = 6
    const val DEFAULT_GLASS_ALPHA = 28
    const val DEFAULT_REFRACTION = 12
    const val DEFAULT_DISPERSION = false
    const val DEFAULT_ICON_SIZE = 16
    const val DEFAULT_BAR_HEIGHT = 32
    const val DEFAULT_SHOW_LABELS = true
    const val DEFAULT_CORNER_RADIUS = 24
    const val DEFAULT_BOTTOM_GAP = 6
    const val DEFAULT_HORIZONTAL_MARGIN = 0
    const val DEFAULT_HAPTIC = true

    const val MIN_BLUR_RADIUS = 0
    const val MAX_BLUR_RADIUS = 40
    const val MIN_GLASS_ALPHA = 0
    const val MAX_GLASS_ALPHA = 100
    const val MIN_REFRACTION = 0
    const val MAX_REFRACTION = 36
    const val MIN_ICON_SIZE = 14
    const val MAX_ICON_SIZE = 28
    const val MIN_BAR_HEIGHT = 28
    const val MAX_BAR_HEIGHT = 56
    const val MIN_CORNER_RADIUS = 8
    const val MAX_CORNER_RADIUS = 32
    const val MIN_BOTTOM_GAP = 0
    const val MAX_BOTTOM_GAP = 20
    const val MIN_HORIZONTAL_MARGIN = 0
    const val MAX_HORIZONTAL_MARGIN = 24

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)

    fun read(prefs: SharedPreferences): QuickToolbarConfig {
        if (prefs.getInt(KEY_STYLE_VERSION, 0) < CURRENT_STYLE_VERSION) {
            resetVisualStyle(prefs)
        }
        return QuickToolbarConfig(
            enabled = prefs.getBoolean(KEY_ENABLE, DEFAULT_ENABLE),
            glassEnabled = prefs.getBoolean(KEY_GLASS, DEFAULT_GLASS),
            blurRadius = normalizeBlurRadius(prefs.getInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)),
            glassAlpha = normalizeGlassAlpha(prefs.getInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)),
            refraction = normalizeRefraction(prefs.getInt(KEY_REFRACTION, DEFAULT_REFRACTION)),
            dispersion = prefs.getBoolean(KEY_DISPERSION, DEFAULT_DISPERSION),
            iconSize = normalizeIconSize(prefs.getInt(KEY_ICON_SIZE, DEFAULT_ICON_SIZE)),
            barHeight = normalizeBarHeight(prefs.getInt(KEY_BAR_HEIGHT, DEFAULT_BAR_HEIGHT)),
            showLabels = prefs.getBoolean(KEY_SHOW_LABELS, DEFAULT_SHOW_LABELS),
            cornerRadius = normalizeCornerRadius(prefs.getInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)),
            bottomGap = normalizeBottomGap(prefs.getInt(KEY_BOTTOM_GAP, DEFAULT_BOTTOM_GAP)),
            horizontalMargin = normalizeHorizontalMargin(
                prefs.getInt(KEY_HORIZONTAL_MARGIN, DEFAULT_HORIZONTAL_MARGIN)
            ),
            hapticEnabled = prefs.getBoolean(KEY_HAPTIC, DEFAULT_HAPTIC),
            itemOrder = decodeStringList(prefs.getString(KEY_ITEM_ORDER, null)),
            hiddenItems = decodeStringList(prefs.getString(KEY_HIDDEN_ITEMS, null)).toSet()
        )
    }

    fun resetVisualStyle(prefs: SharedPreferences) {
        prefs.edit()
            .putInt(KEY_STYLE_VERSION, CURRENT_STYLE_VERSION)
            .putBoolean(KEY_GLASS, DEFAULT_GLASS)
            .putInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)
            .putInt(KEY_GLASS_ALPHA, DEFAULT_GLASS_ALPHA)
            .putInt(KEY_REFRACTION, DEFAULT_REFRACTION)
            .putBoolean(KEY_DISPERSION, DEFAULT_DISPERSION)
            .putInt(KEY_ICON_SIZE, DEFAULT_ICON_SIZE)
            .putInt(KEY_BAR_HEIGHT, DEFAULT_BAR_HEIGHT)
            .putBoolean(KEY_SHOW_LABELS, DEFAULT_SHOW_LABELS)
            .putInt(KEY_CORNER_RADIUS, DEFAULT_CORNER_RADIUS)
            .putInt(KEY_BOTTOM_GAP, DEFAULT_BOTTOM_GAP)
            .putInt(KEY_HORIZONTAL_MARGIN, DEFAULT_HORIZONTAL_MARGIN)
            .apply()
    }

    fun readKnownItems(prefs: SharedPreferences): List<QuickToolbarKnownItem> {
        val raw = prefs.getString(KEY_KNOWN_ITEMS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    val key = obj.optString("key").trim()
                    val label = obj.optString("label").trim()
                    if (key.isNotEmpty() && label.isNotEmpty()) {
                        add(QuickToolbarKnownItem(key = key, label = label))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun recordKnownItems(prefs: SharedPreferences, discovered: List<QuickToolbarKnownItem>) {
        if (discovered.isEmpty()) return
        val existing = LinkedHashMap<String, String>()
        readKnownItems(prefs).forEach { existing[it.key] = it.label }
        var changed = false
        discovered.forEach { item ->
            val key = item.key.trim()
            val label = item.label.trim()
            if (key.isEmpty() || label.isEmpty()) return@forEach
            val prev = existing[key]
            if (prev != label) {
                existing[key] = label
                changed = true
            }
        }
        if (!changed) return
        val array = JSONArray()
        existing.forEach { (key, label) ->
            array.put(
                JSONObject()
                    .put("key", key)
                    .put("label", label)
            )
        }
        prefs.edit().putString(KEY_KNOWN_ITEMS, array.toString()).apply()
    }

    fun saveItemOrder(prefs: SharedPreferences, order: List<String>) {
        prefs.edit().putString(KEY_ITEM_ORDER, encodeStringList(order)).apply()
    }

    fun saveHiddenItems(prefs: SharedPreferences, hidden: Set<String>) {
        prefs.edit().putString(KEY_HIDDEN_ITEMS, encodeStringList(hidden.toList())).apply()
    }

    fun resetItemCustomization(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_ITEM_ORDER)
            .remove(KEY_HIDDEN_ITEMS)
            .apply()
    }

    fun orderedKnownItems(
        known: List<QuickToolbarKnownItem>,
        order: List<String>
    ): List<QuickToolbarKnownItem> {
        if (known.isEmpty()) return emptyList()
        val byKey = LinkedHashMap<String, QuickToolbarKnownItem>()
        known.forEach { byKey.putIfAbsent(it.key, it) }
        val result = ArrayList<QuickToolbarKnownItem>(byKey.size)
        order.forEach { key ->
            byKey.remove(key)?.let(result::add)
        }
        result.addAll(byKey.values)
        return result
    }

    fun <T> sortAndFilter(
        items: List<T>,
        config: QuickToolbarConfig,
        keyOf: (T) -> String
    ): List<T> {
        if (items.isEmpty()) return emptyList()
        val visible = items.filterNot { keyOf(it) in config.hiddenItems }
        if (visible.isEmpty() || config.itemOrder.isEmpty()) return visible
        val rank = HashMap<String, Int>(config.itemOrder.size)
        config.itemOrder.forEachIndexed { index, key -> rank.putIfAbsent(key, index) }
        return visible.withIndex()
            .sortedWith(
                compareBy<IndexedValue<T>> { rank[keyOf(it.value)] ?: Int.MAX_VALUE }
                    .thenBy { it.index }
            )
            .map { it.value }
    }

    fun isLayoutPreferenceKey(key: String?): Boolean {
        return key == KEY_ENABLE ||
            key == KEY_GLASS ||
            key == KEY_BLUR_RADIUS ||
            key == KEY_GLASS_ALPHA ||
            key == KEY_REFRACTION ||
            key == KEY_DISPERSION ||
            key == KEY_ICON_SIZE ||
            key == KEY_BAR_HEIGHT ||
            key == KEY_SHOW_LABELS ||
            key == KEY_CORNER_RADIUS ||
            key == KEY_BOTTOM_GAP ||
            key == KEY_HORIZONTAL_MARGIN ||
            key == KEY_HAPTIC ||
            key == KEY_ITEM_ORDER ||
            key == KEY_HIDDEN_ITEMS
    }

    fun normalizeBlurRadius(value: Int): Int = value.coerceIn(MIN_BLUR_RADIUS, MAX_BLUR_RADIUS)
    fun normalizeGlassAlpha(value: Int): Int = value.coerceIn(MIN_GLASS_ALPHA, MAX_GLASS_ALPHA)
    fun normalizeRefraction(value: Int): Int = value.coerceIn(MIN_REFRACTION, MAX_REFRACTION)
    fun normalizeIconSize(value: Int): Int = value.coerceIn(MIN_ICON_SIZE, MAX_ICON_SIZE)
    fun normalizeBarHeight(value: Int): Int = value.coerceIn(MIN_BAR_HEIGHT, MAX_BAR_HEIGHT)
    fun normalizeCornerRadius(value: Int): Int = value.coerceIn(MIN_CORNER_RADIUS, MAX_CORNER_RADIUS)
    fun normalizeBottomGap(value: Int): Int = value.coerceIn(MIN_BOTTOM_GAP, MAX_BOTTOM_GAP)
    fun normalizeHorizontalMargin(value: Int): Int =
        value.coerceIn(MIN_HORIZONTAL_MARGIN, MAX_HORIZONTAL_MARGIN)

    private fun encodeStringList(values: List<String>): String {
        val array = JSONArray()
        values.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .forEach { array.put(it) }
        return array.toString()
    }

    private fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.optString(index).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }.distinct()
        }.getOrDefault(emptyList())
    }
}
