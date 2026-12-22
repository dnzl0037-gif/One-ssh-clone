#!/usr/bin/env node
'use strict';

const http = require('node:http');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');

const CODE_REGEX = /^[A-Za-z0-9_-]{4,32}$/;
const DEVICE_ID_REGEX = /^[A-Za-z0-9_-]{8,128}$/;
const CODE_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789';
const MAX_BODY_BYTES = 512 * 1024;

function generateCloudCode(length = 8) {
  const bytes = crypto.randomBytes(length);
  let out = '';
  for (let i = 0; i < length; i++) {
    out += CODE_ALPHABET[bytes[i] % CODE_ALPHABET.length];
  }
  return out;
}

function canonicalSigningInput(record) {
  const allowed = Array.isArray(record.allowedDeviceIds)
    ? [...record.allowedDeviceIds].sort().join(',')
    : '';
  const flags = record.lockedFlags && typeof record.lockedFlags === 'object'
    ? [
        Boolean(record.lockedFlags.hideCredentials),
        Boolean(record.lockedFlags.disableEditing),
        Boolean(record.lockedFlags.disableSharing),
        Boolean(record.lockedFlags.requireMobileData),
      ].join(',')
    : 'false,false,false,false';

  return [
    record.code,
    record.payloadJson,
    String(Boolean(record.encrypted)),
    record.note || '',
    record.expiresAtMillis == null ? '' : String(record.expiresAtMillis),
    allowed,
    flags,
    String(record.createdAtMillis),
  ].join('\n');
}

function signRecord(record, secretBuffer) {
  const mac = crypto.createHmac('sha256', secretBuffer);
  mac.update(canonicalSigningInput(record), 'utf8');
  return mac.digest('base64');
}

