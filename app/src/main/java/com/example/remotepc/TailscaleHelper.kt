package com.example.remotepc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.delay

object TailscaleHelper {
    private const val TAILSCALE_PACKAGE = "com.tailscale.ipn"
    private const val TAILSCALE_RECEIVER = "com.tailscale.ipn.IPNReceiver"
    private const val TAILSCALE_AUTOMATION_ACTIVITY = "com.tailscale.ipn.AutomationActivity"
    private const val ACTION_CONNECT_VPN = "com.tailscale.ipn.CONNECT_VPN"

    fun isTailscaleAddress(address: String): Boolean {
        val trimmed = address.trim().lowercase()
        if (trimmed.endsWith(".ts.net")) return true
        val parts = trimmed.split('.')
        if (parts.size == 4) {
            val first = parts[0].toIntOrNull()
            val second = parts[1].toIntOrNull()
            if (first == 100 && second != null && second in 64..127) {
                return true
            }
        }
        return false
    }

    fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    fun triggerConnect(context: Context) {
        // 1. Launch Tailscale's official AutomationActivity (works reliably on Android 12+ / MIUI / HyperOS).
        val activityStarted = runCatching {
            val activityIntent = Intent(ACTION_CONNECT_VPN).apply {
                component = ComponentName(TAILSCALE_PACKAGE, TAILSCALE_AUTOMATION_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(activityIntent)
            true
        }.getOrDefault(false)

        // 2. Also send broadcast to IPNReceiver as fallback.
        if (!activityStarted) {
            runCatching {
                val broadcastIntent = Intent(ACTION_CONNECT_VPN).apply {
                    component = ComponentName(TAILSCALE_PACKAGE, TAILSCALE_RECEIVER)
                }
                context.sendBroadcast(broadcastIntent)
            }
        }
    }

    /**
     * Ensures Tailscale VPN is active when connecting to a Tailscale address.
     * Sends Tailscale's official CONNECT_VPN broadcast and waits up to [maxWaitMs] for VPN transport.
     */
    suspend fun ensureConnected(
        context: Context,
        address: String,
        maxWaitMs: Long = 8_000L,
    ): Boolean {
        if (!isTailscaleAddress(address)) return true
        if (isVpnActive(context)) return true

        triggerConnect(context)

        val stepMs = 400L
        var elapsed = 0L
        while (elapsed < maxWaitMs) {
            delay(stepMs)
            elapsed += stepMs
            if (isVpnActive(context)) return true
        }
        return isVpnActive(context)
    }
}
