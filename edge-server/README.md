# MyTunnel Documented Edge Tunnel Server

An independent, documented Edge tunnel server companion for MyTunnel's `DocumentedEdgeConnectTransport` (`mytunnel-edge-connect-v1`).

**Scope Notice:** This is **not** a reverse-engineered OneSSH server and does **not** implement `libedge.so`. It provides an explicit, documented protocol over standard TLS/HTTP so MyTunnel's Edge engine works end-to-end with verified servers.

## Protocol Summary

1. **TLS & SNI / Host Separation**: Terminates TLS (or runs behind a CDN/TLS reverse proxy such as Nginx/Cloudflare) while inspecting the decrypted HTTP `Host` header for backend routing.
2. **Handshake & Authentication**:
   - `GET /edge/health` with `Authorization: Bearer <token>`, `X-Edge-Token: <token>`, or `Proxy-Authorization: Basic <base64>`.
   - Returns HTTP `200` JSON (`{"status":"ok","protocol":"mytunnel-edge-connect-v1"}`), or `401 Unauthorized`.
3. **Tunnel Forwarding & Connectivity Verification**:
   - `CONNECT <host>:<port> HTTP/1.1` with authentication header.
   - Server dials `<host>:<port>` and replies `200 Connection Established` **only** once the upstream TCP socket connects, allowing clients to verify real end-to-end connectivity before reporting connected.

## Running

```bash
EDGE_AUTH_TOKEN="your-secret-token" \
EDGE_TLS_CERT=/path/to/fullchain.pem \
EDGE_TLS_KEY=/path/to/privkey.pem \
EDGE_PORT=8443 \
node server.js
```

Run tests:

```bash
node --test test/edge-server.test.js
```
