package app.puretube.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow

/** Tracks whether the phone has a working internet connection. */
object Connectivity {
    val online = MutableStateFlow(true)

    fun init(ctx: Context) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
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
