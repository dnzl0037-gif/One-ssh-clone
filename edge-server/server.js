'use strict';

const http = require('node:http');
const https = require('node:https');
const net = require('node:net');
const fs = require('node:fs');
const crypto = require('node:crypto');

function constantTimeEqual(a, b) {
  const bufA = Buffer.from(String(a || ''), 'utf8');
  const bufB = Buffer.from(String(b || ''), 'utf8');
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function isDisallowedTargetHost(host) {
  const h = String(host || '').trim().toLowerCase();
  if (!h) return true;
  if (process.env.ALLOW_LOCAL_TARGETS === '1') return false;
  if (h === 'localhost' || h === '::1' || h === '0.0.0.0') return true;
  if (/^127\./.test(h)) return true;
  if (/^10\./.test(h)) return true;
  if (/^192\.168\./.test(h)) return true;
  if (/^169\.254\./.test(h)) return true;
  const m172 = h.match(/^172\.(\d+)\./);
  if (m172) {
    const oct = Number(m172[1]);
    if (oct >= 16 && oct <= 31) return true;
  }
  return false;
}

function verifyAuth(headers, expectedToken) {
  if (!expectedToken) return true;
  const xEdge = headers['x-edge-token'];
  if (xEdge && constantTimeEqual(xEdge, expectedToken)) return true;
  const auth = headers['authorization'] || headers['proxy-authorization'] || '';
  if (auth.startsWith('Bearer ')) {
    return constantTimeEqual(auth.slice(7).trim(), expectedToken);
  }
  if (auth.startsWith('Basic ')) {
    const decoded = Buffer.from(auth.slice(6).trim(), 'base64').toString('utf8');
    const idx = decoded.indexOf(':');
    const secret = idx >= 0 ? decoded.slice(idx + 1) : decoded;
    return constantTimeEqual(secret, expectedToken);
  }
  return false;
}

function parseConnectAuthority(rawTarget) {
  const target = String(rawTarget || '').trim();
  if (target.startsWith('[')) {
    const end = target.indexOf(']');
    if (end <= 1) return null;
    const host = target.slice(1, end);
    const port = Number(target.slice(end + 2));
    if (!Number.isInteger(port) || port < 1 || port > 65535) return null;
    return { host, port };
  }
  const idx = target.lastIndexOf(':');
  if (idx <= 0) return null;
  const host = target.slice(0, idx);
  const port = Number(target.slice(idx + 1));
  if (!host || !Number.isInteger(port) || port < 1 || port > 65535) return null;
  return { host, port };
}

function createEdgeServer(options = {}) {
  const token = options.token || process.env.EDGE_AUTH_TOKEN || '';
  const banner = options.banner || 'MyTunnel Documented Edge Server v1';
  const tlsCert = options.tlsCert || null;
  const tlsKey = options.tlsKey || null;

  const requestHandler = (req, res) => {
    const path = (req.url || '/').split('?')[0];
    if (!verifyAuth(req.headers, token)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: 'Unauthorized' }));
      return;
    }
    if (req.method === 'GET' && (path === '/edge/health' || path === '/health' || path === '/')) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({
        status: 'ok',
        protocol: 'mytunnel-edge-connect-v1',
        hostHeaderSeen: req.headers.host || '',
        banner
      }));
      return;
    }
    res.writeHead(404, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ error: 'Not found' }));
  };

  const server = (tlsCert && tlsKey)
    ? https.createServer({ cert: tlsCert, key: tlsKey }, requestHandler)
    : http.createServer(requestHandler);

  server.on('connect', (req, clientSocket, head) => {
    if (!verifyAuth(req.headers, token)) {
      clientSocket.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n');
      clientSocket.destroy();
      return;
    }
    const target = parseConnectAuthority(req.url);
    if (!target || isDisallowedTargetHost(target.host)) {
      clientSocket.write('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n');
      clientSocket.destroy();
      return;
    }

    const upstream = net.connect({ host: target.host, port: target.port, timeout: 10000 }, () => {
      clientSocket.write('HTTP/1.1 200 Connection Established\r\n\r\n');
      if (head && head.length > 0) upstream.write(head);
      upstream.pipe(clientSocket);
      clientSocket.pipe(upstream);
    });

    const cleanup = () => {
      upstream.destroy();
      clientSocket.destroy();
    };
    upstream.on('error', () => {
      if (!clientSocket.destroyed) {
        clientSocket.write('HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n');
      }
      cleanup();
    });
    upstream.on('timeout', cleanup);
    clientSocket.on('error', cleanup);
  });

  return server;
}

if (require.main === module) {
  const port = Number(process.env.EDGE_PORT || 8443);
  const host = process.env.EDGE_BIND || '0.0.0.0';
  const certPath = process.env.EDGE_TLS_CERT || '';
  const keyPath = process.env.EDGE_TLS_KEY || '';
  const tlsCert = certPath ? fs.readFileSync(certPath, 'utf8') : null;
  const tlsKey = keyPath ? fs.readFileSync(keyPath, 'utf8') : null;

  const srv = createEdgeServer({ tlsCert, tlsKey });
  srv.listen(port, host, () => {
    const mode = tlsCert && tlsKey ? 'HTTPS' : 'HTTP';
    console.log(`MyTunnel Documented Edge Server (${mode}) listening on ${host}:${port}`);
  });
}

module.exports = { createEdgeServer };
