package io.github.nodyssey.core.net

import io.github.nodyssey.core.NodeSeekSite
import io.github.plaza.core.net.HttpResponse
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import io.github.plaza.core.net.htmlTitle
import io.github.plaza.core.net.isChallengeAnswer
import io.github.plaza.core.net.isHtmlAnswer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Only endpoints such as attendance and voting interpret a JSON refusal themselves.
 * An HTML gateway error still belongs to HTTP, even on those endpoints.
 */
internal fun HttpResponse.checkApiAnswer(
    path: String,
    allowErrorBody: Boolean = false,
) {
    val markers = NodeSeekSite.CONFIG.markers
    if (isChallengeAnswer(body, header("cf-mitigated"), markers)) {
        throw SiteException(SiteError.Cloudflare(NodeSeekSite.absoluteUrl(path) ?: NodeSeekSite.BASE_URL))
    }
    if (code == 429) throw SiteException(SiteError.RateLimited)
    if (!isSuccessful) {
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
        val detail = listOf("message", "error", "msg", "detail", "info").firstNotNullOfOrNull { key ->
            (root?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifBlank { null }
        }
        if (code == 500 && isSessionScoped(path) && detail == "USER NOT FOUND") {
            throw SiteException(SiteError.LoginRequired)
        }
        if (allowErrorBody && detail != null) return
        if (code == 401 || detail == "用户未登录") throw SiteException(SiteError.LoginRequired)
        throw SiteException(SiteError.Http(code), detail = detail?.take(200))
    }
    if (!isHtmlAnswer(body)) return
    val title = htmlTitle(body)
    throw SiteException(
        SiteError.Unparsable,
        detail = if (title == null) "$path 返回了网页而不是数据" else "$path 返回了网页而不是数据：$title",
    )
}

/** The endpoint families that only answer for a signed-in session — see the interface KDoc. */
private fun isSessionScoped(path: String): Boolean =
    path.startsWith("/api/notification") ||
        path.startsWith("/api/statistics") ||
        // 管理记录 is public reading behind a private endpoint: signed out it answers 500 with
        // `{"message":"USER NOT FOUND"}`, so without this the moderation log would offer a retry
        // button for a state no retry clears.
        path.startsWith("/api/admin") ||
        // 用户搜索, same 500 and the same `USER NOT FOUND` body signed out (measured 2026-08-22).
        // Narrower than the families above on purpose: `/api/account/getInfo` and the rest of
        // that path answer signed-out readers, and only `find` refuses them.
        path.startsWith("/api/account/find")
