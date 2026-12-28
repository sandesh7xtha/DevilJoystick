package dev.mobilegamepad.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi

class WifiHotspotConnector(context: Context) : AutoCloseable {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var boundNetwork: Network? = null

    fun connect(
        ssid: String,
        password: String,
        onConnected: () -> Unit,
        onFailure: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onFailure("QR Wi-Fi connection requires Android 10 or later. Join the hotspot in Wi-Fi settings.")
            return
        }
        releaseRequest()
        requestWifiNetwork(ssid, password, onConnected, onFailure)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun requestWifiNetwork(
        ssid: String,
        password: String,
        onConnected: () -> Unit,
        onFailure: (String) -> Unit
    ) {
        val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (password.isNotEmpty()) {
            specifierBuilder.setWpa2Passphrase(password)
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (connectivityManager.bindProcessToNetwork(network)) {
                    boundNetwork = network
                    mainHandler.post(onConnected)
                } else {
                    mainHandler.post {
                        onFailure("Connected to Wi-Fi, but could not route gamepad traffic through it.")
                    }
                }
            }

            override fun onUnavailable() {
                if (callback === this) callback = null
                mainHandler.post {
                    onFailure("Could not join that hotspot. Check its name and password.")
                }
            }

            override fun onLost(network: Network) {
                if (boundNetwork == network) {
                    boundNetwork = null
                    connectivityManager.bindProcessToNetwork(null)
                }
                mainHandler.post {
                    onFailure("The hotspot connection was lost.")
                }
            }
        }
        try {
            callback = networkCallback
            connectivityManager.requestNetwork(request, networkCallback)
        } catch (error: SecurityException) {
            callback = null
            val detail = error.localizedMessage
            onFailure(
                if (detail.isNullOrBlank()) {
                    "Android denied permission to request the hotspot network."
                } else {
                    "Android denied the hotspot network request: $detail"
                }
            )
        } catch (error: IllegalArgumentException) {
            callback = null
            onFailure(error.message ?: "The hotspot connection request was invalid.")
        }
    }

    private fun releaseRequest() {
        val activeCallback = callback ?: return
        callback = null
        if (boundNetwork != null) {
            boundNetwork = null
            connectivityManager.bindProcessToNetwork(null)
        }
        connectivityManager.unregisterNetworkCallback(activeCallback)
    }

    override fun close() {
        releaseRequest()
    }
}
