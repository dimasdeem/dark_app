package com.darktunnel.hck.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives the "Disconnect" button tap on the VPN status notification. */
class VpnNotificationReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_DISCONNECT_FROM_NOTIFICATION = "com.darktunnel.hck.action.DISCONNECT_FROM_NOTIFICATION"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_DISCONNECT_FROM_NOTIFICATION) {
            val serviceIntent = Intent(context, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_DISCONNECT
            }
            try {
                context.startService(serviceIntent)
            } catch (_: Throwable) {
                // Service may already be stopped; nothing to do.
            }
        }
    }
}
