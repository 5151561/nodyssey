package io.github.nodyssey.data.settings

/** IDs are persisted. Keep them stable even when the localized display names change. */
enum class ThemePackId(val id: String) {
    PLAZA("plaza"),
    NIGHT_HARBOR("night-harbor"),
    ;

    companion object {
        fun fromId(id: String?): ThemePackId = entries.firstOrNull { it.id == id } ?: PLAZA
    }
}

enum class ThemeAppearance(val id: String) {
    SOFT("soft"),
    EDITORIAL("editorial"),
    ;

    companion object {
        fun fromId(id: String?): ThemeAppearance? = entries.firstOrNull { it.id == id }
    }
}

enum class SettingsGroupStyle(val id: String) {
    CARDS("cards"),
    DIVIDED("divided"),
    ;

    companion object {
        fun fromId(id: String?): SettingsGroupStyle? = entries.firstOrNull { it.id == id }
    }
}
