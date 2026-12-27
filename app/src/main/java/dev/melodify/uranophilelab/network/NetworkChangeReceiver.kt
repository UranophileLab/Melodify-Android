package dev.melodify.uranophilelab.network

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

class NetworkChangeReceiver(private val listener: NetworkStatusListener) : BroadcastReceiver() {
    interface NetworkStatusListener {
        fun onNetworkConnected()
        fun onNetworkDisconnected()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (isNetworkAvailable(cm)) {
            listener.onNetworkConnected()
        } else {
            listener.onNetworkDisconnected()
        }
    }

    private fun isNetworkAvailable(cm: ConnectivityManager?): Boolean {
        val network = cm?.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        fun registerReceiver(context: Context?, receiver: NetworkChangeReceiver?) {
            if (context == null || receiver == null) return
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            synchronized(receiver) {
                if (receiver.networkCallback != null) return

                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        receiver.mainHandler.post { receiver.listener.onNetworkConnected() }
                    }

                    override fun onLost(network: Network) {
                        receiver.mainHandler.post {
                            if (!receiver.isNetworkAvailable(cm)) {
                                receiver.listener.onNetworkDisconnected()
                            }
                        }
                    }
                }

                try {
                    cm.registerDefaultNetworkCallback(callback)
                    receiver.networkCallback = callback
                    if (!receiver.isNetworkAvailable(cm)) {
                        receiver.mainHandler.post { receiver.listener.onNetworkDisconnected() }
                    }
                } catch (_: Exception) {
                }
            }
        }

        fun unregisterReceiver(context: Context?, receiver: NetworkChangeReceiver?) {
            if (context == null || receiver == null) return
            synchronized(receiver) {
                receiver.mainHandler.removeCallbacksAndMessages(null)
                val cb = receiver.networkCallback ?: return
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
                try {
                    cm.unregisterNetworkCallback(cb)
                } catch (_: Exception) {
                } finally {
                    receiver.networkCallback = null
                }
            }
        }
    }
}
