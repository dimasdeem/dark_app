package com.darktunnel.hck

import android.app.Application
import android.content.Context

/** Application class matching the original manifest's Application component. */
class DarkTunnelApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
    }

    companion object {
        /** Set in onCreate; used by protocol clients for files/native dirs. */
        @Volatile
        var appContext: Context? = null
            private set
    }
}
