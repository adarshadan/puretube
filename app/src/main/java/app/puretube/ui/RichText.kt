package app.puretube.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit

private val TOKENS = Regex("""(https?://[^\s]+)|(?<![\d:])((?:\d{1,2}:)?\d{1,2}:\d{2})(?![\d:])""")

/** Parses "1:23" or "1:02:03" into milliseconds. */
fun timestampMs(t: String): Long = t.split(":").fold(0L) { acc, p -> acc * 60 + (p.toLongOrNull() ?: 0) } * 1000

/** Plain text with tappable timestamps (jump in the video) and links (open in the browser). */
@Composable
fun RichText(text: String, fontSize: TextUnit, color: Color, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, onSeek: (Long) -> Unit) {
    val accent = Accent
    val annotated: AnnotatedString = remember(text, accent) {
        buildAnnotatedString {
            var last = 0
            for (m in TOKENS.findAll(text)) {
                append(text.substring(last, m.range.first))
                val url = m.groups[1]?.value; val ts = m.groups[2]?.value
                val style = TextLinkStyles(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold))
                if (url != null) {
                    val clean = url.trimEnd('.', ',', ')', ']')
                    pushLink(LinkAnnotation.Url(clean, style)); append(clean); pop()
                    append(url.removePrefix(clean))
                } else if (ts != null) {
                    pushLink(LinkAnnotation.Clickable("t$ts", style) { onSeek(timestampMs(ts)) }); append(ts); pop()
                }
                last = m.range.last + 1
            }
            append(text.substring(last))
        }
    }
    Text(annotated, fontSize = fontSize, color = color, modifier = modifier, maxLines = maxLines,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}
