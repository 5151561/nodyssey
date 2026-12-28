package io.github.nodyssey

import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.ui.compare.ReportCompareRoute
import io.github.nodyssey.ui.compare.ReportCompareViewModel
import io.github.nodyssey.ui.login.WebViewGoal
import io.github.nodyssey.ui.tools.AwardRoute
import io.github.nodyssey.ui.tools.AwardViewModel
import io.github.nodyssey.ui.tools.CommunityToolsScreen
import io.github.nodyssey.ui.tools.InviteRoute
import io.github.nodyssey.ui.tools.InviteViewModel
import io.github.nodyssey.ui.tools.LuckyRoute
import io.github.nodyssey.ui.tools.LuckyViewModel
import io.github.nodyssey.ui.tools.RulingRoute
import io.github.nodyssey.ui.tools.RulingViewModel

/**
 * 社区工具 and the boards behind it: 加精, 抽奖, 邀请, 仲裁, 测评对比, and 关于社区.
 *
 * One of the region files `Navigation.kt`'s `destinationProvider` assembles; see [StackEntryScope]
 * for the capture rules they all share.
 */
internal fun EntryProviderScope<NavKey>.toolsEntries(nav: StackEntryScope) = with(nav) {
    entry<CommunityToolsKey> { key ->
        CommunityToolsScreen(
            onBack = { pop(key) },
            onAward = { backStack.add(AwardKey) },
            onProviders = { openWebUrl(NodeSeekSite.BASE_URL + NodeSeekSite.PROVIDERS_PATH) },
            onFriends = { openWebUrl(NodeSeekSite.BASE_URL + NodeSeekSite.FRIENDS_PATH) },
            onLucky = { backStack.add(LuckyKey) },
            onInvite = { backStack.add(InviteKey) },
            onRuling = { backStack.add(RulingKey) },
            onReportCompare = { backStack.add(ReportCompareKey) },
            onAboutCommunity = { backStack.add(AboutCommunityKey) },
        )
    }

    entry<ReportCompareKey> { key ->
        val viewModel: ReportCompareViewModel =
            viewModel(factory = ReportCompareViewModel.factory(container))
        ReportCompareRoute(
            viewModel = viewModel,
            onBack = { pop(key) },
            onOpenPost = { postId, floor -> backStack.add(PostDetailKey(postId, floor = floor)) },
        )
    }

    entry<AwardKey> { key ->
        val viewModel: AwardViewModel =
            viewModel(factory = AwardViewModel.factory(container))
        AwardRoute(
            viewModel = viewModel,
            onBack = { pop(key) },
            onPostClick = { backStack.add(PostDetailKey(it)) },
            // 加精 asks for a web view in one place only — the error state — so this is a
            // challenge to be cleared rather than a page to be browsed, and `openWebUrl`'s
            // MANAGE would have left it open with nothing saying the errand was finished.
            onOpenBrowser = { url ->
                backStack.add(WebKey(url, siteTitle, WebViewGoal.CHALLENGE))
            },
            onSignIn = { backStack.add(SignInKey) },
        )
    }

    entry<LuckyKey> { key ->
        val viewModel: LuckyViewModel =
            viewModel(factory = LuckyViewModel.factory(container))
        LuckyRoute(
            viewModel = viewModel,
            onBack = { pop(key) },
            onOpenBrowser = openWebUrl,
        )
    }

    entry<InviteKey> { key ->
        val viewModel: InviteViewModel =
            viewModel(factory = InviteViewModel.factory(container))
        InviteRoute(
            viewModel = viewModel,
            onBack = { pop(key) },
            onBuyOnSite = { backStack.add(inviteWebKey(siteTitle)) },
        )
    }

    entry<RulingKey> { key ->
        val viewModel: RulingViewModel =
            viewModel(factory = RulingViewModel.factory(container))
        RulingRoute(
            viewModel = viewModel,
            onBack = { pop(key) },
            onPostClick = { postId, floor ->
                backStack.add(PostDetailKey(postId, floor = floor?.toString()))
            },
            onUserClick = openSpace,
            onOpenBrowser = openWebUrl,
            onVerify = { url ->
                backStack.add(WebKey(url, siteTitle, WebViewGoal.CHALLENGE))
            },
            onSignIn = { backStack.add(SignInKey) },
        )
    }
}

/** Buying an invite code is a site-side spend; the app only confirms it. */
private fun inviteWebKey(title: String): WebKey =
    WebKey(NodeSeekSite.BASE_URL + NodeSeekSite.INVITE_PATH, title, WebViewGoal.MANAGE)
