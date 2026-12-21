package com.darktunnel.hck.vpn

import android.content.Context
import android.util.Log
import com.darktunnel.hck.state.AppLog
import com.darktunnel.hck.state.LogLevel
import java.io.File
import java.net.InetAddress

/**
 * Configuration passed from TunnelVpnService to a tun2socks-style bridge.
 */
data class Tun2SocksConfig(
    val tunFd: Int,
    val socks5Port: Int,
    val httpPort: Int,
    val udpgwPort: Int,
    val dnsttPort: Int,
    val dnsIp: String,
    val mtu: Int,
    val dnsSecondary: String = "",
    val checkUdpConnection: Boolean = false
)

/**
 * Clean seam for a tun2socks implementation. A future upstream/open-source
 * bridge can implement this interface and be installed with
 * Tun2SocksBridge.installDriver(...) without changing TunnelVpnService callers.
 */
interface Tun2SocksDriver {
    val name: String
    fun isAvailable(): Boolean
    fun start(config: Tun2SocksConfig): Boolean
    fun stop()
    fun isRunning(): Boolean = false
}

/**
 * Real Android driver for the target APK's arm64 helper executables:
 *  - nativeLibraryDir/libpdnsd.so   (pdnsd DNS proxy/cache, binds 0.0.0.0:3053)
 *  - nativeLibraryDir/libtun2socks.so or libtun2socks-udp.so
 *
 * The binaries are ELF PIE executables, not JNI libraries, so they are started
 * with ProcessBuilder using the argument scheme recovered from the target
 * VpnService dex strings. Processes daemonize themselves (daemon=on / target
 * behavior); pid files live in filesDir and are used for liveness and stop.
 */
private class NativeProcessDriver : Tun2SocksDriver {
    override val name: String = "target-arm64-pdnsd-tun2socks"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var running = false

    @Volatile
    private var pdnsdPid = 0

    @Volatile
    private var tun2socksPid = 0

    @Volatile
    private var tun2socksLibName = ""

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    override fun isAvailable(): Boolean = appContext != null

    override fun isRunning(): Boolean {
        if (!running) return false
        return isPidAlive(pdnsdPid) && isPidAlive(tun2socksPid)
    }

