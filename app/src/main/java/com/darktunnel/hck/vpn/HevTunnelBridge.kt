package com.darktunnel.hck.vpn

import android.content.Context
import android.os.Process
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import com.deemxray.hck.service.TProxyService
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

object HevTunnelBridge {
    const val MAP_DNS_ADDRESS = "198.18.0.2"

    private const val TAG = "HevTunnelBridge"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var running = false

    @Synchronized
    fun initialize(context: Context) {
        appContext = context.applicationContext
        cleanLegacyHelpers(context.applicationContext)
    }

    fun isRunning(): Boolean {
        if (!running || !TProxyService.nativeLoaded) return false
        return runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
    }

    @Synchronized
    fun start(tunFd: Int, socksPort: Int, mtu: Int, mapDns: Boolean): Boolean {
        val ctx = appContext ?: run {
            AppLog.add(LogLevel.ERROR, TAG, "hev tunnel not initialized with Context")
            return false
        }
        stopLocked()
        if (tunFd < 0) {
            AppLog.add(LogLevel.ERROR, TAG, "Invalid TUN fd: $tunFd")
            return false
        }
        if (socksPort !in 1..65535) {
            AppLog.add(LogLevel.ERROR, TAG, "Invalid SOCKS5 port: $socksPort")
            return false
        }
        if (mtu !in 576..9000) {
            AppLog.add(LogLevel.ERROR, TAG, "Invalid MTU: $mtu")
            return false
        }
        if (!TProxyService.nativeLoaded) {
            AppLog.add(LogLevel.ERROR, TAG, "libhev-socks5-tunnel.so failed to load")
            return false
        }
        val configFile = File(ctx.cacheDir, "tproxy.conf")
        try {
            FileOutputStream(configFile, false).use { out ->
                out.write(buildConfig(socksPort, mtu, mapDns).toByteArray(Charsets.UTF_8))
            }
        } catch (e: IOException) {
            AppLog.add(LogLevel.ERROR, TAG, "Cannot write hev config: ${e.message}")
            return false
        }
        val started = runCatching {
            TProxyService.TProxyStartService(configFile.absolutePath, tunFd) &&
                TProxyService.TProxyIsRunning()
        }.getOrElse { t ->
            AppLog.add(LogLevel.ERROR, TAG, "hev tunnel start crashed: ${t.message}")
            false
        }
        if (!started) {
            runCatching { TProxyService.TProxyStopService() }
            AppLog.add(LogLevel.ERROR, TAG, "hev tunnel failed to start")
            return false
        }
        running = true
        AppLog.add(
            LogLevel.INFO,
            TAG,
            "hev-socks5-tunnel started (tunFd=$tunFd, socks5=127.0.0.1:$socksPort, " +
                "mtu=$mtu, dns=${if (mapDns) "mapdns $MAP_DNS_ADDRESS" else "custom via SOCKS5 UDP"})"
        )
        return true
    }

    @Synchronized
    fun stop() {
        stopLocked()
    }

    private fun stopLocked() {
        if (running && TProxyService.nativeLoaded) {
            val stopped = runCatching { TProxyService.TProxyStopService() }
                .getOrDefault(false)
            if (!stopped) {
                AppLog.add(LogLevel.WARN, TAG, "hev tunnel stop reported failure")
            }
        }
        running = false
    }

    private fun buildConfig(socksPort: Int, mtu: Int, mapDns: Boolean): String {
        val config = StringBuilder()
        config.append("misc:\n")
        config.append("  task-stack-size: ${if (Process.is64Bit()) 163840 else 65536}\n")
        config.append("  limit-nofile: ${if (Process.is64Bit()) 65535 else 8192}\n")
        config.append("  read-write-timeout: 60000\n")
        config.append("tunnel:\n")
        config.append("  mtu: $mtu\n")
        config.append("socks5:\n")
        config.append("  port: $socksPort\n")
        config.append("  address: '127.0.0.1'\n")
        config.append("  udp: 'udp'\n")
        config.append("  connect-timeout: 5000\n")
        if (mapDns) {
            config.append("mapdns:\n")
            config.append("  address: $MAP_DNS_ADDRESS\n")
            config.append("  port: 53\n")
            config.append("  network: 240.0.0.0\n")
            config.append("  netmask: 240.0.0.0\n")
            config.append("  cache-size: 10000\n")
        }
        return config.toString()
    }

    private fun cleanLegacyHelpers(ctx: Context) {
        val filesDir = ctx.filesDir
        listOf("tun2socks.pid" to "libtun2socks", "pdnsd.pid" to "libpdnsd")
            .forEach { (pidName, libName) ->
                val pidFile = File(filesDir, pidName)
                val pid = runCatching {
                    pidFile.readText().trim().split(Regex("\\s+"))
                        .firstOrNull()?.toIntOrNull() ?: 0
                }.getOrDefault(0)
                if (pid > 0 && pid != Process.myPid()) {
                    val cmdline = runCatching {
                        File("/proc/$pid/cmdline").readText()
                            .replace('\u0000', ' ')
                    }.getOrDefault("")
                    if (cmdline.contains(libName)) {
                        runCatching { Process.killProcess(pid) }
                        AppLog.add(
                            LogLevel.INFO,
                            TAG,
                            "Stopped legacy $libName helper (pid=$pid)"
                        )
                    }
                }
                pidFile.delete()
            }
        File(filesDir, "tun2socks.sock").delete()
    }
}
