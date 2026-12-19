package app.puretube.mcp

import android.content.Context
import android.net.ConnectivityManager
import app.puretube.data.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Gives the phone's MCP server a secure public https address (a Cloudflare tunnel), so Claude can reach it
 * from anywhere: the Claude app on this phone, claude.ai, Claude Desktop or Claude Code on any computer.
 * Quick mode needs no account but its address changes each time it starts; with a Cloudflare tunnel token
 * the address is permanent.
 */
object Tunnel {
    val url = MutableStateFlow<String?>(null)        // e.g. https://words.trycloudflare.com
    val status = MutableStateFlow("Off")
    private var proc: Process? = null
    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The full connector address to paste into Claude (token included, so no extra headers are needed). */
    fun connectorUrl(): String? = url.value?.let { "$it/mcp?token=${Store.mcpToken}" }

    fun start(ctx: Context, port: Int) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        job = scope.launch {
            var backoff = 2000L
            while (isActive) {
                runCatching { runOnce(app, port) }.onFailure { status.value = "Error: ${it.message}" }
                url.value = null
                if (!isActive) break
                status.value = "Reconnecting…"
                delay(backoff); backoff = (backoff * 2).coerceAtMost(60_000)
            }
        }
    }

    fun stop() {
        job?.cancel(); job = null
        proc?.destroy(); proc = null
        url.value = null; status.value = "Off"
    }

    private fun writeDns(ctx: Context) {
        // the tunnel program reads DNS servers from this file; use the phone's own, then public fallbacks
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val servers = runCatching { cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress } }.getOrNull().orEmpty()
        val lines = (servers.filter { !it.contains('%') } + listOf("1.1.1.1", "8.8.8.8")).distinct().joinToString("\n") { "nameserver $it" }
        File(ctx.filesDir, "tunnel_resolv.cnf").writeText(lines + "\n")
    }

    private fun runOnce(ctx: Context, port: Int) {
        writeDns(ctx)
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libcloudflared.so")
        require(bin.exists()) { "tunnel component missing on this phone (needs a 64-bit ARM phone)" }
        val home = File(ctx.filesDir, "tunnel").apply { mkdirs() }
        val token = Store.tunnelToken
        val cmd = if (token.isNotBlank())
            listOf(bin.absolutePath, "tunnel", "--no-autoupdate", "run", "--token", token)
        else
            listOf(bin.absolutePath, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$port")
        status.value = "Starting…"
        val p = ProcessBuilder(cmd).redirectErrorStream(true).apply {
            environment()["HOME"] = home.absolutePath
            environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            directory(home)
        }.start()
        proc = p
        val quick = Regex("https://[a-z0-9-]+\\.trycloudflare\\.com")
        p.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                quick.find(line)?.let { if (token.isBlank()) { url.value = it.value; status.value = "Connected" } }
                if (line.contains("Registered tunnel connection")) {
                    if (token.isNotBlank()) {
                        url.value = Store.tunnelHost.takeIf { it.isNotBlank() }?.let { h -> "https://" + h.removePrefix("https://").trimEnd('/') }
                    }
                    if (url.value != null) status.value = "Connected"
                }
                if (line.contains("ERR") && url.value == null) status.value = line.substringAfter("ERR").trim().take(120)
            }
        }
        p.waitFor()
    }
}