    @Synchronized
    override fun start(config: Tun2SocksConfig): Boolean {
        val ctx = appContext ?: run {
            AppLog.add(LogLevel.ERROR, TAG, "Native bridge not initialized with Context")
            return false
        }
        stopLocked()

        if (config.tunFd < 0) {
            AppLog.add(LogLevel.ERROR, TAG, "Invalid TUN fd: ${config.tunFd}")
            return false
        }
        if (config.socks5Port !in 1..65535) {
            AppLog.add(LogLevel.ERROR, TAG, "Invalid SOCKS5 port: ${config.socks5Port}")
            return false
        }
        if (config.udpgwPort !in 1..65535) {
            AppLog.add(LogLevel.ERROR, TAG, "Invalid UDPGW port: ${config.udpgwPort}")
            return false
        }
        if (config.mtu !in 576..9000) {
            AppLog.add(LogLevel.ERROR, TAG, "Invalid MTU: ${config.mtu}")
            return false
        }
        val dnsPrimary = config.dnsIp.trim()
        val dnsSecondary = config.dnsSecondary.trim().ifBlank { dnsPrimary }
        if (!isValidIpLiteral(dnsPrimary) || !isValidIpLiteral(dnsSecondary)) {
            AppLog.add(
                LogLevel.ERROR,
                TAG,
                "Invalid upstream DNS IP: primary='$dnsPrimary' secondary='$dnsSecondary'"
            )
            return false
        }

        val filesDir = ctx.filesDir
        if (!filesDir.exists() && !filesDir.mkdirs()) {
            AppLog.add(LogLevel.ERROR, TAG, "Cannot create filesDir: ${filesDir.absolutePath}")
            return false
        }
        val nativeDirPath = ctx.applicationInfo?.nativeLibraryDir.orEmpty()
        if (nativeDirPath.isBlank()) {
            AppLog.add(LogLevel.ERROR, TAG, "nativeLibraryDir is unavailable")
            return false
        }
        val nativeDir = File(nativeDirPath)
        val pdnsdBin = File(nativeDir, "libpdnsd.so")
        val useUdpRelay = config.checkUdpConnection
        val tunLibName = if (useUdpRelay) "libtun2socks-udp.so" else "libtun2socks.so"
        val tun2socksBin = File(nativeDir, tunLibName)
        if (!ensureExecutable(pdnsdBin)) {
            AppLog.add(
                LogLevel.ERROR,
                TAG,
                "pdnsd binary missing or not executable: ${pdnsdBin.absolutePath}"
            )
            return false
        }
        if (!ensureExecutable(tun2socksBin)) {
            AppLog.add(
                LogLevel.ERROR,
                TAG,
                "tun2socks binary missing or not executable: ${tun2socksBin.absolutePath}"
            )
            return false
        }

        try {
            val confFile = File(filesDir, "pdnsd.conf")
            confFile.writeText(buildPdnsdConfig(filesDir, dnsPrimary, dnsSecondary), Charsets.UTF_8)
            val cacheFile = File(filesDir, "pdnsd.cache")
            if (!cacheFile.exists() && !cacheFile.createNewFile()) {
                AppLog.add(LogLevel.WARN, TAG, "Could not pre-create pdnsd.cache")
            }
        } catch (t: Throwable) {
            AppLog.add(LogLevel.ERROR, TAG, "Failed to write pdnsd config: ${t.message}")
            return false
        }
        File(filesDir, "pdnsd.pid").delete()
        File(filesDir, "tun2socks.pid").delete()
        File(filesDir, "tun2socks.sock").delete()

        val pdnsdCommand = listOf(
            pdnsdBin.absolutePath,
            "-c",
            File(filesDir, "pdnsd.conf").absolutePath
        )
        if (!launchDaemonProcess(pdnsdCommand, filesDir, "pdnsd")) {
            AppLog.add(LogLevel.ERROR, TAG, "pdnsd failed to start")
            stopLocked()
            return false
        }
        val startedPdnsdPid = waitForPidFile(File(filesDir, "pdnsd.pid"), PID_WAIT_TIMEOUT_MS)
        if (startedPdnsdPid <= 0 || !isPidAlive(startedPdnsdPid)) {
            AppLog.add(LogLevel.ERROR, TAG, "pdnsd did not stay alive (pid file invalid or process dead)")
            stopLocked()
            return false
        }
        pdnsdPid = startedPdnsdPid
        AppLog.add(LogLevel.INFO, TAG, "pdnsd started (pid=$pdnsdPid, bind 0.0.0.0:3053)")

        val pidFile = File(filesDir, "tun2socks.pid").absolutePath
        val sockFile = File(filesDir, "tun2socks.sock").absolutePath
        val tunArgs = mutableListOf<String>()
        if (useUdpRelay) {
            tunArgs.add("--enable-udprelay")
        } else {
            tunArgs.add("--udpgw-remote-server-addr")
            tunArgs.add("127.0.0.1:${config.udpgwPort}")
        }
        tunArgs.addAll(
            listOf(
                "--netif-ipaddr", "26.26.26.2",
                "--netif-netmask", "255.255.255.0",
                "--socks-server-addr", "127.0.0.1:${config.socks5Port}",
                "--tunfd", config.tunFd.toString(),
                "--tunmtu", config.mtu.toString(),
                "--loglevel", "0",
                "--pid", pidFile,
                "--sock", sockFile,
                "--dnsgw", "26.26.26.1:3053"
            )
        )
        val tunCommand = listOf(tun2socksBin.absolutePath) + tunArgs
        if (!launchDaemonProcess(tunCommand, filesDir, "tun2socks")) {
            AppLog.add(LogLevel.ERROR, TAG, "tun2socks failed to start")
            stopLocked()
            return false
        }
        val startedTunPid = waitForPidFile(File(filesDir, "tun2socks.pid"), PID_WAIT_TIMEOUT_MS)
        if (startedTunPid <= 0 || !isPidAlive(startedTunPid)) {
            AppLog.add(LogLevel.ERROR, TAG, "tun2socks did not stay alive (pid file invalid or process dead)")
            stopLocked()
            return false
        }
        tun2socksPid = startedTunPid
        tun2socksLibName = tunLibName
        running = true
        AppLog.add(
            LogLevel.INFO,
            TAG,
            "tun2socks started (pid=$tun2socksPid, $tunLibName, tunFd=${config.tunFd}, " +
                "socks5=${config.socks5Port}, dnsgw=26.26.26.1:3053)"
        )
        return true
    }

    @Synchronized
    override fun stop() {
        stopLocked()
    }

