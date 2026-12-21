# DarkTunnel 1.0.26 — arm64 clean-room rebuild

Kotlin + Jetpack Compose rebuild of DarkTunnel 1.0.26 using static evidence
from the target APK/split (`base.apk`, `split_config.arm64_v8a.apk`). Ads,
analytics, Shizuku/root helpers, and premium/paywall bypasses are intentionally
absent.

## Package / version

| Item | Value |
| --- | --- |
| New rebuild package (namespace + applicationId) | `com.darktunnel.hck` |
| Target APK historical package (not used by rebuild) | `net.darktunnel.app` |
| versionName / versionCode | `1.0.26` / `32` |
| minSdk | 24 |
| targetSdk / compileSdk | 35 / 35 (original evidence: 36 / 36; AGP 8.7.3/Gradle 8.9 choice) |

All source packages, imports, R references, Intent action strings, namespace,
and applicationId were moved to `com.darktunnel.hck`; source/manifest/gradle
contain no old rebuild package and no historical target package.

Manifest retains: `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`,
`FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`;
`DarkTunnelApplication`, `MainActivity` (`singleTask`, VIEW filter
`content://…*.dark`), foreground `VpnService` (`BIND_VPN_SERVICE`,
`specialUse`), notification Disconnect receiver, and
`android:extractNativeLibs="true"`.

## Native libraries bundled (byte-identical from target arm64 split)

Copied into `app/src/main/jniLibs/arm64-v8a/`:

| File | Size | SHA-256 (verified equal to target split) |
| --- | ---: | --- |
| `libpdnsd.so` | 197112 | `8880cb56da6a41b24719f0d0756bbb46d0829735f2937be105747a4a08f94b2d` |
| `libtun2socks.so` | 155288 | `eb0ccd140a73c1ea997364f35a7d9a94aec50d42be0deda8713912517fec4647` |
| `libtun2socks-udp.so` | 150480 | `92824f79ad3b2d116017b86afada3a355258e923e229ede7268df879915514e7` |

Standard Xray core installed 2026-12-21 at boss order (replacing libgojni):
- `app/src/main/jniLibs/arm64-v8a/libxray.so`: official XTLS Xray-core
  v26.11.9 `Xray-android-arm64-v8a.zip` binary (zip sha256 verified against
  the release `.dgst`: `edcefc25b9b3195b11e18624c8269a969d6aabc39c6298a9a5ab29de15d46f3b`;
  binary 33,593,272 bytes, sha256
  `dbfe83c136ebb58635f5ad4e21d1df077473aa6fc4bfa1b7ee193516d0af8255`,
  ELF aarch64 PIE, interpreter /system/bin/linker64). Launched as an
  executable from nativeLibraryDir like libpdnsd/libtun2socks.
- `app/src/main/assets/geoip.dat` (2,950,563 bytes, sha256
  `283119b5c7679d3cc9a750e1b6da693ecfd42e5d5036b57f0c2d0505f76e36f4`) and
  `geosite.dat` (7,760,982 bytes, sha256
  `daaae9760ab5e687845817967257a6e9883d42ac9c09f4b774a32bd5cb39b4d7`) from the
  same release zip; copied to filesDir at runtime, `XRAY_LOCATION_ASSET`
  points there so geo routing rules in custom configs work.

Not copied:
- `libgojni.so` (30,781,048 bytes, sha256 `dc70bfc8a4c50d874ae7361e40098fedaf96dd6157a9d6370718658fd820adfb`):
  target JNI/Go binding not bundled; boss decided a standard Xray core is
  used instead (above).
- `libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`: supplied by
  Gradle/AndroidX dependencies, not copied.

ABI consequence: only `arm64-v8a` is packaged (`ndk.abiFilters`); x86/x86_64/
armeabi devices are unsupported by the bundled helper executables. Gradle uses
`packaging.jniLibs.useLegacyPackaging = true` plus manifest
`extractNativeLibs="true"` so the `.so` files are extracted with execute
permission into `nativeLibraryDir` and launched as PIE executables via
`ProcessBuilder` (not `System.loadLibrary`).

