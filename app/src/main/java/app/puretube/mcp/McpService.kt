package app.puretube.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.puretube.R
import app.puretube.data.Store
import app.puretube.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

/** Foreground service that hosts the MCP endpoint so Claude can reach the app over Wi-Fi. */
class McpService : Service() {
    private var server: McpServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Claude connection", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Claude can connect to PureTube")
            .setContentText(if (Store.tunnelEnabled) "Reachable from anywhere through a secure link" else endpoint())
            .setContentIntent(open).setOngoing(true).build()
        ServiceCompat.startForeground(this, 77, n,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        if (server == null) {
            server = runCatching { McpServer(Store.mcpPort).also { it.start(30_000, true) } }
                .onFailure { status.value = "Failed: ${it.message}" }.getOrNull()
            if (server != null) status.value = "Running"
        }
        if (Store.tunnelEnabled) Tunnel.start(this, Store.mcpPort) else Tunnel.stop()
        return START_STICKY
    }

    override fun onDestroy() {
        Tunnel.stop()
        server?.stop(); server = null; status.value = "Stopped"
        super.onDestroy()
    }

    companion object {
        private const val CH = "mcp"
        val status = MutableStateFlow("Stopped")

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, McpService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, McpService::class.java))

        fun localIp(): String = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        }.getOrNull() ?: "phone-ip"

        fun endpoint() = "http://${localIp()}:${Store.mcpPort}/mcp"
    }
}