function verifyRecordSignature(record, secretBuffer) {
  if (!record || typeof record.signature !== 'string') return false;
  const expected = signRecord(record, secretBuffer);
  const a = Buffer.from(expected, 'utf8');
  const b = Buffer.from(record.signature, 'utf8');
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function timingSafeBearerMatch(headerValue, expectedToken) {
  if (!expectedToken) return true;
  if (typeof headerValue !== 'string' || !headerValue.startsWith('Bearer ')) return false;
  const provided = headerValue.slice('Bearer '.length).trim();
  const a = Buffer.from(provided, 'utf8');
  const b = Buffer.from(expectedToken, 'utf8');
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function createStore(dataFile) {
  const empty = {
    devices: {},
    configs: {},
    audit: [],
  };
  let state = empty;
  if (dataFile && fs.existsSync(dataFile)) {
    try {
      const parsed = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
      if (parsed && typeof parsed === 'object') {
        state = {
          devices: parsed.devices || {},
          configs: parsed.configs || {},
          audit: Array.isArray(parsed.audit) ? parsed.audit : [],
        };
      }
    } catch {
      state = empty;
    }
  }

  function save() {
    if (!dataFile) return;
    const dir = path.dirname(dataFile);
    if (!fs.existsSync(dir)) fs.mkdirSync(dir, { recursive: true });
    const tmp = `${dataFile}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(state, null, 2), 'utf8');
    fs.renameSync(tmp, dataFile);
  }

  return {
    get state() {
      return state;
    },
    save,
  };
}

function sendJson(res, statusCode, payload, extraHeaders = {}) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    ...extraHeaders,
  });
  res.end(body);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', (chunk) => {
      total += chunk.length;
      if (total > MAX_BODY_BYTES) {
        reject(new Error('PAYLOAD_TOO_LARGE'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8').trim();
      if (!raw) return resolve({});
      try {
        resolve(JSON.parse(raw));
      } catch {
        reject(new Error('INVALID_JSON'));
      }
    });
    req.on('error', reject);
  });
}

function createCloudServer(options = {}) {
  const nowFn = options.nowFn || (() => Date.now());
  const serverName = options.serverName || process.env.SERVER_NAME || 'MyTunnel Cloud Server';
  const serverVersion = options.serverVersion || '1.0.0';
  const adminToken = options.adminToken !== undefined
    ? options.adminToken
    : (process.env.MYTUNNEL_CLOUD_TOKEN || '');
  const rawSecret = options.signingSecret || process.env.MYTUNNEL_SIGNING_SECRET;
  const signingSecret = rawSecret
    ? crypto.createHash('sha256').update(rawSecret, 'utf8').digest()
    : crypto.randomBytes(32);

  const dataFile = options.dataFile !== undefined
    ? options.dataFile
    : (process.env.DATA_FILE || path.join(__dirname, 'data', 'cloud-store.json'));
  const store = createStore(dataFile);

  const rateWindowMs = Number(options.rateWindowMs || process.env.RATE_LIMIT_WINDOW_MS || 60_000);
  const rateMax = Number(options.rateMax || process.env.RATE_LIMIT_MAX || 120);
  const rateMap = new Map();

  const updateInfo = options.updateInfo || {
    versionCode: Number(process.env.LATEST_VERSION_CODE || 1),
    versionName: process.env.LATEST_VERSION_NAME || '1.0.0',
    url: process.env.LATEST_APK_URL || '',
    notes: process.env.LATEST_RELEASE_NOTES || 'Initial MyTunnel release',
  };

  const noticeInfo = options.noticeInfo || {
    id: process.env.NOTICE_ID || 'welcome-v1',
    title: process.env.NOTICE_TITLE || 'MyTunnel Cloud Ready',
    message: process.env.NOTICE_MESSAGE || 'Connected to self-hosted MyTunnel Cloud backend.',
  };

  function checkRateLimit(req) {
    const ip = req.socket?.remoteAddress || 'unknown';
    const t = nowFn();
    const entry = rateMap.get(ip);
    if (!entry || t - entry.windowStart >= rateWindowMs) {
      rateMap.set(ip, { windowStart: t, count: 1 });
      return true;
    }
    entry.count += 1;
    return entry.count <= rateMax;
  }

  function recordAudit(action, details = {}) {
    // Strictly avoid logging payloadJson, credentials, passwords, or raw tokens.
    const entry = {
      ts: nowFn(),
      action,
      code: details.code || undefined,
      deviceId: details.deviceId || undefined,
      outcome: details.outcome || 'ok',
    };
    store.state.audit.push(entry);
    if (store.state.audit.length > 500) {
      store.state.audit = store.state.audit.slice(-500);
    }
    store.save();
  }

  const server = http.createServer(async (req, res) => {
    const reqUrl = new URL(req.url || '/', 'http://localhost');
    const pathname = reqUrl.pathname;
    const method = (req.method || 'GET').toUpperCase();
    const serverTimeMillis = nowFn();

    if (!checkRateLimit(req)) {
      recordAudit('rate_limited', { outcome: '429' });
      return sendJson(res, 429, {
        error: 'Rate limit exceeded',
        serverTimeMillis,
      }, { 'Retry-After': String(Math.ceil(rateWindowMs / 1000)) });
    }

    // 1. Health endpoint
    if (method === 'GET' && pathname === '/api/health') {
      return sendJson(res, 200, {
        status: 'ok',
        serverName,
        version: serverVersion,
        configCount: Object.keys(store.state.configs).length,
        authRequired: Boolean(adminToken),
        serverTimeMillis,
      });
    }

    // 2. In-app Update manifest endpoint
    if (method === 'GET' && pathname === '/api/update') {
      return sendJson(res, 200, {
        versionCode: updateInfo.versionCode,
        versionName: updateInfo.versionName,
        url: updateInfo.url,
        notes: updateInfo.notes,
        serverName,
        serverVersion,
        serverTimeMillis,
      });
    }

    // 3. Notices endpoint
    if (method === 'GET' && pathname === '/api/notice') {
      return sendJson(res, 200, {
        id: noticeInfo.id,
        title: noticeInfo.title,
        message: noticeInfo.message,
        serverTimeMillis,
      });
    }

    // 4. Device registration
    if (method === 'POST' && pathname === '/api/devices/register') {
      if (!timingSafeBearerMatch(req.headers.authorization, adminToken)) {
        recordAudit('device_register', { outcome: 'unauthorized' });
        return sendJson(res, 401, { error: 'Authentication failed', serverTimeMillis });
      }
      let body;
      try {
        body = await readJsonBody(req);
      } catch (err) {
        return sendJson(res, 400, { error: err.message, serverTimeMillis });
      }
      const deviceId = typeof body.deviceId === 'string' ? body.deviceId.trim() : '';
      if (!DEVICE_ID_REGEX.test(deviceId)) {
        return sendJson(res, 400, { error: 'Invalid deviceId format', serverTimeMillis });
      }
      const label = typeof body.label === 'string' ? body.label.trim().slice(0, 64) : '';
      store.state.devices[deviceId] = {
        deviceId,
        label,
        registeredAtMillis: serverTimeMillis,
      };
      recordAudit('device_register', { deviceId, outcome: 'ok' });
      return sendJson(res, 200, {
        registered: true,
        deviceId,
        registeredAtMillis: serverTimeMillis,
        serverTimeMillis,
      });
    }

    // 5. Upload configuration
    if (method === 'POST' && pathname === '/api/configs') {
      if (!timingSafeBearerMatch(req.headers.authorization, adminToken)) {
        recordAudit('config_upload', { outcome: 'unauthorized' });
        return sendJson(res, 401, { error: 'Authentication failed', serverTimeMillis });
      }
      let body;
      try {
        body = await readJsonBody(req);
      } catch (err) {
        return sendJson(res, err.message === 'PAYLOAD_TOO_LARGE' ? 413 : 400, {
          error: err.message,
          serverTimeMillis,
        });
      }

      const payloadJson = typeof body.payloadJson === 'string' ? body.payloadJson : '';
      if (!payloadJson.trim()) {
        return sendJson(res, 400, { error: 'payloadJson is required', serverTimeMillis });
      }
      // Verify JSON parses cleanly before accepting
      try {
        JSON.parse(payloadJson);
      } catch {
        return sendJson(res, 400, { error: 'Unsupported configuration format', serverTimeMillis });
      }

      let code = generateCloudCode(8);
      while (store.state.configs[code]) {
        code = generateCloudCode(8);
      }

      const allowedDeviceIds = Array.isArray(body.allowedDeviceIds)
        ? body.allowedDeviceIds
            .map((v) => (typeof v === 'string' ? v.trim() : ''))
            .filter((v) => DEVICE_ID_REGEX.test(v))
        : [];

      const expiresAtMillis =
        typeof body.expiresAtMillis === 'number' && Number.isFinite(body.expiresAtMillis) && body.expiresAtMillis > 0
          ? body.expiresAtMillis
          : null;

      const lockedFlags = body.lockedFlags && typeof body.lockedFlags === 'object'
        ? {
            hideCredentials: Boolean(body.lockedFlags.hideCredentials),
            disableEditing: Boolean(body.lockedFlags.disableEditing),
            disableSharing: Boolean(body.lockedFlags.disableSharing),
            requireMobileData: Boolean(body.lockedFlags.requireMobileData),
          }
        : {
            hideCredentials: false,
            disableEditing: false,
            disableSharing: false,
            requireMobileData: false,
          };

      const record = {
        code,
        id: crypto.randomUUID(),
        payloadJson,
        encrypted: Boolean(body.encrypted),
        note: typeof body.note === 'string' ? body.note.trim().slice(0, 200) : '',
        expiresAtMillis,
        allowedDeviceIds,
        lockedFlags,
        createdAtMillis: serverTimeMillis,
        signatureAlgorithm: 'HMAC-SHA256',
      };
      record.signature = signRecord(record, signingSecret);

      store.state.configs[code] = record;
      recordAudit('config_upload', { code, outcome: 'ok' });

      return sendJson(res, 201, {
        code: record.code,
        id: record.id,
        sharePath: `/api/configs/${record.code}`,
        expiresAtMillis: record.expiresAtMillis,
        signature: record.signature,
        signatureAlgorithm: record.signatureAlgorithm,
        serverTimeMillis,
      });
    }

    // 6. Status endpoint: GET /api/configs/:code/status
    const statusMatch = pathname.match(/^\/api\/configs\/([^/]+)\/status$/);
    if (method === 'GET' && statusMatch) {
      const code = decodeURIComponent(statusMatch[1]);
      if (!CODE_REGEX.test(code)) {
        return sendJson(res, 400, { error: 'Invalid cloud code', serverTimeMillis });
      }
      const record = store.state.configs[code];
      if (!record) {
        return sendJson(res, 404, { exists: false, error: 'Configuration not found', serverTimeMillis });
      }
      const expired = record.expiresAtMillis != null && serverTimeMillis > record.expiresAtMillis;
      const signatureValid = verifyRecordSignature(record, signingSecret);
      return sendJson(res, 200, {
        exists: true,
        code: record.code,
        id: record.id,
        encrypted: Boolean(record.encrypted),
        expired,
        expiresAtMillis: record.expiresAtMillis,
        deviceRestricted: Array.isArray(record.allowedDeviceIds) && record.allowedDeviceIds.length > 0,
        lockedFlags: record.lockedFlags,
        signatureValid,
        serverTimeMillis,
      });
    }

    // 7. Lookup & Import endpoint: GET /api/configs/:code
    const configMatch = pathname.match(/^\/api\/configs\/([^/]+)$/);
    if (configMatch && method === 'GET') {
      const code = decodeURIComponent(configMatch[1]);
      if (!CODE_REGEX.test(code)) {
        recordAudit('config_import', { code, outcome: 'invalid_code' });
        return sendJson(res, 400, { error: 'Invalid cloud code', serverTimeMillis });
      }
      const record = store.state.configs[code];
      if (!record) {
        recordAudit('config_import', { code, outcome: 'not_found' });
        return sendJson(res, 404, { error: 'Configuration not found', serverTimeMillis });
      }
      if (!verifyRecordSignature(record, signingSecret)) {
        recordAudit('config_import', { code, outcome: 'invalid_signature' });
        return sendJson(res, 422, { error: 'Invalid signature', serverTimeMillis });
      }
      if (record.expiresAtMillis != null && serverTimeMillis > record.expiresAtMillis) {
        recordAudit('config_import', { code, outcome: 'expired' });
        return sendJson(res, 410, { error: 'Configuration expired', serverTimeMillis });
      }

      const deviceId = String(req.headers['x-device-id'] || '').trim();
      if (Array.isArray(record.allowedDeviceIds) && record.allowedDeviceIds.length > 0) {
        if (!deviceId || !record.allowedDeviceIds.includes(deviceId)) {
          recordAudit('config_import', { code, deviceId, outcome: 'device_denied' });
          return sendJson(res, 403, { error: 'Device not authorised', serverTimeMillis });
        }
      }

      recordAudit('config_import', { code, deviceId: deviceId || undefined, outcome: 'ok' });
      return sendJson(res, 200, {
        code: record.code,
        id: record.id,
        payloadJson: record.payloadJson,
        encrypted: Boolean(record.encrypted),
        note: record.note || '',
        expiresAtMillis: record.expiresAtMillis,
        allowedDeviceIds: record.allowedDeviceIds || [],
        lockedFlags: record.lockedFlags,
        createdAtMillis: record.createdAtMillis,
        signature: record.signature,
        signatureAlgorithm: record.signatureAlgorithm,
        serverTimeMillis,
      });
    }

    // 8. Delete configuration: DELETE /api/configs/:code
    if (configMatch && method === 'DELETE') {
      if (!timingSafeBearerMatch(req.headers.authorization, adminToken)) {
        recordAudit('config_delete', { outcome: 'unauthorized' });
        return sendJson(res, 401, { error: 'Authentication failed', serverTimeMillis });
      }
      const code = decodeURIComponent(configMatch[1]);
      if (!CODE_REGEX.test(code)) {
        return sendJson(res, 400, { error: 'Invalid cloud code', serverTimeMillis });
      }
      if (!store.state.configs[code]) {
        return sendJson(res, 404, { error: 'Configuration not found', serverTimeMillis });
      }
      delete store.state.configs[code];
      recordAudit('config_delete', { code, outcome: 'ok' });
      return sendJson(res, 200, { deleted: true, code, serverTimeMillis });
    }

    // 9. Sanitized Audit Log (auth required)
    if (method === 'GET' && pathname === '/api/audit') {
      if (!timingSafeBearerMatch(req.headers.authorization, adminToken)) {
        return sendJson(res, 401, { error: 'Authentication failed', serverTimeMillis });
      }
      return sendJson(res, 200, { entries: store.state.audit, serverTimeMillis });
    }

    return sendJson(res, 404, { error: 'Endpoint not found', serverTimeMillis });
  });

  return {
    server,
    store,
    signingSecret,
  };
}

if (require.main === module) {
  const port = Number(process.env.PORT || 8787);
  const host = process.env.HOST || '0.0.0.0';
  const { server } = createCloudServer();
  server.listen(port, host, () => {
    console.log(`MyTunnel Cloud Server listening on http://${host}:${port}`);
  });
}

module.exports = {
  createCloudServer,
  canonicalSigningInput,
  signRecord,
  verifyRecordSignature,
};
