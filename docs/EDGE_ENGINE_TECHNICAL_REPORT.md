# MyTunnel Edge Engine — Technical Investigation & Integration Report

## 1. Purpose & Scope Boundaries

This document records the technical investigation of the OneSSH APK native libraries (`libedge.so`, `libhev-socks5-tunnel.so`, `libxray.so`) alongside the independent, documented Edge tunnel engine built under `com.mytunnel.tunnel.*` in MyTunnel.

All findings follow strict engineering honesty:
- **Verified:** Code, Gradle/NDK build rules, JNI methods, and runtime behavior present and tested inside MyTunnel.
- **Independently Implemented:** MyTunnel's modular `com.mytunnel.tunnel.*` Edge engine, local SOCKS5/HTTP proxies, and companion Node.js Edge server (`/edge-server/server.js`).
- **Unknown / Unverified (OneSSH):** Undocumented OneSSH binary formats, `libedge.so` native exports, `cloud.onessh.net` API schemas, and proprietary handshakes. MyTunnel **never** guesses or fabricates these.

---

## 2. Native Library Investigation (`libedge.so`, `libhev-socks5-tunnel.so`, `libxray.so`)

### A. `libedge.so` (OneSSH Edge Native Library)
- **Observed Evidence:** Present in the OneSSH APK alongside strings `"Edge SSH"`, `"SOCKS5"`, `"HTTP proxy"`, and `"TLS"`.
- **Supported ABIs & Dependencies:** Exact ELF ABI matrix, linked shared libraries, exported JNI/C symbol table, and struct layouts of the proprietary OneSSH binary have **not** been recovered.
- **Handshake / Config / Lifecycle / Memory / Errors:** Completely unknown. Decompiled source code is not available.
- **Legal & Technical Integrability:** **Cannot** legally or technically be integrated into MyTunnel as a proprietary closed-source blob without source/specification or license authorization. Therefore, `com.mytunnel.tunnel.edge.UnsupportedOneSshTransport` explicitly blocks `EdgeTransportMode.ONESSH_PROPRIETARY_UNKNOWN` with `EdgeErrorCategory.PROTOCOL_UNSUPPORTED` rather than guessing `libedge.so` function names or spoofing OneSSH protocol frames.

### B. `libhev-socks5-tunnel.so` (`heiher/hev-socks5-tunnel`)
- **Observed OneSSH Symbols:**
  - `hev_config_init_from_file`
  - `hev_config_init_from_str`
  - `hev_config_get_socks5_server`
- **Verified Integration in MyTunnel:**
  - MyTunnel compiles `libhev-socks5-tunnel.so` directly from open-source upstream (`https://github.com/heiher/hev-socks5-tunnel.git`, LGPL-3.0 / MIT-compatible components per upstream repository) via `.github/workflows/build.yml` (`ndk-build`, `APP_PLATFORM=android-24`) for ABIs: **`arm64-v8a`**, **`armeabi-v7a`**, **`x86_64`**.
  - **Verified JNI Contract (`app/src/main/java/hev/htproxy/TProxyService.kt`):**
    - `TProxyStartService(configPath: String, fd: Int)`
    - `TProxyStopService()`
    - `TProxyGetStats(): LongArray` (returns `[tx_packets, tx_bytes, rx_packets, rx_bytes]`)
  - **Config Format:** YAML configuration file (`hev.yml` / `hev_edge.yml`) specifying `tunnel.mtu` (`8500`), TUN `ipv4`/`ipv6`, `socks5.address` (`127.0.0.1`), `socks5.port`, `socks5.udp` (`tcp` or `udp`), `mapdns`, and `misc.connect-timeout`.
  - **Lifecycle & Memory Ownership:** Started with the `ParcelFileDescriptor.fd` owned by Android's `VpnService`; stopped cleanly via `TProxyService.stopSafely()` followed by closing the TUN `ParcelFileDescriptor` so the native worker thread exits cleanly before file descriptor release. Java/Kotlin falls back safely (`isNativeLoaded = false`) when native `.so` files are absent (e.g. JVM Robolectric or debug local proxy builds).
  - **Unverified OneSSH Differences:** Whether OneSSH compiled a forked `hev-socks5-tunnel` with custom patches or `hev_config_init_from_str` in-memory YAML/string injection has not been verified from the OneSSH APK alone.

### C. `libxray.so` (`XTLS/Xray-core`)
- **Observed Evidence:** Present in OneSSH APK alongside V2Ray/Shadowsocks crypto strings (`2022-blake3-aes-128-gcm`, `2022-blake3-aes-256-gcm`).
- **Verified Integration in MyTunnel:**
  - Built directly from upstream `XTLS/Xray-core` (MPL-2.0 open-source license) in `.github/workflows/build.yml` using Go + Android NDK Clang (`CGO_ENABLED=1 GOOS=android`, `-ldflags="-s -w -buildid= -checklinkname=0"`) for **`arm64-v8a`**, **`armeabi-v7a`**, and **`x86_64`**.
  - **Execution Model:** Executed as a sandboxed child process (`ProcessBuilder(binary, "run", "-c", "xray.json")`) with `XRAY_LOCATION_ASSET=filesDir`, monitored by `XrayEngine` (waiting for SOCKS5 port readiness up to 10s, streaming warnings/errors, and tearing down via `process.destroy()`). Zero custom JNI glue required; process isolation avoids native Go runtime signal conflicts inside ART.
  - **Unknown OneSSH Relationship:** Whether OneSSH invokes `libxray.so` via JNI (`libgojni`) or child process, or chains `libedge.so` with `libxray.so`, is unknown.