## VPN mode wiring (pdnsd + tun2socks)

`TunnelVpnService.establishTun` now follows target evidence:
- TUN address `26.26.26.1/32`, MTU from settings.
- Advertised system DNS `1.0.0.0` so DNS packets enter TUN and are intercepted
  by tun2socks `--dnsgw 26.26.26.1:3053`.
- Routes cover public IPv4 while excluding `10.0.0.0/8`, `172.16.0.0/12`,
  `192.168.0.0/16`; own package and "Bypassed Apps" are disallowed from VPN.

`Tun2SocksBridge` (`NativeProcessDriver`) now really launches the bundled
helpers from `applicationInfo.nativeLibraryDir` and uses `filesDir`:

1. Writes `filesDir/pdnsd.conf` (pdnsd 1.2.9a-par syntax from target template)
   using effective upstream DNS (`customDnsEnabled` ? `dnsPrimary/dnsSecondary`
   : rebuild defaults `1.1.1.1/1.0.0.1`), cache/pid in `filesDir`, bind
   `server_ip = 0.0.0.0`, `server_port = 3053`, `query_method = tcp_only`,
   `daemon = on`, upstream port 53, `uptest = none`; pre-creates
   `filesDir/pdnsd.cache`.
2. Runs `<nativeLibraryDir>/libpdnsd.so -c <filesDir>/pdnsd.conf`, waits briefly
   for the daemonizing parent to exit 0, reads `filesDir/pdnsd.pid`, and checks
   the pid is alive before continuing.
3. Chooses tun2socks variant from settings: `--enable-udprelay` with
   `libtun2socks-udp.so` when `checkUdpConnection` is enabled; otherwise
   `libtun2socks.so --udpgw-remote-server-addr 127.0.0.1:<udpgwPort>`.
   Common args match target evidence:
   `--netif-ipaddr 26.26.26.2 --netif-netmask 255.255.255.0 --socks-server-addr 127.0.0.1:<socks5Port> --tunfd <tunFd> --tunmtu <mtu> --loglevel 0 --pid <filesDir>/tun2socks.pid --sock <filesDir>/tun2socks.sock --dnsgw 26.26.26.1:3053`.
4. Waits briefly for daemonized parent exit 0, reads `filesDir/tun2socks.pid`,
   verifies alive, and exposes `isRunning()` (both pids alive) to the service
   monitor. If either native process dies, the monitor drops/reconnects or
   reports FAILED honestly; it never stays CONNECTED with dead helpers.
5. Process stdout/stderr is drained on daemon threads with a bounded cap (80
   lines × 200 chars per process) into AppLog; main thread is not blocked.
6. Stop/cleanup kills tun2socks then pdnsd (via `/system/bin/kill` with
   `android.os.Process.killProcess` fallback, bounded waits), deletes pid/sock
   files, then `closeTun()` closes the ParcelFileDescriptor. TUN fd stays open
   while helpers run; cleanup runs on disconnect, revoke, onDestroy, reconnect,
   and start failure. No Java 9-only Process API (`pid()`, `destroyForcibly()`)
   is used.

Note: our real SSH SOCKS5 server supports TCP CONNECT only (no UDP ASSOCIATE).
`--udpgw-remote-server-addr` expects a local UDPGW backend and `--enable-udprelay`
expects SOCKS UDP; therefore TCP through VPN is the expected wired path, while
UDP-over-tunnel is not yet backed by a real UDPGW/SSH implementation. This is
an honest limitation, not a fake CONNECTED state.

## Protocol cores: real vs honest stubs

