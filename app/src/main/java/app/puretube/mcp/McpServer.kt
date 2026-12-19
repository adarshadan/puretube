package app.puretube.mcp

import android.util.Base64
import app.puretube.data.ChannelItem
import app.puretube.data.KeyMoment
import app.puretube.data.Store
import app.puretube.data.TranscriptLine
import app.puretube.data.VideoItem
import app.puretube.data.Yt
import app.puretube.data.formatCount
import app.puretube.data.formatDuration
import app.puretube.data.fullDate
import app.puretube.player.PlayerHolder
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A small MCP server (Streamable HTTP transport, JSON responses) built into the app.
 * Claude connects to http://<phone-ip>:<port>/mcp with the access token, and can then
 * search, read transcripts, look at frames, write key moments, and drive the phone's player.
 */
class McpServer(port: Int, private val token: () -> String = { Store.mcpToken }) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.uri.trimEnd('/') != "/mcp") {
            // only the root answers; discovery probes (e.g. /.well-known/...) get a clean 404 so clients don't expect OAuth
            return if (session.uri == "/" || session.uri.isEmpty()) text(Response.Status.OK, "PureTube MCP server is running. Endpoint: /mcp")
                else newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
        // Always drain the body first so keep-alive connections stay in sync.
        val body = readBody(session)
        if (!authorized(session)) return text(Response.Status.UNAUTHORIZED, "Missing or wrong access token")
        return when (session.method) {
            Method.POST -> handlePost(body)
            Method.DELETE -> text(Response.Status.OK, "")
            else -> newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, "text/plain", "Use POST").apply {
                addHeader("Allow", "POST, DELETE")
            }
        }
    }

    private fun authorized(s: IHTTPSession): Boolean {
        val header = s.headers["authorization"]?.removePrefix("Bearer ")?.trim()
        val query = s.parameters["token"]?.firstOrNull()
        val t = token(); return header == t || query == t
    }

    private fun readBody(session: IHTTPSession): String {
        val len = session.headers["content-length"]?.toIntOrNull() ?: 0
        val buf = ByteArray(len)
        var read = 0
        while (read < len) { val r = session.inputStream.read(buf, read, len - read); if (r < 0) break; read += r }
        return String(buf, 0, read).trim()
    }

    private fun handlePost(body: String): Response {
        return try {
            if (body.startsWith("[")) {
                val arr = JSONArray(body)
                val out = JSONArray()
                for (i in 0 until arr.length()) handle(arr.getJSONObject(i))?.let { out.put(it) }
                if (out.length() == 0) accepted() else json(out.toString())
            } else {
                val msg = JSONObject(body)
                val res = handle(msg) ?: return accepted()
                json(res.toString()).also {
                    if (msg.optString("method") == "initialize") it.addHeader("Mcp-Session-Id", UUID.randomUUID().toString())
                }
            }
        } catch (e: Exception) {
            json(JSONObject().put("jsonrpc", "2.0").put("id", JSONObject.NULL)
                .put("error", JSONObject().put("code", -32700).put("message", "Parse error: ${e.message}")).toString())
        }
    }

    /** Returns a response object, or null for notifications. */
    private fun handle(msg: JSONObject): JSONObject? {
        if (!msg.has("id")) return null
        val id = msg.get("id")
        val params = msg.optJSONObject("params") ?: JSONObject()
        fun ok(r: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", r)
        fun err(code: Int, m: String) = JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("error", JSONObject().put("code", code).put("message", m))
        return when (msg.optString("method")) {
            "initialize" -> {
                val asked = params.optString("protocolVersion")
                val v = if (asked in listOf("2025-06-18", "2025-03-26", "2024-11-05")) asked else "2025-03-26"
                ok(JSONObject().put("protocolVersion", v)
                    .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                    .put("serverInfo", JSONObject().put("name", "puretube").put("version", app.puretube.BuildConfig.VERSION_NAME))
                    .put("instructions", "PureTube is the user's personal ad-free, Shorts-free YouTube app on their phone. " +
                        "Use watch_video to actually look at a video (frames + transcript). Use save_key_moments to add " +
                        "timestamped highlights that appear inside the app. play_on_phone and control_playback drive the phone."))
            }
            "ping" -> ok(JSONObject())
            "tools/list" -> ok(JSONObject().put("tools", Tools.list()))
            "tools/call" -> {
                val name = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val result = try {
                    runBlocking { Tools.call(name, args) }
                } catch (e: Exception) {
                    JSONObject().put("isError", true).put("content",
                        JSONArray().put(textItem("Error: ${e.message ?: e.javaClass.simpleName}")))
                }
                ok(result)
            }
            else -> err(-32601, "Method not found")
        }
    }

    private fun json(s: String) = newFixedLengthResponse(Response.Status.OK, "application/json", s)
    private fun accepted() = newFixedLengthResponse(Response.Status.ACCEPTED, "application/json", "")
    private fun text(st: Response.Status, s: String) = newFixedLengthResponse(st, "text/plain", s)

    companion object {
        fun textItem(t: String) = JSONObject().put("type", "text").put("text", t)
        fun imageItem(b: ByteArray) = JSONObject().put("type", "image").put("mimeType", "image/jpeg")
            .put("data", Base64.encodeToString(b, Base64.NO_WRAP))
    }
}