    private fun stopLocked() {
        val filesDir = appContext?.filesDir
        val tunPid = if (tun2socksPid > 0) {
            tun2socksPid
        } else {
            filesDir?.let { readPidFile(File(it, "tun2socks.pid")) } ?: 0
        }
        val dnsPid = if (pdnsdPid > 0) {
            pdnsdPid
        } else {
            filesDir?.let { readPidFile(File(it, "pdnsd.pid")) } ?: 0
        }
        val tunExpected = tun2socksLibName.ifBlank { "libtun2socks" }
        if (tunPid > 0) killPid(tunPid, tunExpected)
        if (dnsPid > 0) killPid(dnsPid, "libpdnsd")
        tun2socksPid = 0
        pdnsdPid = 0
        tun2socksLibName = ""
        running = false
        filesDir?.let { dir ->
            File(dir, "tun2socks.pid").delete()
            File(dir, "pdnsd.pid").delete()
            File(dir, "tun2socks.sock").delete()
        }
    }

    private fun launchDaemonProcess(command: List<String>, workDir: File, tag: String): Boolean {
        return try {
            val builder = ProcessBuilder(command)
            builder.directory(workDir)
            builder.redirectErrorStream(true)
            val process = builder.start()
            attachProcessLog(process, tag)
            val exited = waitForExit(process, DAEMON_EXIT_TIMEOUT_MS)
            if (!exited) {
                AppLog.add(
                    LogLevel.ERROR,
                    TAG,
                    "$tag did not daemonize/exit within ${DAEMON_EXIT_TIMEOUT_MS}ms; killing"
                )
                runCatching { process.destroy() }
                waitForExit(process, 500)
                return false
            }
            val code = process.exitValue()
            if (code != 0) {
                AppLog.add(LogLevel.ERROR, TAG, "$tag exited with code $code")
                return false
            }
            true
        } catch (t: Throwable) {
            AppLog.add(
                LogLevel.ERROR,
                TAG,
                "Cannot execute $tag (${command.firstOrNull() ?: "?"}): ${t.message ?: t.javaClass.simpleName}"
            )
            false
        }
    }

    private fun attachProcessLog(process: Process, tag: String) {
        val thread = Thread {
            var loggedLines = 0
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (loggedLines < MAX_LOG_LINES) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        val text = line.take(MAX_LOG_LINE_CHARS)
                        val lower = text.lowercase()
                        val level = if (lower.contains("error") ||
                            lower.contains("fail") ||
                            lower.contains("invalid") ||
                            lower.contains("unable") ||
                            lower.contains("bind")
                        ) {
                            LogLevel.WARN
                        } else {
                            LogLevel.DEBUG
                        }
                        AppLog.add(level, tag, text)
                        loggedLines++
                    }
                    // Drain without logging so the child never blocks on a full pipe.
                    while (reader.readLine() != null) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
        thread.isDaemon = true
        thread.name = "native-log-$tag"
        thread.start()
    }

    private fun waitForExit(process: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                process.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                // Still running.
            }
            try {
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    private fun waitForPidFile(file: File, timeoutMs: Long): Int {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val pid = readPidFile(file)
            if (pid > 0) return pid
            try {
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return 0
            }
        }
        return readPidFile(file)
    }

    private fun readPidFile(file: File): Int {
        if (!file.exists()) return 0
        return runCatching {
            file.readText().trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull() ?: 0
        }.getOrDefault(0)
    }

    private fun killPid(pid: Int, expectedName: String) {
        if (pid <= 0 || pid == android.os.Process.myPid()) return
        if (!isLikelyOurProcess(pid, expectedName)) {
            AppLog.add(LogLevel.WARN, TAG, "Skip killing pid $pid: cmdline does not match $expectedName")
            return
        }
        val killBin = File("/system/bin/kill")
        if (killBin.canExecute()) {
            runCatching {
                val process = ProcessBuilder(killBin.absolutePath, pid.toString())
                    .redirectErrorStream(true)
                    .start()
                if (!waitForExit(process, 500L)) runCatching { process.destroy() }
            }
            waitPidGone(pid, 600L)
        }
        if (isPidAlive(pid) && killBin.canExecute()) {
            runCatching {
                val process = ProcessBuilder(killBin.absolutePath, "-KILL", pid.toString())
                    .redirectErrorStream(true)
                    .start()
                if (!waitForExit(process, 500L)) runCatching { process.destroy() }
            }
            waitPidGone(pid, 600L)
        }
        if (isPidAlive(pid)) {
            runCatching { android.os.Process.killProcess(pid) }
            waitPidGone(pid, 400L)
        }
    }

