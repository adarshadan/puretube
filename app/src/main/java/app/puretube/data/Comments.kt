package app.puretube.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem

data class Comment(
    val id: String, val author: String, val authorUrl: String?, val avatar: String?, val text: String,
    val time: String, val likes: Int, val pinned: Boolean, val hearted: Boolean, val byUploader: Boolean,
    val replyCount: Int, val replies: Page?,
)

data class CommentPage(val items: List<Comment>, val next: Page?, val total: Int = -1, val disabled: Boolean = false)

/** YouTube comments and replies via NewPipe. */
object Comments {
    private fun map(c: CommentsInfoItem) = Comment(
        id = c.commentId ?: c.url ?: c.hashCode().toString(),
        author = c.uploaderName.orEmpty().removePrefix("@").let { "@$it" }.takeIf { c.uploaderName?.isNotBlank() == true } ?: "Someone",
        authorUrl = c.uploaderUrl, avatar = c.uploaderAvatars.maxByOrNull { it.height }?.url,
        text = Text.fromHtml(c.commentText?.content.orEmpty()),
        time = c.textualUploadDate.orEmpty(), likes = c.likeCount.coerceAtLeast(0),
        pinned = c.isPinned, hearted = c.isHeartedByUploader, byUploader = c.isChannelOwner,
        replyCount = c.replyCount.coerceAtLeast(0), replies = c.replies,
    )

    suspend fun first(url: String): CommentPage = withContext(Dispatchers.IO) {
        val info = CommentsInfo.getInfo(url)
        if (info.isCommentsDisabled) return@withContext CommentPage(emptyList(), null, disabled = true)
        CommentPage(info.relatedItems.map(::map), info.nextPage, info.commentsCount)
    }

    /** Next page of comments, or a page of replies (pass the comment's replies page). */
    suspend fun more(url: String, page: Page): CommentPage = withContext(Dispatchers.IO) {
        val r = CommentsInfo.getMoreItems(ServiceList.YouTube, url, page)
        CommentPage(r.items.map(::map), r.nextPage)
    }
}

/** Turns YouTube's HTML (descriptions, comments) into plain text with the real characters. */
object Text {
    fun fromHtml(html: String): String {
        if (html.isBlank()) return ""
        val withBreaks = html.replace(Regex("(?i)<br\\s*/?>"), "\n")
        // let Android decode every entity (&amp; &nbsp; &#39; …), then tidy the spaces it leaves
        val decoded = runCatching {
            androidx.core.text.HtmlCompat.fromHtml(withBreaks.replace("\n", "<br>"), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
        }.getOrElse { decodeBasic(withBreaks.replace(Regex("<[^>]+>"), "")) }
        return decoded.replace('\u00A0', ' ').replace(Regex("[ \\t]+\n"), "\n").trim()
    }
    /** Fallback without Android: the common entities. */
    fun decodeBasic(s: String): String = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'").replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toInt().toChar().toString() }
        .replace("&amp;", "&")
}
