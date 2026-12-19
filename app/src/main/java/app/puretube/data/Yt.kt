package app.puretube.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.puretube.net.Downloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.asCoroutineDispatcher
import org.json.JSONArray
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.SubtitlesStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.math.ln

/** Everything that talks to YouTube goes through here. No ads, no Shorts, no recommendations. */
object Yt {
    private val yt get() = ServiceList.YouTube

    // ---------------- helpers ----------------
    fun bestImage(list: List<Image>?): String? =
        list?.maxByOrNull { if (it.height > 0) it.height else 0 }?.url ?: list?.lastOrNull()?.url

    fun isShort(item: StreamInfoItem): Boolean =
        item.isShortFormContent || item.url.contains("/shorts/")

    fun toVideo(i: StreamInfoItem) = VideoItem(
        url = i.url, title = i.name, channel = i.uploaderName ?: "",
        channelUrl = i.uploaderUrl, thumbnail = bestImage(i.thumbnails),
        durationSec = i.duration, views = i.viewCount,
        uploaded = i.textualUploadDate ?: i.uploadDate?.offsetDateTime()?.toLocalDate()?.toString(),
        uploadedMillis = i.uploadDate?.takeIf { !it.isApproximation }?.offsetDateTime()?.toInstant()?.toEpochMilli()
            ?: parseDateMillis(i.textualUploadDate),
        isLive = i.streamType == StreamType.LIVE_STREAM,
    )

    fun toChannel(i: ChannelInfoItem) =
        ChannelItem(i.url, i.name, bestImage(i.thumbnails), i.subscriberCount)

    /** Mixed result list: either a VideoItem or a ChannelItem. Shorts and playlists dropped. */
    private fun convert(items: List<InfoItem>): List<Any> = items.mapNotNull {
        when (it) {
            is StreamInfoItem -> if (isShort(it)) null else toVideo(it)
            is ChannelInfoItem -> toChannel(it)
            is PlaylistInfoItem -> PlaylistItem(it.url, it.name, bestImage(it.thumbnails), it.uploaderName, it.streamCount)
            else -> null
        }
    }

    // ---------------- search ----------------
    class SearchPage(val items: List<Any>, val next: Page?, val handler: SearchQueryHandler, val suggestion: String?)

    suspend fun search(query: String, filter: String = "all"): SearchPage = io {
        val h = yt.searchQHFactory.fromQuery(query, listOf(filter), "")
        val info = SearchInfo.getInfo(yt, h)
        SearchPage(convert(info.relatedItems), info.nextPage, h, info.searchSuggestion?.ifBlank { null })
    }

    suspend fun searchMore(p: SearchPage): SearchPage = io {
        val more = SearchInfo.getMoreItems(yt, p.handler, p.next)
        SearchPage(convert(more.items), more.nextPage, p.handler, null)
    }