    private fun waitPidGone(pid: Int, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && isPidAlive(pid)) {
            try {
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun isPidAlive(pid: Int): Boolean {
        if (pid <= 0) return false
        if (File("/proc/$pid").exists()) return true
        val killBin = File("/system/bin/kill")
        if (!killBin.canExecute()) return false
        return runCatching {
            val process = ProcessBuilder(killBin.absolutePath, "-0", pid.toString())
                .redirectErrorStream(true)
                .start()
            val exited = waitForExit(process, 500L)
            if (!exited) {
                runCatching { process.destroy() }
                false
            } else {
                process.exitValue() == 0
            }
        }.getOrDefault(false)
    }

    private fun isLikelyOurProcess(pid: Int, expectedName: String): Boolean {
        val cmdline = File("/proc/$pid/cmdline")
        if (!cmdline.canRead()) return true
        return runCatching {
            cmdline.readText().replace('\u0000', ' ').contains(expectedName)
        }.getOrDefault(true)
    }

    private fun ensureExecutable(file: File): Boolean {
        if (!file.isFile) return false
        if (file.canExecute()) return true
        val changed = runCatching { file.setExecutable(true, false) }.getOrDefault(false)
        return changed && file.canExecute()
    }

    private fun isValidIpLiteral(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 64) return false
        if (value.any { it.isWhitespace() || it == ',' || it == '/' }) return false
        if (value.contains(':')) {
            if (!value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
                return false
            }
            return runCatching { InetAddress.getByName(value) }.isSuccess
        }
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() &&
                part.length <= 3 &&
                part.all { it.isDigit() } &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    private fun buildPdnsdConfig(filesDir: File, dnsPrimary: String, dnsSecondary: String): String {
        val dir = filesDir.absolutePath
        return """
            global {
                perm_cache = 1024;
                cache_dir = $dir;
                server_port = 3053;
                server_ip = 0.0.0.0;
                query_method = tcp_only;
                min_ttl = 15m;
                max_ttl = 1w;
                timeout = 10;
                daemon = on;
                pid_file = $dir/pdnsd.pid;
                debug = off;
                verbosity = 0;
            }
            server {
                label = upstream;
                ip = $dnsPrimary,$dnsSecondary;
                port = 53;
                uptest = none;
            }
            rr {
                name = localhost;
                reverse = on;
                a = 127.0.0.1;
                owner = localhost;
                soa = localhost,root.localhost,42,86400,900,86400,86400;
            }
        """.trimIndent() + "\n"
    }

    private companion object {
        const val TAG = "Tun2SocksBridge"
        const val DAEMON_EXIT_TIMEOUT_MS = 3000L
        const val PID_WAIT_TIMEOUT_MS = 2000L
        const val MAX_LOG_LINES = 80
        const val MAX_LOG_LINE_CHARS = 200
    }
}

object Tun2SocksBridge {
    private const val TAG = "Tun2SocksBridge"

    private val nativeDriver = NativeProcessDriver()

    @Volatile
    private var driver: Tun2SocksDriver = nativeDriver

    /** Attach application Context and use the target-arm64 native driver by default. */
    @Synchronized
    fun initialize(context: Context) {
        nativeDriver.attach(context)
    }

    /** Replace the bridge implementation (e.g. with a future open-source wrapper). */
    @Synchronized
    fun installDriver(newDriver: Tun2SocksDriver) {
        runCatching { driver.stop() }
        driver = newDriver
    }

    fun currentDriverName(): String = driver.name

    fun isAvailable(): Boolean = runCatching { driver.isAvailable() }.getOrDefault(false)

    fun isRunning(): Boolean = runCatching { driver.isRunning() }.getOrDefault(false)

    fun start(
        tunFd: Int,
        socksPort: Int,
        dnsIp: String,
        mtu: Int,
        httpPort: Int = 0,
        udpgwPort: Int = 0,
        dnsttPort: Int = 0,
        dnsSecondary: String = "",
        checkUdpConnection: Boolean = false
    ): Boolean {
        val config = Tun2SocksConfig(
            tunFd = tunFd,
            socks5Port = socksPort,
            httpPort = httpPort,
            udpgwPort = udpgwPort,
            dnsttPort = dnsttPort,
            dnsIp = dnsIp,
            mtu = mtu,
            dnsSecondary = dnsSecondary,
            checkUdpConnection = checkUdpConnection
        )
        val activeDriver = driver
        if (!runCatching { activeDriver.isAvailable() }.getOrDefault(false)) {
            Log.w(TAG, "tun2socks driver unavailable (not initialized or unsupported ABI)")
            return false
        }
        return runCatching { activeDriver.start(config) }.getOrElse { t ->
            Log.w(TAG, "tun2socks driver '${activeDriver.name}' failed: ${t.message}")
            false
        }
    }

    fun stop() {
        runCatching { driver.stop() }
    }
}
