package app.puretube.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/** Local-only storage: subscriptions, history, resume positions, AI moments and settings. */
object Store {
    private lateinit var prefs: SharedPreferences

    /** A local account. "personal" is the first one; more can be added (e.g. a second Google account). */
    data class Account(val id: String, val name: String, val signedIn: Boolean = false, val cookies: String? = null)

    private val _accounts = MutableStateFlow(listOf(Account("personal", "You")))
    val accounts: StateFlow<List<Account>> = _accounts

    /** Current profile: an account id, "incognito" (nothing recorded) or "agent" (Claude's own space). */
    private val _profile = MutableStateFlow("personal")
    val profile: StateFlow<String> = _profile
    val incognito get() = _profile.value == "incognito"
    /** The account incognito borrows subscriptions from, and the one new sign-ins attach to. */
    var lastAccount: String = "personal"; private set
    private fun bucket(p: String) = when (p) { "incognito" -> lastAccount; else -> p }
    fun currentAccount(): Account? = _accounts.value.firstOrNull { it.id == bucket(_profile.value) }

    private fun saveAccounts(l: List<Account>) {
        _accounts.value = l
        prefs.edit().putString("accounts", JSONArray().apply {
            l.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("in", it.signedIn).put("ck", it.cookies ?: "")) }
        }.toString()).apply()
    }
    private fun loadAccounts() {
        val raw = prefs.getString("accounts", null)
        _accounts.value = if (raw == null) listOf(Account("personal", "You", prefs.getBoolean("signed_in", false)))
        else runCatching {
            val a = JSONArray(raw); (0 until a.length()).map { a.getJSONObject(it) }
                .map { Account(it.getString("id"), it.getString("name"), it.optBoolean("in"), it.optString("ck").ifEmpty { null }) }
        }.getOrDefault(listOf(Account("personal", "You")))
    }
    fun addAccount(name: String): Account {
        val a = Account("acct_" + System.currentTimeMillis(), name)
        saveAccounts(_accounts.value + a); return a
    }
    fun renameAccount(id: String, name: String) = saveAccounts(_accounts.value.map { if (it.id == id) it.copy(name = name) else it })
    fun markSignedIn(id: String, cookies: String?, name: String? = null) =
        saveAccounts(_accounts.value.map { if (it.id == id) it.copy(signedIn = true, cookies = cookies, name = name?.takeIf { n -> n.isNotBlank() } ?: it.name) else it })
    fun signOut(id: String) = saveAccounts(_accounts.value.map { if (it.id == id) it.copy(signedIn = false, cookies = null) else it })
    /** Removes an account and everything stored for it. The first account can only be cleared, not removed. */
    fun removeAccount(id: String) {
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("$id:") || (id == "personal" && it in listOf("subs", "history", "playlists", "liked", "later")) }.forEach { e.remove(it) }
        e.apply()
        if (id == "personal") saveAccounts(_accounts.value.map { if (it.id == id) Account("personal", "You") else it })
        else saveAccounts(_accounts.value.filterNot { it.id == id })
        if (bucket(_profile.value) == id) setProfile("personal") else reload()
    }

    private val _subs = MutableStateFlow<List<ChannelItem>>(emptyList())
    val subscriptions: StateFlow<List<ChannelItem>> = _subs
    private val _history = MutableStateFlow<List<VideoItem>>(emptyList())
    val history: StateFlow<List<VideoItem>> = _history

    fun setProfile(p: String) {
        if (p != "incognito" && p != "agent") { lastAccount = p; prefs.edit().putString("last_account", p).apply() }
        _profile.value = p
        prefs.edit().putString("profile", if (p == "incognito") lastAccount else p).apply()
        reload()
    }
    private fun reload() {
        val b = bucket(_profile.value)
        _subs.value = readChannels(prefs.getString(key("subs", b), "[]")!!)
        _history.value = if (incognito) emptyList() else readVideos(prefs.getString(key("history", b), "[]")!!)
        loadPlaylists()
        _liked.value = readVideos(prefs.getString(key("liked", b), "[]")!!)
        _later.value = readVideos(prefs.getString(key("later", b), "[]")!!)
        _noted.value = readVideos(prefs.getString(key("noted", b), "[]")!!)
        loadMine()
    }

    // ---------- liked videos & watch later (per account; incognito can still like into the borrowed account) ----------
    private val _liked = MutableStateFlow<List<VideoItem>>(emptyList())
    val liked: StateFlow<List<VideoItem>> = _liked
    private val _later = MutableStateFlow<List<VideoItem>>(emptyList())
    val later: StateFlow<List<VideoItem>> = _later
    fun isLiked(url: String) = _liked.value.any { it.url == url }
    fun isLater(url: String) = _later.value.any { it.url == url }
    fun toggleLike(v: VideoItem) {
        val l = if (isLiked(v.url)) _liked.value.filterNot { it.url == v.url } else listOf(v) + _liked.value
        _liked.value = l; prefs.edit().putString(key("liked", bucket(_profile.value)), writeVideos(l)).apply()
    }
    fun toggleLater(v: VideoItem) {
        val l = if (isLater(v.url)) _later.value.filterNot { it.url == v.url } else _later.value + v
        _later.value = l; prefs.edit().putString(key("later", bucket(_profile.value)), writeVideos(l)).apply()
    }
    private fun key(k: String, b: String) = if (b == "personal") k else "$b:$k"

    // Agent-space helpers used by the MCP server regardless of the phone's current profile
    fun agentSubscriptions(): List<ChannelItem> = readChannels(prefs.getString(key("subs", "agent"), "[]")!!)
    fun agentSubscribe(c: ChannelItem) {
        val l = agentSubscriptions(); if (l.any { sameChannel(it.url, c.url) }) return
        writeSubs("agent", l + c)
    }
    fun agentLog(v: VideoItem) {
        val l = readVideos(prefs.getString(key("history", "agent"), "[]")!!)
        writeHistory("agent", listOf(v) + l.filterNot { it.url == v.url })
    }
    fun personalSubscriptions(): List<ChannelItem> = readChannels(prefs.getString("subs", "[]")!!)

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("puretube", Context.MODE_PRIVATE)
        loadAccounts()
        lastAccount = prefs.getString("last_account", "personal")!!.takeIf { id -> _accounts.value.any { it.id == id } } ?: "personal"
        _profile.value = prefs.getString("profile", lastAccount)!!.let { p ->
            if (p == "agent" || _accounts.value.any { it.id == p }) p else lastAccount }
        reload()
        if (prefs.getString("mcp_token", null) == null) {
            val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
            prefs.edit().putString("mcp_token", bytes.joinToString("") { "%02x".format(it) }).apply()
        }
    }

    // ---------- settings ----------
    var preferredHeight: Int
        get() = prefs.getInt("pref_height", 1080)
        set(v) = prefs.edit().putInt("pref_height", v).apply()
    var mobileHeight: Int
        get() = prefs.getInt("mobile_height", 720)
        set(v) = prefs.edit().putInt("mobile_height", v).apply()
    var sponsorBlock: Boolean
        get() = prefs.getBoolean("sponsorblock2", false)
        set(v) = prefs.edit().putBoolean("sponsorblock2", v).apply()
    /** Hi-Fi audio: best audio stream always, high-resolution (float) output, no processing. */
    var hifiAudio: Boolean
        get() = prefs.getBoolean("hifi_audio", false)
        set(v) = prefs.edit().putBoolean("hifi_audio", v).apply()
    /** Hi-Fi video: highest resolution and frame rate on any network, most efficient codec, bigger buffer. */
    var hifiVideo: Boolean
        get() = prefs.getBoolean("hifi_video", false)
        set(v) = prefs.edit().putBoolean("hifi_video", v).apply()
    /** "smooth" = prefer 60 fps streams + fastest screen rate; "match" = screen rate fits the video (no judder); "battery" = 30 fps, 60 Hz. */
    var fpsMode: String
        get() = prefs.getString("fps_mode", "smooth")!!
        set(v) = prefs.edit().putString("fps_mode", v).apply()
    var autoRotate: Boolean
        get() = prefs.getBoolean("auto_rotate", true)
        set(v) = prefs.edit().putBoolean("auto_rotate", v).apply()
    /** "system", "dark" or "light". */
    var themeMode: String
        get() = prefs.getString("theme", "system") ?: "system"
        set(v) = prefs.edit().putString("theme", v).apply()
    var ambientMode: Boolean
        get() = prefs.getBoolean("ambient", true)
        set(v) = prefs.edit().putBoolean("ambient", v).apply()
    val signedIn: Boolean get() = currentAccount()?.signedIn == true

    /** Region (content country) and language for search results and dates; null = phone's own setting. */
    var region: String?
        get() = prefs.getString("region", null)
        set(v) = prefs.edit().putString("region", v).apply()
    var language: String?
        get() = prefs.getString("language", null)
        set(v) = prefs.edit().putString("language", v).apply()
    var mcpEnabled: Boolean
        get() = prefs.getBoolean("mcp_enabled", false)
        set(v) = prefs.edit().putBoolean("mcp_enabled", v).apply()
    /** Public access for the Claude connection (tunnel), plus an optional permanent Cloudflare tunnel. */
    var tunnelEnabled: Boolean
        get() = prefs.getBoolean("tunnel_on", false)
        set(v) = prefs.edit().putBoolean("tunnel_on", v).apply()
    var tunnelToken: String
        get() = prefs.getString("tunnel_token", "") ?: ""
        set(v) = prefs.edit().putString("tunnel_token", v.trim()).apply()
    var tunnelHost: String
        get() = prefs.getString("tunnel_host", "") ?: ""
        set(v) = prefs.edit().putString("tunnel_host", v.trim()).apply()
    var mcpPort: Int
        get() = prefs.getInt("mcp_port", 8765)
        set(v) = prefs.edit().putInt("mcp_port", v).apply()
    val mcpToken: String get() = prefs.getString("mcp_token", "")!!
    fun regenerateToken() {
        val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString("mcp_token", bytes.joinToString("") { "%02x".format(it) }).apply()
    }

    // ---------- subscriptions ----------
    fun isSubscribed(url: String) = _subs.value.any { sameChannel(it.url, url) }
    fun subscribe(c: ChannelItem) {
        if (isSubscribed(c.url)) return
        save(_subs.value + c)
    }
    /** Replaces a channel's link with its permanent one (keeps the avatar we already have). */
    @Synchronized fun fixChannel(oldUrl: String, fixed: ChannelItem) {
        val l = _subs.value
        if (l.none { sameChannel(it.url, oldUrl) }) return
        save(l.map { if (sameChannel(it.url, oldUrl)) fixed.copy(avatar = it.avatar?.takeIf { a -> a.startsWith("http") } ?: fixed.avatar, name = it.name.ifBlank { fixed.name }) else it }
            .distinctBy { it.url.trimEnd('/') })
    }
    fun unsubscribe(url: String) { save(_subs.value.filterNot { sameChannel(it.url, url) }); setNotify(url, false) }

    // ---------- new-video notifications (per profile) ----------
    private fun normCh(u: String) = u.trimEnd('/')
    fun notifyChannels(): Set<String> = prefs.getStringSet(key("notify", bucket(_profile.value)), emptySet())!!.toSet()
    fun isNotify(url: String) = normCh(url) in notifyChannels()
    fun setNotify(url: String, on: Boolean) {
        val s = notifyChannels().toMutableSet(); if (on) s += normCh(url) else s -= normCh(url)
        prefs.edit().putStringSet(key("notify", bucket(_profile.value)), s).apply()
    }
    /** Newest upload time already seen for a channel (0 = never checked). */
    fun lastSeen(url: String) = prefs.getLong(key("seen:", bucket(_profile.value)) + normCh(url), 0L)
    fun setLastSeen(url: String, ms: Long) = prefs.edit().putLong(key("seen:", bucket(_profile.value)) + normCh(url), ms).apply()
    fun addAll(list: List<ChannelItem>): Int {
        val fresh = list.filter { c -> !isSubscribed(c.url) }.distinctBy { it.url }
        save(_subs.value + fresh); return fresh.size
    }
    private fun save(list: List<ChannelItem>) = writeSubs(bucket(_profile.value), list)
    private fun writeSubs(b: String, list: List<ChannelItem>) {
        val sorted = list.sortedBy { it.name.lowercase() }
        prefs.edit().putString(key("subs", b), writeChannels(sorted)).apply()
        if (bucket(_profile.value) == b) _subs.value = sorted
    }
    private fun writeHistory(b: String, list: List<VideoItem>) {
        val l = list.take(300)
        prefs.edit().putString(key("history", b), writeVideos(l)).apply()
        if (bucket(_profile.value) == b && !incognito) _history.value = l
    }
    private fun sameChannel(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')

    // ---------- history & resume ----------
    fun addHistory(v: VideoItem) {
        if (incognito) return
        writeHistory(bucket(_profile.value), listOf(v) + _history.value.filterNot { it.url == v.url })
    }
    fun clearHistory() = writeHistory(bucket(_profile.value), emptyList())
    fun savePosition(url: String, ms: Long) {
        if (incognito) return
        prefs.edit().putLong(key("pos:", bucket(_profile.value)) + url, ms).apply()
    }
    fun position(url: String): Long = if (incognito) 0L else prefs.getLong(key("pos:", bucket(_profile.value)) + url, 0L)

    // ---------- saved playlists ----------
    private val _playlists = MutableStateFlow<List<PlaylistItem>>(emptyList())
    val playlists: StateFlow<List<PlaylistItem>> = _playlists
    private fun loadPlaylists() {
        _playlists.value = runCatching {
            val a = JSONArray(prefs.getString(key("playlists", bucket(_profile.value)), "[]"))
            (0 until a.length()).map { val o = a.getJSONObject(it)
                PlaylistItem(o.getString("url"), o.getString("name"), o.optString("thumb").ifEmpty { null }, o.optString("by").ifEmpty { null }, o.optLong("n")) }
        }.getOrDefault(emptyList())
    }
    fun isSaved(url: String) = _playlists.value.any { it.url == url }
    fun togglePlaylist(p: PlaylistItem) {
        val l = if (isSaved(p.url)) _playlists.value.filterNot { it.url == p.url } else listOf(p) + _playlists.value
        _playlists.value = l
        prefs.edit().putString(key("playlists", bucket(_profile.value)), JSONArray().apply {
            l.forEach { put(JSONObject().put("url", it.url).put("name", it.name).put("thumb", it.thumbnail ?: "").put("by", it.uploader ?: "").put("n", it.count)) }
        }.toString()).apply()
    }

    // ---------- your own playlists (per account) ----------
    data class MyPlaylist(val id: String, val name: String, val videos: List<VideoItem>)
    private val _mine = MutableStateFlow<List<MyPlaylist>>(emptyList())
    val myPlaylists: StateFlow<List<MyPlaylist>> = _mine
    private fun loadMine() {
        _mine.value = runCatching {
            val a = JSONArray(prefs.getString(key("myplaylists", bucket(_profile.value)), "[]"))
            (0 until a.length()).map { a.getJSONObject(it) }.map { MyPlaylist(it.getString("id"), it.getString("name"), readVideos(it.getJSONArray("v").toString())) }
        }.getOrDefault(emptyList())
    }
    private fun saveMine(l: List<MyPlaylist>) {
        _mine.value = l
        prefs.edit().putString(key("myplaylists", bucket(_profile.value)), JSONArray().apply {
            l.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("v", JSONArray(writeVideos(it.videos)))) }
        }.toString()).apply()
    }
    fun createPlaylist(name: String, first: VideoItem? = null): MyPlaylist {
        val p = MyPlaylist("pl_" + System.currentTimeMillis(), name.trim().ifBlank { "My playlist" }, listOfNotNull(first))
        saveMine(_mine.value + p); return p
    }
    fun renamePlaylist(id: String, name: String) = saveMine(_mine.value.map { if (it.id == id) it.copy(name = name.trim()) else it })
    fun deletePlaylist(id: String) = saveMine(_mine.value.filterNot { it.id == id })
    fun inPlaylist(id: String, url: String) = _mine.value.firstOrNull { it.id == id }?.videos?.any { it.url == url } == true
    fun togglePlaylistVideo(id: String, v: VideoItem) = saveMine(_mine.value.map { p ->
        if (p.id != id) p else if (p.videos.any { it.url == v.url }) p.copy(videos = p.videos.filterNot { it.url == v.url }) else p.copy(videos = p.videos + v)
    })

    // ---------- notes with timestamps (per account) ----------
    data class Note(val ms: Long, val text: String, val created: Long)
    fun notes(url: String): List<Note> = runCatching {
        val a = JSONArray(prefs.getString(key("notes:$url", bucket(_profile.value)), "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { Note(it.getLong("t"), it.getString("x"), it.optLong("c")) }.sortedBy { it.ms }
    }.getOrDefault(emptyList())
    fun saveNotes(v: VideoItem, l: List<Note>) {
        val b = bucket(_profile.value)
        prefs.edit().putString(key("notes:${v.url}", b), JSONArray().apply {
            l.forEach { put(JSONObject().put("t", it.ms).put("x", it.text).put("c", it.created)) } }.toString()).apply()
        // index of videos that have notes, for the Library
        val idx = readVideos(prefs.getString(key("noted", b), "[]")!!).filterNot { it.url == v.url }
        prefs.edit().putString(key("noted", b), writeVideos(if (l.isEmpty()) idx else listOf(v) + idx)).apply()
        _noted.value = if (l.isEmpty()) idx else listOf(v) + idx
    }
    private val _noted = MutableStateFlow<List<VideoItem>>(emptyList())
    val noted: StateFlow<List<VideoItem>> = _noted

    // ---------- focus mode: daily limit + watch statistics ----------
    var dailyLimitMin: Int
        get() = prefs.getInt("daily_limit", 0)
        set(v) = prefs.edit().putInt("daily_limit", v).apply()
    /** Autoplay: when a video ends, the next recommended one starts (endless viewing). On by default. */
    var autoplay: Boolean
        get() = prefs.getBoolean("autoplay", true)
        set(v) = prefs.edit().putBoolean("autoplay", v).apply()
    var skipSilence: Boolean
        get() = prefs.getBoolean("skip_silence", false)
        set(v) = prefs.edit().putBoolean("skip_silence", v).apply()
    private fun day(offset: Int = 0) = java.time.LocalDate.now().minusDays(offset.toLong()).toString()
    fun watchedMs(offset: Int = 0): Long = prefs.getLong("watch:" + day(offset), 0L)
    var extraMinutesToday: Int
        get() = if (prefs.getString("extra_day", "") == day()) prefs.getInt("extra_min", 0) else 0
        set(v) = prefs.edit().putString("extra_day", day()).putInt("extra_min", v).apply()
    fun addWatched(ms: Long, channel: String) {
        if (incognito || _profile.value == "agent") return
        val d = day()
        val ch = runCatching { JSONObject(prefs.getString("watchch:$d", "{}")!!) }.getOrDefault(JSONObject())
        ch.put(channel, ch.optLong(channel) + ms)
        prefs.edit().putLong("watch:$d", watchedMs() + ms).putString("watchch:$d", ch.toString()).apply()
    }
    /** Minutes per channel over the last 7 days, biggest first. */
    fun weekChannels(): List<Pair<String, Long>> {
        val tot = HashMap<String, Long>()
        for (i in 0 until 7) runCatching { JSONObject(prefs.getString("watchch:" + day(i), "{}")!!) }.getOrNull()?.let { o ->
            o.keys().forEach { k -> tot[k] = (tot[k] ?: 0) + o.getLong(k) } }
        return tot.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    // ---------- AI key moments (written by Claude over MCP) ----------
    fun saveAiMoments(url: String, moments: List<KeyMoment>) {
        val arr = JSONArray()
        moments.forEach { arr.put(JSONObject().put("t", it.startSec).put("title", it.title)) }
        prefs.edit().putString("ai:" + url, arr.toString()).apply()
    }
    fun aiMoments(url: String): List<KeyMoment> {
        val s = prefs.getString("ai:" + url, null) ?: return emptyList()
        val arr = JSONArray(s)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it); KeyMoment(o.getLong("t"), o.getString("title"), "Claude")
        }
    }

    // ---------- json ----------
    private fun writeChannels(l: List<ChannelItem>) = JSONArray().apply {
        l.forEach { put(JSONObject().put("url", it.url).put("name", it.name).put("avatar", it.avatar ?: "")) }
    }.toString()
    private fun readChannels(s: String): List<ChannelItem> = runCatching {
        val a = JSONArray(s)
        (0 until a.length()).map { val o = a.getJSONObject(it)
            ChannelItem(o.getString("url"), o.getString("name"), o.optString("avatar").ifEmpty { null }) }
    }.getOrDefault(emptyList())
    private fun writeVideos(l: List<VideoItem>) = JSONArray().apply {
        l.forEach { put(JSONObject().put("url", it.url).put("title", it.title).put("channel", it.channel)
            .put("channelUrl", it.channelUrl ?: "").put("thumb", it.thumbnail ?: "").put("dur", it.durationSec)) }
    }.toString()
    private fun readVideos(s: String): List<VideoItem> = runCatching {
        val a = JSONArray(s)
        (0 until a.length()).map { val o = a.getJSONObject(it)
            VideoItem(o.getString("url"), o.getString("title"), o.getString("channel"),
                o.optString("channelUrl").ifEmpty { null }, o.optString("thumb").ifEmpty { null },
                o.optLong("dur"), -1, null) }
    }.getOrDefault(emptyList())
}
