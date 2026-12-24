# DarkTunnel 1.0.26 — Xray-only arm64 rebuild

Kotlin + Jetpack Compose rebuild of DarkTunnel 1.0.26. This revision switches
the app to an Xray-only product using the custom **DeemXray** arm64-v8a core.

## Package / version

| Item | Value |
| --- | --- |
| applicationId / namespace | `com.darktunnel.hck` |
| Target APK historical package (not used) | `net.darktunnel.app` |
| versionName / versionCode | `1.0.26` / `32` |
| minSdk / targetSdk / compileSdk | 24 / 35 / 35 |
| Supported ABI | arm64-v8a only (`ndk.abiFilters`) |

## Core: custom DeemXray arm64-v8a

`app/src/main/jniLibs/arm64-v8a/libxray.so` is the custom DeemXray binary
(8,129,636 bytes, ELF aarch64 PIE):

- SHA-256 verified after install:
  `d7ea11af0dc26060d1852c75ce34abbbc4d1874d3a1ea0cc6ddc21f184281798`.

Invocation differs from standard Xray:
- `ProcessBuilder` receives **only** the `nativeLibraryDir/libxray.so` path,
  with **no arguments** (no run/`-c`/`-test`).
- The Xray config JSON is parsed/validated locally, then written to the
  process **stdin**, flushed, and stdin is closed.
- Environment `XRAY_LOCATION_ASSET = filesDir`.
- `assets/geoip.dat` (2,950,563 bytes) and `assets/geosite.dat` (7,760,982
  bytes) are extracted to `filesDir` before core start when missing or size/
  marker changed; extraction failure fails the connection with a clear error.
- No config file is written to disk and no `xray run -test` validation is
  used. Validation checks JSON syntax, non-empty outbounds, and a usable SOCKS
  inbound (with resolved port) before start. Output/error is captured in a
  bounded buffer; early exit during startup or later death is reported as an
  error with a bounded output tail, never as CONNECTED.

The only other native libraries bundled in `jniLibs/arm64-v8a/` are
`libhev-socks5-tunnel.so` (DeemXray arm64-v8a build, SHA-256
`cf93a304f86d7151ae3d87494e8613011f8dc1aa2ea478594c1b4dc1cef79a0c`, loaded
in-process as the TUN-to-SOCKS5 bridge) and `libdnstt.so` (SSH SlowDNS
client process). No unused native libraries are bundled.
`extractNativeLibs=true` and `packaging.jniLibs.useLegacyPackaging=true` stay
so the core executables are extracted to `nativeLibraryDir`. The hev JNI
methods are registered on the exact class name
`com.deemxray.hck.service.TProxyService`, kept by a stub class plus R8 keep
rules.

## Xray-only protocols

Kept: **VMess, VLess, Trojan, Shadowsocks, V2Ray Custom Config**. Default is
VMess. Non-Xray protocols, their editor/model fields, and unused client code/
dependencies were removed. Stored/imported profiles whose protocol is not one
of the five Xray types are skipped safely (no crash, no silent protocol
conversion).

- VMess/VLess/Trojan/Shadowsocks continue generating the same Xray config with
  a SOCKS inbound on `127.0.0.1:<settings.socks5Port>` (UDP enabled).
- V2Ray Custom Config is editable as multiline raw JSON and validated on save
  and connect (JSON syntax + outbounds + SOCKS inbound rules). Existing valid
  SOCKS inbound: raw JSON is used unchanged and its port is resolved for
  hev-socks5-tunnel (UDP is enabled on that inbound when missing, since DNS
  and UDP traffic reach it through hev). No SOCKS inbound: the standard
  SOCKS inbound is added on
  `127.0.0.1:<settings.socks5Port>`; all other JSON content is preserved.

## Minimal settings

UI/model/storage keep only: **Auto Connect**, **Always Reconnect**, **Local
SOCKS5 Port**, **Custom DNS** (enable + primary + secondary), **MTU**.
Selected profile id and profile order remain internal fields, not Settings UI.
Old stored JSON with removed fields is read safely (unknown fields ignored,
retained values preserved); legacy SharedPreferences settings are migrated once
to `filesDir/settings.json`. Settings and profiles used by the core process come
from persistent storage / explicit connect Intent, not UI-process singletons.

## VPN process and IPC (`:native`)

`TunnelVpnService` (and its notification receiver) run in
`android:process=":native"`. Because in-memory `StateFlow`/`AppLog` singletons
are per-process, real IPC is implemented:

- `ProcessIpc` persists connection state atomically to
  `filesDir/connection_state.json` and broadcasts explicit package-scoped
  `com.darktunnel.hck.action.CONNECTION_STATE` intents.
- Logs append to `filesDir/logs.jsonl` and broadcast explicit
  `com.darktunnel.hck.action.LOG_ENTRY` intents.
- The UI process (`TunnelViewModel`) registers a non-exported receiver, updates
  its StateFlow live, reads persisted state/logs at startup and on Activity
  resume, so a freshly opened UI shows the real running/error state and logs.
- Connect sends the selected profile JSON explicitly in the service Intent;
  disconnect commands from UI and notification target the `:native` service.
- `HevTunnelBridge` runs `libhev-socks5-tunnel.so` in-process on the TUN fd
  (198.18.0.1/32, non-blocking) against the local SOCKS5 port resolved by the
  protocol client (`localSocksPort`); the Xray core and the SSH/DNSTT client
  keep running as separate processes. Xray profiles advertise the
  custom/default IPv4 DNS servers and DNS travels through SOCKS5 UDP. SSH
  SlowDNS is TCP-only, so it uses hev mapped DNS (`198.18.0.2`, fake-IP
  network `240.0.0.0/4`) and domains are resolved by the SSH server; the
  Custom DNS setting does not apply to SSH SlowDNS. If hev stops, the monitor
  fails/reconnects honestly.

## Workflow / R8

`.github/workflows/android-build.yml` runs `:app:assembleRelease` and uploads
the release APK artifact (`darktunnel-release-arm64-v8a`). Release enables R8
(`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`),
with minimal `proguard-rules.pro` rules for manifest components, org.json,
Compose annotations, and no native-library stripping.

There is **no release keystore in this repo**. Release builds are signed with
the Android **debug signing config** (`signingConfigs.getByName("debug")`) so
Actions artifacts can be installed for testing. No secrets/keystores were
created or committed.

## Build / static audit / not proven

- No local compile/build/test, commit, or push was run for this revision.
- Static checks performed: full source read, package/import/R/XML scan,
  removed-field/reference grep, bracket/import checks, manifest `:native`
  check, workflow `assembleRelease` check, R8 config check, and SHA-256
  verification of installed `libxray.so`.
- **Not proven yet:** GitHub Actions compile, R8 shrinking/obfuscation result,
  debug-signed release APK install, DeemXray stdin invocation and daemon/process
  lifecycle on arm64 device, geo asset extraction, custom-config SOCKS port
  handling, `:native` cross-process broadcasts/state/log visibility, settings
  file migration, hev-socks5-tunnel runtime, and reconnect/error timing. No
  compile/runtime success is claimed.
