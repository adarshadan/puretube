package app.puretube.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow

/** Tracks whether the phone has a working internet connection. */
object Connectivity {
    val online = MutableStateFlow(true)
    /** True while PureTube is routing its traffic over mobile data instead of Wi-Fi. */
    val onCellular = MutableStateFlow(false)
    private lateinit var cm: ConnectivityManager
    private var cellCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * Sends all of PureTube's traffic over mobile data (Wi-Fi stays on for everything else).
     * Used when YouTube blocks the Wi-Fi's address. onResult(true) once mobile data is in use.
     */
    fun useMobileData(onResult: (Boolean) -> Unit) {
        if (onCellular.value) { onResult(true); return }
        val req = android.net.NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        var answered = false
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                cm.bindProcessToNetwork(n)
                Downloader.instance.client.connectionPool.evictAll()     // drop connections made over Wi-Fi
                onCellular.value = true
                if (!answered) { answered = true; onResult(true) }
            }
            override fun onUnavailable() { if (!answered) { answered = true; onResult(false) } }
            override fun onLost(n: Network) { stopMobileData() }
        }
        cellCallback = cb
        runCatching { cm.requestNetwork(req, cb, 10_000) }.onFailure { if (!answered) { answered = true; onResult(false) } }
    }

    /** Back to the phone's normal connection (usually Wi-Fi). */
    fun stopMobileData() {
        cm.bindProcessToNetwork(null)
        cellCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }; cellCallback = null
        Downloader.instance.client.connectionPool.evictAll()
        onCellular.value = false
    }

    fun init(ctx: Context) {
        cm = ctx.getSystemService(ConnectivityManager::class.java)
        fun check() = cm.getNetworkCapabilities(cm.activeNetwork)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } ?: false
        online.value = check()
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                online.value = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            override fun onLost(n: Network) { online.value = check() }
            override fun onAvailable(n: Network) { online.value = check() }
        })
    }
}
