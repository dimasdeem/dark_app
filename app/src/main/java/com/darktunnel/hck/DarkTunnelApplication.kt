package com.darktunnel.hck

import android.app.Application

/** Application class matching the original manifest's Application component. */
class DarkTunnelApplication : Application() {
    override fun onCreate() {
        super.onCreate()
    }
}
