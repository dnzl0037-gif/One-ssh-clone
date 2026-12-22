# MyTunnel Cloud Backend (Standalone)

Self-hosted reference backend for **MyTunnel** cloud configuration sharing, expiry enforcement, device allowlists, signature verification, in-app update manifests, and user notices.

> **Isolation guarantee:** This backend is completely independent of OneSSH (`cloud.onessh.net`). Do not point MyTunnel's backend to third-party domains.

---

## Quick Start

Requires **Node.js 18+** (zero third-party npm dependencies).

```bash
cd cloud-backend
MYTUNNEL_CLOUD_TOKEN="replace-with-strong-secret" \
MYTUNNEL_SIGNING_SECRET="replace-with-hmac-secret" \
PORT=8787 \
node server.js
```

Deploy behind a TLS reverse proxy (Nginx, Caddy, Cloudflare) so the Android app connects exclusively via **HTTPS** (`https://your-cloud.example.com`).

---

## Environment Variables

| Variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `8787` | Listen port |
| `HOST` | `0.0.0.0` | Bind address |
| `SERVER_NAME` | `MyTunnel Cloud Server` | Reported in `/api/health` and diagnostics |
| `MYTUNNEL_CLOUD_TOKEN` | _(empty = open dev mode)_ | Bearer token required for uploads, deletes, device registration, and `/api/audit` |
| `MYTUNNEL_SIGNING_SECRET` | _random 32 bytes per process_ | HMAC-SHA256 key used to sign uploaded config envelopes |
| `DATA_FILE` | `./data/cloud-store.json` | JSON file storing configs, registered devices, and redacted audit events |
| `RATE_LIMIT_WINDOW_MS` | `60000` | Fixed rate-limit window (ms) |
| `RATE_LIMIT_MAX` | `120` | Requests per IP per window |
| `LATEST_VERSION_CODE` | `1` | Returned by `GET /api/update` |
| `LATEST_VERSION_NAME` | `1.0.0` | Returned by `GET /api/update` |
| `LATEST_APK_URL` | `""` | HTTPS download URL of release APK |
| `LATEST_RELEASE_NOTES` | `Initial MyTunnel release` | Changelog text displayed in What's New |

---

## API Endpoint Reference

### 1. `GET /api/health`
- **Auth:** None (Public)
- **Response (`200 OK`):**
```json
{
  "status": "ok",
  "serverName": "MyTunnel Cloud Server",
  "version": "1.0.0",
  "configCount": 3,
  "authRequired": true,
  "serverTimeMillis": 1766400000000
}
```

### 2. `GET /api/update`
- **Auth:** None (Public)
- **Response (`200 OK`):**
```json
{
  "versionCode": 2,
  "versionName": "1.1.0",
  "url": "https://your-cloud.example.com/downloads/MyTunnel-1.1.0.apk",
  "notes": "Added Fronted TLS mode and Cloud Diagnostics.",
  "serverName": "MyTunnel Cloud Server",
  "serverVersion": "1.0.0",
  "serverTimeMillis": 1766400000000
}
```

### 3. `GET /api/notice`
- **Auth:** None (Public)
- **Response (`200 OK`):**
```json
{
  "id": "welcome-v1",
  "title": "Maintenance Window",
  "message": "Server upgraded cleanly.",
  "serverTimeMillis": 1766400000000
}
```

### 4. `POST /api/devices/register`
- **Auth:** `Authorization: Bearer <MYTUNNEL_CLOUD_TOKEN>` (when configured)
- **Request:**
```json
{
  "deviceId": "a1b2c3d4e5f6g7h8",
  "label": "Pixel 8"
}
```
- **Response (`200 OK`):**
```json
{
  "registered": true,
  "deviceId": "a1b2c3d4e5f6g7h8",
  "registeredAtMillis": 1766400000000,
  "serverTimeMillis": 1766400000000
}
```

### 5. `POST /api/configs`
- **Auth:** `Authorization: Bearer <MYTUNNEL_CLOUD_TOKEN>` (when configured)
- **Request:**
```json
{
  "payloadJson": "{ ... }",
  "encrypted": true,
  "note": "Singapore Edge profile",
  "expiresAtMillis": 1766999999000,
  "allowedDeviceIds": ["a1b2c3d4e5f6g7h8"],
  "lockedFlags": {
    "hideCredentials": true,
    "disableEditing": true,
    "disableSharing": true,
    "requireMobileData": false
  }
}
```
- **Response (`201 Created`):**
```json
{
  "code": "M6ytw37R",
  "id": "uuid",
  "sharePath": "/api/configs/M6ytw37R",
  "expiresAtMillis": 1766999999000,
  "signature": "<base64 HMAC-SHA256>",
  "signatureAlgorithm": "HMAC-SHA256",
  "serverTimeMillis": 1766400000000
}
```

### 6. `GET /api/configs/{code}`
- **Auth:** None (protected by cloud code knowledge, optional `X-Device-Id` restriction, expiry, and AES-GCM password)
- **Headers:** `X-Device-Id: <installation-device-id>`
- **Response (`200 OK`):** Full envelope with `payloadJson`, `encrypted`, `note`, `expiresAtMillis`, `allowedDeviceIds`, `lockedFlags`, `createdAtMillis`, `signature`, `signatureAlgorithm`, `serverTimeMillis`.
- **Errors:** `400 Invalid cloud code`, `403 Device not authorised`, `404 Configuration not found`, `410 Configuration expired`, `422 Invalid signature`.

### 7. `GET /api/configs/{code}/status`
- **Auth:** None
- **Response (`200 OK`):** Metadata (`exists`, `expired`, `deviceRestricted`, `lockedFlags`, `signatureValid`, `serverTimeMillis`) without credentials.

### 8. `DELETE /api/configs/{code}`
- **Auth:** `Authorization: Bearer <MYTUNNEL_CLOUD_TOKEN>` (when configured)
- **Response (`200 OK`):** `{ "deleted": true, "code": "...", "serverTimeMillis": ... }`

### 9. `GET /api/audit`
- **Auth:** `Authorization: Bearer <MYTUNNEL_CLOUD_TOKEN>` (when configured)
- **Response (`200 OK`):** Redacted audit trail containing timestamps, action names, cloud codes, device IDs, and outcomes — **never** passwords, tokens, private keys, or raw config payloads.

---

## Running Acceptance Tests

```bash
cd cloud-backend
node --test test/acceptance.test.js
```