    private val sugCache = object : LinkedHashMap<String, List<String>>(64, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<String>>?) = size > 200
    }
    /** Search suggestions: cached, and never queued behind background work. */
    suspend fun suggestions(q: String): List<String> = withContext(sugDispatcher) {
        val k = q.trim().lowercase()
        synchronized(sugCache) { sugCache[k] }?.let { return@withContext it }
        runCatching { yt.suggestionExtractor.suggestionList(q) }.getOrDefault(emptyList())
            .also { if (it.isNotEmpty()) synchronized(sugCache) { sugCache[k] = it } }
    }
    private val sugDispatcher = java.util.concurrent.Executors.newFixedThreadPool(2).asCoroutineDispatcher()
    /** Background exploration (endless recommendations) runs at most 2 lookups at a time. */
    private val exploreGate = Semaphore(2)

    // ---------------- channels ----------------
    class ChannelPage(val channel: ChannelItem, val banner: String?, val description: String?,
                      val videos: List<VideoItem>, val next: Page?, val tab: ListLinkHandler?)

    suspend fun channel(url: String): ChannelPage = io {
        val info = ChannelInfo.getInfo(yt, url)
        val ch = ChannelItem(info.url, info.name, bestImage(info.avatars), info.subscriberCount)
        val tab = info.tabs.firstOrNull { it.contentFilters.contains(ChannelTabs.VIDEOS) }
        if (tab == null) return@io ChannelPage(ch, bestImage(info.banners), info.description, emptyList(), null, null)
        val t = ChannelTabInfo.getInfo(yt, tab)
        val vids = t.relatedItems.filterIsInstance<StreamInfoItem>().filterNot(::isShort).map(::toVideo)
        ChannelPage(ch, bestImage(info.banners), info.description, vids, t.nextPage, tab)
    }

    suspend fun channelMore(tab: ListLinkHandler, page: Page): Pair<List<VideoItem>, Page?> = io {
        val more = ChannelTabInfo.getMoreItems(yt, tab, page)
        more.items.filterIsInstance<StreamInfoItem>().filterNot(::isShort).map(::toVideo) to more.nextPage
    }

    /** RSS feeds need the permanent /channel/UC… address; @handles and /c/ links are resolved once. */
    suspend fun canonicalChannel(c: ChannelItem): ChannelItem = io {
        if (Regex("/channel/UC[\\w-]{20,}").containsMatchIn(c.url)) return@io c
        val info = ChannelInfo.getInfo(yt, c.url)
        c.copy(url = "https://www.youtube.com/channel/" + info.id, avatar = c.avatar ?: bestImage(info.avatars),
            name = c.name.ifBlank { info.name })
    }

    /** Looks up pictures for channels saved without one (e.g. imported from a file or a lazy-loaded page). */
    suspend fun fillAvatars(channels: List<ChannelItem>, onFixed: (String, ChannelItem) -> Unit) = coroutineScope {
        val gate = Semaphore(4)
        channels.filter { it.avatar?.startsWith("http") != true }.take(60).map { c ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    runCatching { ChannelInfo.getInfo(yt, c.url) }.getOrNull()?.let { info ->
                        bestImage(info.avatars)?.let { onFixed(c.url, c.copy(avatar = it)) }
                    }
                }
            }
        }.awaitAll()
    }

    /**
     * Subscription feed: newest uploads from every subscribed channel via lightweight RSS.
     * Falls back to the channel's Videos tab if RSS fails. [onResolved] lets the caller store fixed channel links.
     */
    suspend fun feed(channels: List<ChannelItem>, onResolved: (old: String, fixed: ChannelItem) -> Unit = { _, _ -> }): List<VideoItem> = coroutineScope {
        val gate = Semaphore(6)
        channels.map { c0 ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    withTimeoutOrNull(30_000) {
                        val c = runCatching { canonicalChannel(c0) }.getOrDefault(c0)
                        if (c.url != c0.url) onResolved(c0.url, c)
                        val list = runCatching {
                            val ex = yt.getFeedExtractor(c.url)
                            ex.fetchPage()
                            ex.initialPage.items.filterNot(::isShort).map(::toVideo)
                        }.getOrNull()?.takeIf { it.isNotEmpty() }
                            ?: runCatching { channel(c.url).videos.take(15) }.getOrDefault(emptyList())
                        list.map { if (it.channel.isBlank()) it.copy(channel = c.name) else it }
                            .map { it.copy(channelUrl = c.url) }
                    } ?: emptyList()
                }
            }
        }.awaitAll().flatten().distinctBy { it.url }.sortedByDescending { it.uploadedMillis }
    }

    // ---------------- playlists ----------------
    class PlaylistPage(val playlist: PlaylistItem, val videos: List<VideoItem>, val next: Page?)

    suspend fun playlist(url: String): PlaylistPage = io {
        val info = PlaylistInfo.getInfo(yt, url)
        PlaylistPage(PlaylistItem(info.url, info.name, bestImage(info.thumbnails), info.uploaderName, info.streamCount),
            info.relatedItems.filterNot(::isShort).map(::toVideo), info.nextPage)
    }

    suspend fun playlistMore(url: String, page: Page): Pair<List<VideoItem>, Page?> = io {
        val more = PlaylistInfo.getMoreItems(yt, url, page)
        more.items.filterNot(::isShort).map(::toVideo) to more.nextPage
    }

    fun isPlaylistUrl(url: String) = url.contains("list=") && !url.contains("watch?v=") || url.contains("/playlist?")

    // ---------------- recommendations (no autoplay; built only from what you watched here) ----------------
    fun related(info: StreamInfo): List<Any> = convert(info.relatedItems ?: emptyList())
        .filter { it is VideoItem || it is PlaylistItem }

    /**
     * Endless recommendations: takes the next few videos from [frontier], fetches what is related to each,
     * and returns only videos not in [seen]. The caller adds the results to the frontier, so it never runs dry.
     */
    suspend fun expand(frontier: ArrayDeque<VideoItem>, seen: MutableSet<String>, want: Int = 15): List<VideoItem> = coroutineScope {
        val out = ArrayList<VideoItem>()
        var rounds = 0
        while (out.size < want && frontier.isNotEmpty() && rounds < 4) {
            rounds++
            val batch = (0 until minOf(4, frontier.size)).map { frontier.removeFirst() }
            val lists = batch.map { v -> async { exploreGate.withPermit { runCatching { related(stream(v.url)).filterIsInstance<VideoItem>() }.getOrDefault(emptyList()) } } }.awaitAll()
            var i = 0
            while (lists.any { it.size > i }) {
                lists.forEach { l -> l.getOrNull(i)?.let { v ->
                    if (!v.isLive && seen.add(normalize(v.url))) { out += v; frontier.addLast(v) } } }
                i++
            }
        }
        out
    }

    suspend fun recommended(history: List<VideoItem>): List<VideoItem> = coroutineScope {
        val seeds = history.take(6)
        val watched = history.map { it.url }.toSet()
        val lists = seeds.map { v -> async { runCatching { related(stream(v.url)).filterIsInstance<VideoItem>() }.getOrDefault(emptyList()) } }.awaitAll()
        // interleave so one topic doesn't dominate
        val out = LinkedHashMap<String, VideoItem>()
        var i = 0
        while (out.size < 60 && lists.any { it.size > i }) {
            lists.forEach { l -> l.getOrNull(i)?.let { v -> if (v.url !in watched && !v.isLive) out.putIfAbsent(v.url, v) } }
            i++
        }
        out.values.toList()
    }

    // ---------------- streams ----------------
    private val cache = object : LinkedHashMap<String, Pair<Long, StreamInfo>>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, StreamInfo>>) = size > 30
    }

    suspend fun stream(url: String, fresh: Boolean = false): StreamInfo = io {
        val key = normalize(url)
        synchronized(cache) {
            cache[key]?.let { (t, info) -> if (!fresh && System.currentTimeMillis() - t < 3 * 3600_000L) return@io info }
        }
        val info = StreamInfo.getInfo(yt, key)
        synchronized(cache) { cache[key] = System.currentTimeMillis() to info }
        info
    }

    fun normalize(url: String): String {
        val id = videoId(url) ?: return url
        return "https://www.youtube.com/watch?v=$id"
    }

    fun videoId(url: String): String? = runCatching { yt.streamLHFactory.getId(url) }.getOrNull()

    fun infoToVideo(i: StreamInfo) = VideoItem(
        normalize(i.url), i.name, i.uploaderName ?: "", i.uploaderUrl, bestImage(i.thumbnails),
        i.duration, i.viewCount, i.textualUploadDate,
        uploadedMillis = i.uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() ?: parseDateMillis(i.textualUploadDate),
        isLive = i.streamType == StreamType.LIVE_STREAM
    )

    // ---------------- transcript ----------------
    /** Caption tracks for the picker: label, language tag, auto flag. */
    fun captionTracks(info: StreamInfo): List<SubtitlesStream> =
        info.subtitles.distinctBy { it.languageTag + it.isAutoGenerated }

    /** The language spoken in the video, if YouTube tells us (auto-captions, page metadata or the original audio track). */
    fun spokenLanguage(info: StreamInfo): String? {
        fun base(t: String) = t.lowercase().substringBefore('-').substringBefore('_')
        // 1) the ORIGINAL audio track: many videos also carry AI-dubbed tracks and matching auto-captions in 20+ languages
        info.audioStreams.firstOrNull { it.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL }
            ?.audioLocale?.language?.takeIf { it.isNotBlank() }?.let { return base(it) }
        info.languageInfo?.language?.takeIf { it.isNotBlank() }?.let { return base(it) }
        // 2) the true speech-recognition track (dub-derived ones are "timing-optimized")
        val autos = info.subtitles.filter { it.isAutoGenerated }
        if (autos.size == 1) return base(autos[0].languageTag)
        autos.firstOrNull { !it.content.contains("variant=timing-optimized") }?.let { return base(it.languageTag) }
        return null
    }

    /**
     * Picks a caption track for the language actually spoken in the video. If no track exists in that
     * language, it takes the closest available one and asks for it to be translated, rather than
     * showing a random language (that is how an English video ended up with Arabic captions).
     * @return the track, and the language to translate it into (null = no translation needed)
     */
    fun pickSubtitle(info: StreamInfo, lang: String? = null): Pair<SubtitlesStream, String?>? {
        val subs = captionTracks(info)
        if (subs.isEmpty()) return null
        fun base(t: String) = t.lowercase().substringBefore('-').substringBefore('_')
        fun best(l: String) = subs.firstOrNull { base(it.languageTag) == l && !it.isAutoGenerated }
            ?: subs.firstOrNull { base(it.languageTag) == l }
        if (lang != null) best(base(lang))?.let { return it to null }
        val want = lang?.let(::base) ?: spokenLanguage(info)
            ?: java.util.Locale.getDefault().language.ifBlank { "en" }
        best(want)?.let { return it to null }
        // nothing in the wanted language: English (or the first track), machine-translated into it
        val src = best("en") ?: subs.firstOrNull { !it.isAutoGenerated } ?: subs.first()
        return src to want
    }

    /**
     * @param lang language of the track to use (null = spoken language)
     * @param translateTo e.g. "en" to have the captions machine-translated
     */
    suspend fun transcript(info: StreamInfo, lang: String? = null, translateTo: String? = null): Pair<String?, List<TranscriptLine>> = io {
        val (sub, autoTo) = pickSubtitle(info, lang) ?: return@io null to emptyList()
        val target = translateTo ?: autoTo
        fun fetch(u: String): List<TranscriptLine> {
            // json3 gives every word with its exact time; VTT is the fallback
            val json = u.replace(Regex("fmt=[^&]+"), "fmt=json3").let { if (it.contains("fmt=")) it else "$it&fmt=json3" }
            runCatching { parseJson3(String(Downloader.instance.getBytes(json), Charsets.UTF_8)) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
            val vtt = u.replace(Regex("fmt=[^&]+"), "fmt=vtt").let { if (it.contains("fmt=")) it else "$it&fmt=vtt" }
            return parseVtt(String(Downloader.instance.getBytes(vtt), Charsets.UTF_8))
        }
        val base = sub.displayLanguageName + (if (sub.isAutoGenerated) " (auto)" else "")
        val translating = target != null && !sub.languageTag.lowercase().startsWith(target)
        if (!translating) return@io base to fetch(sub.content)
        val targetName = java.util.Locale(target!!).displayLanguage
        runCatching { fetch(sub.content.replace(Regex("&tlang=[^&]+"), "") + "&tlang=$target").takeIf { it.isNotEmpty() } }
            .getOrNull()?.let { return@io "$base → $targetName" to it }
        val original = fetch(sub.content)
        val translated = runCatching { translateLines(original, target) }.getOrNull()
        if (translated != null) "$base → $targetName" to translated
        else "$base (translation unavailable right now)" to original
    }

    /** Batch-translates caption lines (keeps timing), using Google Translate's public endpoint. */
    private fun translateLines(lines: List<TranscriptLine>, to: String): List<TranscriptLine> {
        val out = ArrayList<TranscriptLine>(lines.size)
        var i = 0
        while (i < lines.size) {
            val chunk = ArrayList<TranscriptLine>()
            var len = 0
            while (i < lines.size && len + lines[i].text.length < 3500) { chunk += lines[i]; len += lines[i].text.length + 1; i++ }
            if (chunk.isEmpty()) { chunk += lines[i]; i++ }
            val q = java.net.URLEncoder.encode(chunk.joinToString("\n") { it.text.replace("\n", " ") }, "UTF-8")
            val body = String(Downloader.instance.getBytes(
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$to&dt=t&q=$q"))
            val segs = JSONArray(body).getJSONArray(0)
            val joined = buildString { for (k in 0 until segs.length()) append(segs.getJSONArray(k).optString(0)) }
            val parts = joined.split("\n")
            if (parts.size == chunk.size) chunk.forEachIndexed { k, l -> out += l.copy(text = parts[k].trim()) }
            else chunk.forEach { out += it }
        }
        return out
    }

    /**
     * Turns YouTube's word-timed captions into readable lines: words are joined until a pause,
     * a sentence end or ~90 characters, so lines are neither single words nor giant blocks,
     * and every line starts exactly when its first word is spoken.
     */
    fun parseJson3(json: String): List<TranscriptLine> {
        val events = org.json.JSONObject(json).optJSONArray("events") ?: return emptyList()
        data class Unit(val t: Long, val text: String)
        val units = ArrayList<Unit>()
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val segs = e.optJSONArray("segs") ?: continue
            val t0 = e.optLong("tStartMs")
            for (k in 0 until segs.length()) {
                val sg = segs.getJSONObject(k)
                val txt = sg.optString("utf8").replace("\n", " ")
                if (txt.isBlank()) continue
                units += Unit(t0 + sg.optLong("tOffsetMs", 0), txt)
            }
        }
        units.sortBy { it.t }
        val out = ArrayList<TranscriptLine>()
        val sb = StringBuilder(); var start = -1L; var last = 0L
        fun flush(next: Long) {
            val text = sb.toString().replace(Regex("\\s+"), " ").trim()
            if (text.isNotEmpty()) out += TranscriptLine(start, next.coerceAtLeast(start + 500), text)
            sb.clear(); start = -1
        }
        for (u in units) {
            val piece = u.text
            val gap = u.t - last
            val endsSentence = sb.trimEnd().lastOrNull()?.let { it in ".?!。？！" } == true
            if (sb.isNotEmpty() && (gap > 1800 || (endsSentence && sb.length > 30) || sb.length + piece.length > 72)) flush(u.t)
            if (start < 0) start = u.t
            if (sb.isNotEmpty() && !piece.startsWith(" ") && !sb.endsWith(" ")) sb.append(' ')
            sb.append(piece); last = u.t
        }
        flush(last + 2500)
        // each line ends where the next begins
        return out.mapIndexed { i, l -> if (i + 1 < out.size) l.copy(endMs = out[i + 1].startMs) else l }
    }

    private val timeRe = Regex("""(\d+:)?(\d{2}):(\d{2})\.(\d{3})\s+-->\s+(\d+:)?(\d{2}):(\d{2})\.(\d{3})""")
    private fun ms(h: String?, m: String, s: String, f: String) =
        ((h?.trimEnd(':')?.toLongOrNull() ?: 0) * 3600_000) + m.toLong() * 60_000 + s.toLong() * 1000 + f.toLong()

    fun parseVtt(vtt: String): List<TranscriptLine> {
        val out = ArrayList<TranscriptLine>()
        val lines = vtt.replace("\r", "").split("\n")
        var i = 0
        var last = ""
        while (i < lines.size) {
            val m = timeRe.find(lines[i])
            if (m == null) { i++; continue }
            val g = m.groupValues
            val start = ms(g[1].ifEmpty { null }, g[2], g[3], g[4])
            val end = ms(g[5].ifEmpty { null }, g[6], g[7], g[8])
            i++
            val textLines = ArrayList<String>()
            while (i < lines.size && lines[i].isNotBlank()) { textLines += lines[i]; i++ }
            val cleaned = textLines.map { it.replace(Regex("<[^>]+>"), "").replace("&amp;", "&")
                .replace("&gt;", ">").replace("&lt;", "<").replace("&#39;", "'").replace("&quot;", "\"").trim() }
                .filter { it.isNotEmpty() }
            // auto captions repeat the previous line on top: keep only genuinely new text
            val fresh = cleaned.filter { it != last }.joinToString(" ").trim()
            if (fresh.isNotEmpty() && end - start > 20) {
                out += TranscriptLine(start, end, fresh)
                last = cleaned.lastOrNull() ?: last
            }
        }
        return out
    }

    // ---------------- key moments ----------------
    /** Chapters → timestamps written in the description → Claude's moments → an outline built from the transcript. */
    fun keyMoments(info: StreamInfo, transcript: List<TranscriptLine>): List<KeyMoment> {
        val chapters = info.streamSegments.map { KeyMoment(it.startTimeSeconds.toLong(), it.title, "Chapters") }
        if (chapters.size >= 2) return chapters
        descriptionTimestamps(info.description?.content ?: "").takeIf { it.size >= 3 }?.let { return it }
        val ai = Store.aiMoments(normalize(info.url))
        if (ai.isNotEmpty()) return ai
        return autoMoments(transcript, info.duration)
    }

    /** Lines like "3:15 Why index funds win" or "01:02:03 - Q&A" in the description. */
    fun descriptionTimestamps(desc: String): List<KeyMoment> {
        val text = desc.replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "")
        val re = Regex("""^\W*((?:\d{1,2}:)?\d{1,2}:\d{2})\W*[-–—:|]?\s*(.{2,80})$""")
        return text.lines().mapNotNull { line ->
            val m = re.find(line.trim()) ?: return@mapNotNull null
            val parts = m.groupValues[1].split(":").map { it.toLong() }
            val sec = parts.fold(0L) { acc, v -> acc * 60 + v }
            KeyMoment(sec, m.groupValues[2].trim(), "Description")
        }.distinctBy { it.startSec }.sortedBy { it.startSec }
    }

    private val stop = ("a an the and or but if then so of to in on at for with from by is are was were be been " +
        "it its this that these those i you he she we they me my your our their them his her us do does did " +
        "not no yes just like really very can could would should will going gonna get got have has had what " +
        "which who when where why how there here all some any more most about up down out over into than also " +
        "one two know think right okay ok um uh yeah well now let's lets i'm it's that's don't you're we're " +
        "because actually thing things way want see go make say said time i've you've we've they're there's " +
        "lot little bit kind sort mean guys today video gonna wanna yeah oh even still much many back first " +
        "something someone everything people really pretty basically literally another look need take come " +
        "between different second seconds minute minutes number numbers point every each same other using used " +
        "called means whole great good better start part while around together shown show fires makes made").split(" ").toSet()

    /**
     * Outline from the transcript: splits where the vocabulary changes most (topic shifts),
     * then names each part by its most characteristic phrase, e.g. "Index funds", "Emergency fund".
     */
    fun autoMoments(t: List<TranscriptLine>, durationSec: Long): List<KeyMoment> {
        if (t.size < 12 || durationSec < 150) return emptyList()
        // 30-second blocks of words
        val blockMs = 30_000L
        val nBlocks = (durationSec * 1000 / blockMs + 1).toInt()
        val blocks = Array(nBlocks) { ArrayList<String>() }
        t.forEach { l -> blocks[(l.startMs / blockMs).toInt().coerceIn(0, nBlocks - 1)] += tokens(l.text) }
        fun vec(r: IntRange): Map<String, Int> = r.flatMap { blocks.getOrElse(it) { arrayListOf() } }.groupingBy { it }.eachCount()
        fun cos(a: Map<String, Int>, b: Map<String, Int>): Double {
            val dot = a.entries.sumOf { (k, v) -> v * (b[k] ?: 0) }.toDouble()
            val na = kotlin.math.sqrt(a.values.sumOf { it * it }.toDouble()); val nb = kotlin.math.sqrt(b.values.sumOf { it * it }.toDouble())
            return if (na == 0.0 || nb == 0.0) 0.0 else dot / (na * nb)
        }
        // similarity across each gap, comparing ~1.5 minutes either side
        val gaps = (1 until nBlocks).map { g -> g to cos(vec((g - 3).coerceAtLeast(0) until g), vec(g until (g + 3).coerceAtMost(nBlocks))) }
        val want = (durationSec / 180).toInt().coerceIn(2, 9)
        val minGap = 3 // blocks = 90 s
        val cuts = ArrayList<Int>()
        for ((g, _) in gaps.sortedBy { it.second }) {
            if (g < 2 || g > nBlocks - 2) continue
            if (cuts.all { kotlin.math.abs(it - g) >= minGap }) cuts += g
            if (cuts.size >= want) break
        }
        val bounds = (listOf(0) + cuts.sorted() + listOf(nBlocks))
        val segs = bounds.zipWithNext().map { (a, b) -> a until b }
        // phrase statistics across segments
        fun phrases(r: IntRange): List<String> = t.filter { (it.startMs / blockMs).toInt() in r }.flatMap { line ->
            val tk = tokens(line.text); tk + tk.zipWithNext { x, y -> "$x $y" }
        }
        val segPhrases = segs.map(::phrases)
        val df = HashMap<String, Int>(); segPhrases.forEach { ps -> ps.toSet().forEach { df[it] = (df[it] ?: 0) + 1 } }
        val used = HashSet<String>()
        return segs.mapIndexed { i, r ->
            val tf = segPhrases[i].groupingBy { it }.eachCount()
            fun score(w: String): Double {
                val n = tf[w] ?: 0
                if (w.contains(' ') && n < 2) return 0.0
                return n * (if (w.contains(' ')) 3.0 else 1.0) * ln(1.0 + segs.size.toDouble() / (df[w] ?: 1))
            }
            val best = tf.keys.filter { it !in used && (tf[it] ?: 0) >= 2 }.maxByOrNull(::score)
            if (best != null) used += best
            val start = t.firstOrNull { (it.startMs / blockMs).toInt() >= r.first }?.startMs ?: (r.first * blockMs)
            val title = when {
                i == 0 && start < 20_000 && best == null -> "Introduction"
                best != null -> best.replaceFirstChar(Char::uppercase)
                else -> t.firstOrNull { it.startMs >= start }?.text?.split(" ")?.take(6)?.joinToString(" ") ?: "Part ${i + 1}"
            }
            KeyMoment(start / 1000, title, "Auto")
        }.distinctBy { it.startSec }
    }

    private fun tokens(s: String) = s.lowercase().split(Regex("[^\\p{L}0-9']+")).filter { it.length > 3 && it !in stop && !it.all(Char::isDigit) }

    // ---------------- frames (lets Claude "see" the video) ----------------
    /**
     * Returns JPEG frames at the given times. First tries real decoded frames (480p/360p H.264 stream,
     * ~640px wide); falls back to YouTube's small storyboard sprites if that fails.
     */
    suspend fun frames(info: StreamInfo, timesMs: List<Long>): List<Pair<Long, ByteArray>> = io {
        val real = runCatching { realFrames(info, timesMs) }.getOrDefault(emptyList())
        if (real.size >= (timesMs.size + 1) / 2) real else storyboardFrames(info, timesMs)
    }

    private fun realFrames(info: StreamInfo, timesMs: List<Long>): List<Pair<Long, ByteArray>> {
        val v = info.videoOnlyStreams.filter { it.isUrl && (it.codec ?: "").startsWith("avc") && it.height in 240..480 }
            .maxByOrNull { it.height } ?: return emptyList()
        val mmr = android.media.MediaMetadataRetriever()
        try {
            mmr.setDataSource(v.content, mapOf("User-Agent" to Downloader.USER_AGENT))
            return timesMs.mapNotNull { t ->
                val bmp = (if (android.os.Build.VERSION.SDK_INT >= 27)
                    mmr.getScaledFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 360)
                else mmr.getFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)) ?: return@mapNotNull null
                val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                t to out.toByteArray()
            }
        } finally { runCatching { mmr.release() } }
    }

    private fun storyboardFrames(info: StreamInfo, timesMs: List<Long>): List<Pair<Long, ByteArray>> {
        val fs = info.previewFrames.maxByOrNull { it.frameWidth } ?: return emptyList()
        val pages = HashMap<Int, Bitmap?>()
        return timesMs.mapNotNull { t ->
            val b = fs.getFrameBoundsAt(t)   // [page, left, top, right, bottom]
            val page = pages.getOrPut(b[0]) {
                runCatching { Downloader.instance.getBytes(fs.urls[b[0]]).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
            } ?: return@mapNotNull null
            val w = (b[3] - b[1]).coerceAtMost(page.width - b[1]); val h = (b[4] - b[2]).coerceAtMost(page.height - b[2])
            if (w <= 0 || h <= 0) return@mapNotNull null
            val crop = Bitmap.createBitmap(page, b[1], b[2], w, h)
            val out = ByteArrayOutputStream(); crop.compress(Bitmap.CompressFormat.JPEG, 88, out)
            t to out.toByteArray()
        }
    }

    suspend fun thumbnailJpeg(info: StreamInfo): ByteArray? = io {
        val url = bestImage(info.thumbnails) ?: return@io null
        runCatching { Downloader.instance.getBytes(url) }.getOrNull()
    }

    // ---------------- SponsorBlock ----------------
    suspend fun sponsorSegments(url: String): List<SponsorSegment> = io {
        val id = videoId(url) ?: return@io emptyList()
        runCatching {
            val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
            val cats = "[\"sponsor\",\"selfpromo\"]"
            val body = String(Downloader.instance.getBytes(
                "https://sponsor.ajay.app/api/skipSegments/${hash.take(4)}?categories=" + java.net.URLEncoder.encode(cats, "UTF-8")))
            val arr = JSONArray(body)
            (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.getString("videoID") == id }
                ?.getJSONArray("segments")?.let { segs ->
                    (0 until segs.length()).map { segs.getJSONObject(it) }
                        .filter { o -> o.optString("actionType", "skip") == "skip" && o.optInt("votes", 0) >= 0 }
                        .map { o ->
                        val s = o.getJSONArray("segment")
                        SponsorSegment((s.getDouble(0) * 1000).toLong(), (s.getDouble(1) * 1000).toLong(), o.getString("category"))
                    }
                } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
}