---

## 3. Independently Implemented MyTunnel Edge Architecture (`com.mytunnel.tunnel.*`)

Because OneSSH's proprietary `libedge.so` protocol is unknown, MyTunnel implements a clean, modular, strictly documented Edge architecture separated from normal SSH (`SshTunnelEngine`) and Xray (`XrayEngine`):

```
Android Apps
   │
   ▼  (VpnService TUN + libhev-socks5-tunnel.so)
HevVpnController / TunnelService
   │  (protect(socket) prevents routing loops; NetworkCallback monitors network shifts)
   ▼  (127.0.0.1:1080 SOCKS5 / 127.0.0.1:8080 HTTP)
Socks5Engine / HttpProxyEngine  (com.mytunnel.tunnel.proxy)
   │  (EdgeStreamOpener)
   ▼
EdgeEngine + EdgeConnection     (com.mytunnel.tunnel.edge)
   │  ├─ DocumentedEdgeSshWsTransport   (TLS + SNI/Host + HTTP/1.1 Upgrade + OpenSSH session + probe)
   │  └─ DocumentedEdgeConnectTransport (TLS + SNI/Host + Bearer/Basic HTTP CONNECT + probe)
   ▼
Remote Compatible Server (OpenSSH + WS/Nginx CDN edge, OR /edge-server/server.js)
   │
   ▼
Internet
```

### Security, Validation, & Lifecycle Guarantees
1. **Strict Separation:** `EdgeConfig` contains only Edge parameters (`edgeHost`, `edgePort`, `useTls`, `sni`, `httpHostHeader`, `upgradePath`, `bypassSniHostMatching`, `fakeSniEnabled`, `transportMode`, `verifyTlsCertificates`, timeouts, `expiresAtMillis`, `credentialRefId`).
2. **Encrypted Credential Storage:** `EdgeCredentialStore` persists Edge secrets with Android Keystore AES-256-GCM (`CloudCryptoManager.encryptLocalState` / `decryptLocalState`) inside a canonicalized `filesDir/edge_creds/` sandbox.
3. **Strict TLS by Default:** `verifyTlsCertificates` defaults to `true`. `bypassSniHostMatching` only relaxes TLS endpoint hostname matching when SNI and HTTP `Host` are intentionally separated, while continuing X.509 chain verification unless explicitly disabled.
4. **No Fake "Connected" State:** `EdgeEngine` stays in `CONNECTING` / `VERIFYING_TUNNEL` until `EdgeConnection.verifyConnectivity()` establishes a genuine remote forwarded TCP stream (`probeHost:probePort`). Failures report exact `EdgeErrorCategory` values (`DNS_FAILURE`, `TCP_CONNECT_TIMEOUT`, `TLS_VERIFICATION_FAILED`, `HTTP_UPGRADE_FAILED`, `AUTH_FAILED`, `PROTOCOL_UNSUPPORTED`, `CONNECTIVITY_VERIFICATION_FAILED`).
5. **Redacted Diagnostics:** `EdgeDiagnosticsCollector` automatically masks `Bearer`, `Basic`, `Authorization`, and known credential secrets before rendering diagnostics text.

---

## 4. Unknown Investigation Items (Explicitly Not Guessed)

1. Exact C/JNI function exports, struct arguments, and entrypoints inside OneSSH's `libedge.so`.
2. Exact binary handshake, framing, padding, or multiplexing wire format used by OneSSH's Edge SSH client and server.
3. Exact authentication/key-exchange protocol between OneSSH's Edge client and its backend server.
4. Which of the APK-wide cipher strings (`AES/GCM/NoPadding`, `AES/CBC/NoPadding`, `AES/CTR/NoPadding`) belong to config storage vs. `libedge.so` vs. `libxray.so` (where `2022-blake3-aes-*-gcm` corresponds to Shadowsocks 2022).
5. Exact role and threading/invocation boundary between `libedge.so` and `libxray.so` inside OneSSH.
6. Exact `libhev-socks5-tunnel.so` C parameter schema used by OneSSH for `hev_config_init_from_file`, `hev_config_init_from_str`, and `hev_config_get_socks5_server`.
7. Exact server-side Edge proxy/CDN relay software or custom daemon operated by OneSSH.
8. Exact OneSSH hardware-ID (`X-OneSSH-Device`, `onessh_device_v2`, `onessh-hwid:`) derivation and validation algorithms on `cloud.onessh.net`.
9. Exact REST schema, signatures, and cryptographic envelope keys for `cloud.onessh.net` endpoints (`/api/export`, `/api/wrap/`, `/api/device`, `/api/notice`, `/api/update`).
10. Exact OneSSH `.onessh` config parser version differences when hardware-locked by OneSSH's server.
