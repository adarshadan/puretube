package com.adarsha.puretube.data

data class VideoItem(
    val url: String,
    val title: String,
    val channel: String,
    val channelUrl: String?,
    val thumbnail: String?,
    val durationSec: Long,
    val views: Long,
    val uploaded: String?,
    val uploadedMillis: Long = 0L,
    val isLive: Boolean = false,
)

data class ChannelItem(
    val url: String,
    val name: String,
    val avatar: String?,
    val subscribers: Long = -1,
)

data class PlaylistItem(
    val url: String,
    val name: String,
    val thumbnail: String?,
    val uploader: String?,
    val count: Long,
)

data class TranscriptLine(val startMs: Long, val endMs: Long, val text: String)

data class KeyMoment(val startSec: Long, val title: String, val source: String)

data class Quality(
    val label: String,        // e.g. "1080p60"
    val height: Int,
    val fps: Int,
    val codec: String,
    val bitrate: Int,
    val index: Int,           // index into video-only list, -1 = muxed fallback
)

data class SponsorSegment(val startMs: Long, val endMs: Long, val category: String)

fun formatDuration(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatCount(n: Long): String = when {
    n < 0 -> ""
    n >= 1_000_000_000 -> "%.1fB".format(n / 1e9)
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "%.1fK".format(n / 1e3)
    else -> n.toString()
}.replace(".0", "")


/** Parses ISO-like dates ("2026-12-23T07:00:00-08:00", "2026-12-23") to epoch millis, else 0. */
fun parseDateMillis(s: String?): Long {
    if (s.isNullOrBlank()) return 0
    return runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.LocalDate.parse(s.take(10)).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
        ?: 0
}

private fun ordinal(d: Int) = d.toString() + when {
    d in 11..13 -> "th"; d % 10 == 1 -> "st"; d % 10 == 2 -> "nd"; d % 10 == 3 -> "rd"; else -> "th"
}

/** "23rd December 2026". Falls back to YouTube's own wording ("2 weeks ago") when no exact date is known. */
fun VideoItem.fullDate(): String? {
    val ms = uploadedMillis.takeIf { it > 0 } ?: parseDateMillis(uploaded)
    if (ms <= 0) return uploaded?.takeIf { !it.contains('T') }
    val d = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    return "${ordinal(d.dayOfMonth)} ${d.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)} ${d.year}"
}

/** Short relative date for lists: "Today", "Yesterday", "3 days ago", "2 weeks ago", then the full date. */
fun VideoItem.shortDate(): String? {
    val ms = uploadedMillis.takeIf { it > 0 } ?: parseDateMillis(uploaded)
    if (ms <= 0) return uploaded?.takeIf { !it.contains('T') }
    val days = ((System.currentTimeMillis() - ms) / 86_400_000L).coerceAtLeast(0)
    return when {
        days == 0L -> "Today"
        days == 1L -> "Yesterday"
        days < 7 -> "$days days ago"
        days < 30 -> "${days / 7} week${if (days / 7 > 1) "s" else ""} ago"
        days < 365 -> "${days / 30} month${if (days / 30 > 1) "s" else ""} ago"
        else -> fullDate()
    }
}