| Protocol | Status | Reason / missing piece |
| --- | --- | --- |
| SSH | **Real (proxy mode + VPN path wired)** | JSch 0.2.18 password SSH, local SOCKS5, SSH direct-tcpip channels. Proxy mode real; VPN mode now launches bundled pdnsd+tun2socks (runtime unproven). Inject modes rejected honestly. |
| SSH Through DNSTT | Stub | Needs DNSTT DNS-tunnel client (UDP DNS host/port, server name, public key) carrying SSH; libgojni not wired. |
| OpenVPN | Stub | Needs OpenVPN control/data protocol core and TUN packet handling; no OpenVPN binary bundled. |
| VMess | **Real via standard Xray** | XrayClient generates config (UUID, TCP/WS/gRPC, TLS/SNI, mux) + SOCKS inbound; inject rejected honestly. Runtime unproven. |
| VLess | **Real via standard Xray** | UUID, TCP/WS/gRPC, TLS/SNI, mux; no Reality/flow fields exist in the profile, so none is generated. Inject rejected. Runtime unproven. |
| Trojan | **Real via standard Xray** | Password/UUID credential, TLS always, TCP/WS/gRPC, SNI. Inject rejected. Runtime unproven. |
| Shadowsocks | **Real via standard Xray** | Method `2022-blake3-aes-128-gcm` from original template (no editable method field); password must be a valid 2022 key. Runtime unproven. |
| V2Ray Custom Config | **Real via standard Xray** | Raw JSON run by Xray; inbounds replaced with the app SOCKS inbound on settings.socks5Port so tun2socks can reach it. Runtime unproven. |

## UI/UX / settings / data

- Compose screens: Home, Profiles, Profile Editor, Logs, Settings, import/export
  dialogs; protocol labels/fields, settings sections/fields, Community/About
  links, clipboard/file export (`*.dark.backup`), restore-from-file, and recent
  Home log card follow static evidence where recoverable. Exact colours/icons
  and the original route graph remain approximations (not pixel-identical).
- Profile JSON round-trips all rebuild fields; original encrypted `.dark`
  backup format is not decrypted/copied.
- Settings wired: WakeLock, Debug Mode, Always Reconnect, Auto-connect on
  launch, Custom DNS + primary/secondary (feed pdnsd), SOCKS5 Port, UDPGW Port
  (feeds tun2socks), MTU, Check UDP Connection (selects udp tun2socks variant),
  Allow Access From LAN, Bypass Mode/Apps, Show Editor, config messages,
  notification config-name preference, HTTP Ping. Stored-only/not fully wired:
  HTTP Port, DNSTT Local Port, Inject Port/buffers, SSH Performance Mode,
  ROOT Auto Tether/Reconnect Command, isDarkMode, ordering/scroll fields.

## Build / static audit / not proven

- Build target: GitHub Actions JDK 17 + Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21,
  Compose BOM 2024.10.01, JSch `com.github.mwiede:jsch:0.2.18`.
- Gradle compile-only test passed 2026-12-21 on VPS3 (JDK 17, Android SDK 35): gradlew :app:compileDebugKotlin BUILD SUCCESSFUL in 2m 48s, 15 tasks. Warnings only: extractNativeLibs manifest attribute, deprecated Icons.Filled.ArrowBack. No assemble/APK, no commit/push, runtime unproven.
- Standard Xray v26.11.9 installed and wired 2026-12-21 (see above); sample
  generated configs for VMess-WS-TLS, VLess-gRPC-TLS, Trojan-TCP-TLS and
  Shadowsocks-2022 passed `xray run -test` with the same-version linux
  binary on VPS 3. Android runtime still unproven until boss tests an APK.
- Static checks performed: full Kotlin/XML reread, package/import/R scan,
  bracket/import checks, manifest component/resource checks, XML parse,
  destination lib sha256 comparison, target DEX/binary strings inspection for
  pdnsd/tun2socks arguments and pid/kill behavior, and manual API-24 audit of
  ProcessBuilder/Process/File/ParcelFileDescriptor paths.
- **Not proven yet:** compile in GitHub Actions, arm64 device runtime for
  pdnsd/tun2socks/VPN/TUN fd inheritance, DNS interception through
  `1.0.0.0` → dnsgw `26.26.26.1:3053`, kill/cleanup behavior on Android 9+,
  JSch runtime, SSH UDPGW backend, reconnect/HTTP Ping timing, and targetSdk 35
  vs original 36. No runtime success is claimed.
