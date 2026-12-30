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