/** Tool definitions and implementations. */
private object Tools {
    private fun schema(props: JSONObject, required: List<String> = emptyList()) =
        JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required))
    private fun p(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)
    private fun tool(name: String, desc: String, s: JSONObject) =
        JSONObject().put("name", name).put("description", desc).put("inputSchema", s)

    fun list(): JSONArray = JSONArray()
        .put(tool("search_videos", "Search YouTube (no ads, Shorts removed). Returns videos and/or channels with URLs.",
            schema(JSONObject().put("query", p("string", "Search text"))
                .put("type", JSONObject().put("type", "string").put("enum", JSONArray(listOf("all", "videos", "channels"))))
                .put("max", p("integer", "Max results, default 15")), listOf("query"))))
        .put(tool("get_video_details", "Title, channel, duration, views, likes, upload date, full description, chapters, qualities and caption languages.",
            schema(JSONObject().put("url", p("string", "Video URL or 11-char ID")), listOf("url"))))
        .put(tool("get_transcript", "Full transcript of a video with timestamps.",
            schema(JSONObject().put("url", p("string", "Video URL or ID"))
                .put("language", p("string", "Language code like 'en' or 'hi' (optional)"))
                .put("timestamps", p("boolean", "Include [mm:ss] timestamps, default true"))
                .put("translate_to_english", p("boolean", "Machine-translate the captions into English")), listOf("url"))))
        .put(tool("watch_video", "Watch a video: returns evenly spaced frames (images) with the words being spoken at each moment, plus metadata. Use start/end to zoom in on a section.",
            schema(JSONObject().put("url", p("string", "Video URL or ID"))
                .put("frames", p("integer", "Number of frames, default 12, max 40"))
                .put("start_seconds", p("number", "Optional start of the section"))
                .put("end_seconds", p("number", "Optional end of the section")), listOf("url"))))
        .put(tool("get_frames_at", "Get frames at exact timestamps (seconds).",
            schema(JSONObject().put("url", p("string", "Video URL or ID"))
                .put("timestamps", JSONObject().put("type", "array").put("items", JSONObject().put("type", "number"))), listOf("url", "timestamps"))))
        .put(tool("save_key_moments", "Save timestamped key moments for a video. They appear in the app's Key moments panel and as markers on the progress bar.",
            schema(JSONObject().put("url", p("string", "Video URL or ID"))
                .put("moments", JSONObject().put("type", "array").put("items", schema(
                    JSONObject().put("seconds", p("number", "Start time")).put("title", p("string", "Short label")), listOf("seconds", "title")))),
                listOf("url", "moments"))))
        .put(tool("get_subscription_feed", "Latest uploads from subscribed channels, newest first (Claude's Agent profile by default, or the user's).",
            schema(JSONObject().put("max", p("integer", "Max videos, default 30")).put("whose", JSONObject().put("type", "string").put("enum", JSONArray(listOf("agent", "user"))).put("description", "agent = Claude's own profile (default), user = the user's subscriptions")))))
        .put(tool("list_subscriptions", "Subscribed channels (Claude's Agent profile by default, or the user's).", schema(JSONObject().put("whose", JSONObject().put("type", "string").put("enum", JSONArray(listOf("agent", "user"))).put("description", "agent = Claude's own profile (default), user = the user's subscriptions")))))
        .put(tool("get_channel_videos", "Recent videos from a channel (no Shorts).",
            schema(JSONObject().put("channel_url", p("string", "Channel URL")).put("max", p("integer", "Default 20")), listOf("channel_url"))))
        .put(tool("subscribe_channel", "Subscribe to a channel in Claude's own Agent profile inside the app.",
            schema(JSONObject().put("channel_url", p("string", "Channel URL")), listOf("channel_url"))))
        .put(tool("now_playing", "What is playing on the phone right now, the position, and what is being said at that moment.", schema(JSONObject())))
        .put(tool("play_on_phone", "Start playing a video on the user's phone.",
            schema(JSONObject().put("url", p("string", "Video URL or ID")).put("start_seconds", p("number", "Optional start")), listOf("url"))))
        .put(tool("control_playback", "Control the phone's player.",
            schema(JSONObject().put("action", JSONObject().put("type", "string")
                .put("enum", JSONArray(listOf("play", "pause", "seek", "forward", "back", "speed", "stop"))))
                .put("value", p("number", "Seconds for seek/forward/back, or rate for speed")), listOf("action"))))

    private fun url(a: JSONObject, key: String = "url"): String {
        val raw = a.getString(key).trim()
        return if (raw.length == 11 && !raw.contains('/') && !raw.contains('.')) "https://www.youtube.com/watch?v=$raw" else raw
    }

    private fun ts(ms: Long) = formatDuration(ms / 1000).ifEmpty { "0:00" }
    private fun ok(vararg items: JSONObject) = JSONObject().put("content", JSONArray(items.toList()))
    private fun textResult(t: String) = ok(McpServer.textItem(t))

    private fun videoLine(v: VideoItem) = buildString {
        append("• ").append(v.title).append(" — ").append(v.channel)
        if (v.durationSec > 0) append(" [").append(formatDuration(v.durationSec)).append("]")
        if (v.views >= 0) append(" · ").append(formatCount(v.views)).append(" views")
        v.fullDate()?.let { append(" · ").append(it) }
        append("\n  ").append(v.url)
    }

    suspend fun call(name: String, a: JSONObject): JSONObject = when (name) {
        "search_videos" -> {
            val page = Yt.search(a.getString("query"), a.optString("type", "all").ifEmpty { "all" })
            val max = a.optInt("max", 15)
            val lines = page.items.take(max).map {
                when (it) {
                    is VideoItem -> videoLine(it)
                    is ChannelItem -> "• [Channel] ${it.name}" + (if (it.subscribers > 0) " · ${formatCount(it.subscribers)} subscribers" else "") + "\n  ${it.url}"
                    else -> ""
                }
            }
            textResult(if (lines.isEmpty()) "No results." else lines.joinToString("\n"))
        }
        "get_video_details" -> {
            val inf = Yt.stream(url(a))
            val chapters = inf.streamSegments.joinToString("\n") { "  ${ts(it.startTimeSeconds * 1000L)} ${it.title}" }
            val subs = inf.subtitles.map { it.languageTag + if (it.isAutoGenerated) "(auto)" else "" }.distinct()
            textResult(buildString {
                appendLine("Title: ${inf.name}")
                appendLine("Channel: ${inf.uploaderName} (${inf.uploaderUrl})")
                appendLine("Duration: ${formatDuration(inf.duration)} · Views: ${formatCount(inf.viewCount)} · Likes: ${formatCount(inf.likeCount)}")
                appendLine("Uploaded: ${inf.textualUploadDate ?: inf.uploadDate?.offsetDateTime()?.toLocalDate()}")
                appendLine("Qualities: " + inf.videoOnlyStreams.map { it.height }.distinct().sortedDescending().joinToString { "${it}p" })
                appendLine("Captions: " + subs.joinToString().ifEmpty { "none" })
                if (chapters.isNotEmpty()) appendLine("Chapters:\n$chapters")
                appendLine("Description:\n" + (inf.description?.content ?: ""))
            })
        }
        "get_transcript" -> {
            val inf = Yt.stream(url(a))
            val (label, lines) = Yt.transcript(inf, a.optString("language").ifEmpty { null },
                if (a.optBoolean("translate_to_english", false)) "en" else null)
            withContext(Dispatchers.Main) { Store.agentLog(Yt.infoToVideo(inf)) }
            if (lines.isEmpty()) textResult("No captions available for this video.")
            else {
                val withTs = a.optBoolean("timestamps", true)
                textResult("Transcript ($label) — ${inf.name}\n" + lines.joinToString(if (withTs) "\n" else " ") {
                    if (withTs) "[${ts(it.startMs)}] ${it.text}" else it.text
                })
            }
        }
        "watch_video" -> {
            val inf = Yt.stream(url(a))
            val durMs = inf.duration * 1000
            val start = (a.optDouble("start_seconds", 0.0) * 1000).toLong().coerceIn(0, durMs)
            val end = (if (a.has("end_seconds")) (a.getDouble("end_seconds") * 1000).toLong() else durMs).coerceIn(start + 1, durMs.coerceAtLeast(start + 1))
            val n = a.optInt("frames", 12).coerceIn(1, 40)
            val step = (end - start) / n
            val times = (0 until n).map { start + step / 2 + it * step }
            val (_, lines) = runCatching { Yt.transcript(inf) }.getOrDefault(null to emptyList())
            val frames = Yt.frames(inf, times)
            withContext(Dispatchers.Main) { Store.agentLog(Yt.infoToVideo(inf)) }
            val items = ArrayList<JSONObject>()
            items += McpServer.textItem(buildString {
                appendLine("Watching: ${inf.name} — ${inf.uploaderName} (${formatDuration(inf.duration)})")
                appendLine("Section ${ts(start)}–${ts(end)}, ${frames.size} frames. Each frame is followed by what is said around it.")
                if (frames.isEmpty()) appendLine("(No storyboard frames available; transcript only.)")
            })
            if (frames.isEmpty()) {
                Yt.thumbnailJpeg(inf)?.let { items += McpServer.imageItem(it) }
                items += McpServer.textItem(spoken(lines, start, end))
            } else frames.forEachIndexed { i, (t, jpg) ->
                val from = if (i == 0) start else t - step / 2
                val to = if (i == frames.lastIndex) end else t + step / 2
                items += McpServer.textItem("Frame at ${ts(t)}. Said ${ts(from)}–${ts(to)}: " + spoken(lines, from, to).ifEmpty { "(no speech)" })
                items += McpServer.imageItem(jpg)
            }
            JSONObject().put("content", JSONArray(items))
        }
        "get_frames_at" -> {
            val inf = Yt.stream(url(a))
            val arr = a.getJSONArray("timestamps")
            val times = (0 until arr.length()).map { (arr.getDouble(it) * 1000).toLong() }
            val frames = Yt.frames(inf, times)
            val items = ArrayList<JSONObject>()
            frames.forEach { (t, jpg) -> items += McpServer.textItem("Frame at ${ts(t)}"); items += McpServer.imageItem(jpg) }
            if (items.isEmpty()) items += McpServer.textItem("No storyboard frames available for this video.")
            JSONObject().put("content", JSONArray(items))
        }
        "save_key_moments" -> {
            val u = Yt.normalize(url(a))
            val arr = a.getJSONArray("moments")
            val list = (0 until arr.length()).map { arr.getJSONObject(it) }
                .map { KeyMoment(it.getDouble("seconds").toLong(), it.getString("title"), "Claude") }.sortedBy { it.startSec }
            Store.saveAiMoments(u, list)
            withContext(Dispatchers.Main) {
                if (PlayerHolder.current.value?.url == u) PlayerHolder.refreshMoments()
            }
            textResult("Saved ${list.size} key moments. They now show in the app for this video.")
        }
        "get_subscription_feed" -> {
            val who = a.optString("whose", "agent")
            val subs = if (who == "user") Store.personalSubscriptions() else Store.agentSubscriptions()
            val feed = Yt.feed(subs).take(a.optInt("max", 30))
            textResult(if (feed.isEmpty()) "No subscriptions yet, or nothing new." else feed.joinToString("\n") { videoLine(it) })
        }
        "list_subscriptions" -> textResult((if (a.optString("whose", "agent") == "user") Store.personalSubscriptions() else Store.agentSubscriptions()).joinToString("\n") { "• ${it.name}\n  ${it.url}" }.ifEmpty { "No subscriptions yet." })
        "get_channel_videos" -> {
            val ch = Yt.channel(a.getString("channel_url"))
            textResult("${ch.channel.name}\n" + ch.videos.take(a.optInt("max", 20)).joinToString("\n") { videoLine(it) })
        }
        "subscribe_channel" -> {
            val ch = Yt.channel(a.getString("channel_url")).channel
            withContext(Dispatchers.Main) { Store.agentSubscribe(ch) }
            textResult("Subscribed to ${ch.name} in the Agent profile.")
        }
        "now_playing" -> withContext(Dispatchers.Main) {
            val v = PlayerHolder.current.value
            if (v == null) textResult("Nothing is playing.")
            else {
                val p = PlayerHolder.player
                val pos = p.currentPosition
                val around = spoken(PlayerHolder.transcript.value, pos - 15_000, pos + 15_000)
                textResult(buildString {
                    appendLine("${if (p.isPlaying) "Playing" else "Paused"}: ${v.title} — ${v.channel}")
                    appendLine("Position ${ts(pos)} / ${ts(p.duration.coerceAtLeast(0))} · Quality ${PlayerHolder.selected.value?.label ?: "auto"} · Speed ${p.playbackParameters.speed}x")
                    appendLine(v.url)
                    if (around.isNotEmpty()) appendLine("Being said now: $around")
                })
            }
        }
        "play_on_phone" -> {
            val u = url(a)
            val start = if (a.has("start_seconds")) (a.getDouble("start_seconds") * 1000).toLong() else -1L
            withContext(Dispatchers.Main) { PlayerHolder.play(u, start) }
            textResult("Started on the phone.")
        }
        "control_playback" -> withContext(Dispatchers.Main) {
            val p = PlayerHolder.player
            val v = a.optDouble("value", 10.0)
            when (a.getString("action")) {
                "play" -> p.play()
                "pause" -> p.pause()
                "seek" -> p.seekTo((v * 1000).toLong())
                "forward" -> p.seekTo(p.currentPosition + (v * 1000).toLong())
                "back" -> p.seekTo((p.currentPosition - (v * 1000).toLong()).coerceAtLeast(0))
                "speed" -> PlayerHolder.setSpeed(v.toFloat())
                "stop" -> PlayerHolder.stop()
            }
            textResult("Done. Position ${ts(p.currentPosition)}.")
        }
        else -> JSONObject().put("isError", true).put("content", JSONArray().put(McpServer.textItem("Unknown tool $name")))
    }

    private fun spoken(lines: List<TranscriptLine>, from: Long, to: Long) =
        lines.filter { it.endMs > from && it.startMs < to }.joinToString(" ") { it.text }.take(1200)
}
