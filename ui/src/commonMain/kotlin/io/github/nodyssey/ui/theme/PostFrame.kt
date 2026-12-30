package io.github.nodyssey.ui.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.plaza.designsys.component.LayerCard
import io.github.plaza.designsys.theme.LocalPlazaLayers
import io.github.plaza.designsys.theme.Spacing

/**
 * The feed owns the identity, actions and shared elements. Only the arrangement lives here.
 * A missing click means a paging placeholder, not a disabled post with a click target.
 */
internal interface PostFrame {
    @Composable
    fun Content(
        avatar: @Composable () -> Unit,
        byline: @Composable RowScope.() -> Unit,
        title: @Composable () -> Unit,
        stats: @Composable () -> Unit,
        modifier: Modifier = Modifier,
        onClick: (() -> Unit)? = null,
    )
}

internal object CardPostFrame : PostFrame {
    @Composable
    override fun Content(
        avatar: @Composable () -> Unit,
        byline: @Composable RowScope.() -> Unit,
        title: @Composable () -> Unit,
        stats: @Composable () -> Unit,
        modifier: Modifier,
        onClick: (() -> Unit)?,
    ) {
        LayerCard(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            contentPadding = PostCardPadding,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                avatar()
                byline()
            }
            title()
            stats()
        }
    }
}

internal object CompactPostFrame : PostFrame {
    @Composable
    override fun Content(
        avatar: @Composable () -> Unit,
        byline: @Composable RowScope.() -> Unit,
        title: @Composable () -> Unit,
        stats: @Composable () -> Unit,
        modifier: Modifier,
        onClick: (() -> Unit)?,
    ) {
        val layers = LocalPlazaLayers.current
        val body: @Composable () -> Unit = {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    avatar()
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        title()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            content = byline,
                        )
                        stats()
                    }
                }
                HorizontalDivider(color = layers.divider)
            }
        }
        if (onClick == null) {
            Surface(modifier = modifier, color = layers.page, content = body)
        } else {
            Surface(onClick = onClick, modifier = modifier, color = layers.page, content = body)
        }
    }
}

private val PostCardPadding = PaddingValues(start = 14.dp, end = 14.dp, top = Spacing.md, bottom = 10.dp)
