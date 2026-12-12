package io.github.nodyssey.data

/**
 * A board tab. `slug == null` is the mixed front page.
 */
data class Board(
    val slug: String?,
    val title: String,
    val description: String?,
    val adminOnly: Boolean = false,
)
