'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const { createCloudServer } = require('../server');

function requestJson(baseUrl, method, urlPath, body = null, headers = {}) {
  return new Promise((resolve, reject) => {
    const url = new URL(urlPath, baseUrl);
    const data = body == null ? null : Buffer.from(JSON.stringify(body), 'utf8');
    const req = http.request(
      url,
      {
        method,
        headers: {
          ...(data ? { 'Content-Type': 'application/json', 'Content-Length': data.length } : {}),
          ...headers,
        },
      },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          let json = null;
          try {
            json = text ? JSON.parse(text) : null;
          } catch {
            json = null;
          }
          resolve({ status: res.statusCode, headers: res.headers, body: json, raw: text });
        });
      }
    );
    req.on('error', reject);
    if (data) req.write(data);
    req.end();
  });
}

function aesGcmEncrypt(plaintext, password) {
  const salt = crypto.randomBytes(16);
  const iv = crypto.randomBytes(12);
  const key = crypto.pbkdf2Sync(password, salt, 10000, 32, 'sha256');
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const enc = Buffer.concat([cipher.update(plaintext, 'utf8'), cipher.final()]);
  const tag = cipher.getAuthTag();
  return JSON.stringify({
    fmt: 'mytunnel',
    v: 1,
    enc: true,
    kdf: 'pbkdf2-sha256',
    iter: 10000,
    salt: salt.toString('base64'),
    iv: iv.toString('base64'),
    data: Buffer.concat([enc, tag]).toString('base64'),
  });
}

function aesGcmDecrypt(envelopeJson, password) {
  const obj = JSON.parse(envelopeJson);
  const salt = Buffer.from(obj.salt, 'base64');
  const iv = Buffer.from(obj.iv, 'base64');
  const combined = Buffer.from(obj.data, 'base64');
  const ct = combined.subarray(0, combined.length - 16);
  const tag = combined.subarray(combined.length - 16);
  const key = crypto.pbkdf2Sync(password, salt, obj.iter, 32, 'sha256');
  const decipher = crypto.createDecipheriv('aes-256-gcm', key, iv);
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(ct), decipher.final()]).toString('utf8');
}

async function startHarness(extraOpts = {}) {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'mytunnel-cloud-test-'));
  const dataFile = path.join(tmpDir, 'store.json');
  let fakeNow = 1_766_400_000_000;
  const ctx = createCloudServer({
    dataFile,
    adminToken: 'test-bearer-secret-token',
    signingSecret: 'test-signing-secret',
    nowFn: () => fakeNow,
    ...extraOpts,
  });
  await new Promise((r) => ctx.server.listen(0, '127.0.0.1', r));
  const addr = ctx.server.address();
  const baseUrl = `http://127.0.0.1:${addr.port}`;
  return {
    baseUrl,
    ctx,
    setNow: (ms) => {
      fakeNow = ms;
    },
    getNow: () => fakeNow,
    cleanup: async () => {
      await new Promise((r) => ctx.server.close(r));
      fs.rmSync(tmpDir, { recursive: true, force: true });
    },
  };
}

test('Section 19.10 Acceptance Suite (MyTunnel Cloud Backend)', async (t) => {
  const h = await startHarness();
  t.after(async () => h.cleanup());

  const authHeaders = { Authorization: 'Bearer test-bearer-secret-token' };
  const sampleProfile = {
    type: 'edge_ssh',
    name: 'SG Edge Bypass',
    sshHost: 'origin.example.net',
    sshPort: 22,
    username: 'tunnel_user',
    password: 'super_secret_password_991',
    edgeAddress: '104.16.1.2',
    edgePort: 443,
    edgeUseTls: true,
    edgeSni: 'cdn.allowed.example',
    edgeHost: 'origin.example.net',
    edgeBypass: true,
  };
  const encryptedBlob = aesGcmEncrypt(JSON.stringify(sampleProfile), 'vault-pass-123');

  let uploadedCode = '';

  await t.test('1-2. Upload encrypted configuration & receive real server-generated code', async () => {
    // Reject unauthenticated upload first
    const unauth = await requestJson(h.baseUrl, 'POST', '/api/configs', {
      payloadJson: encryptedBlob,
      encrypted: true,
    });
    assert.equal(unauth.status, 401);

    const res = await requestJson(
      h.baseUrl,
      'POST',
      '/api/configs',
      {
        payloadJson: encryptedBlob,
        encrypted: true,
        note: 'SG Test',
        expiresAtMillis: h.getNow() + 60_000,
        allowedDeviceIds: ['device_alpha_001'],
        lockedFlags: {
          hideCredentials: true,
          disableEditing: true,
          disableSharing: false,
          requireMobileData: false,
        },
      },
      authHeaders
    );
    assert.equal(res.status, 201);
    assert.match(res.body.code, /^[A-Za-z0-9_-]{8}$/);
    assert.ok(res.body.signature);
    uploadedCode = res.body.code;
  });

  await t.test('3-5, 11. Import via code on authorised device, decrypt, and preserve all fields', async () => {
    const res = await requestJson(
      h.baseUrl,
      'GET',
      `/api/configs/${uploadedCode}`,
      null,
      { 'X-Device-Id': 'device_alpha_001' }
    );
    assert.equal(res.status, 200);
    assert.equal(res.body.encrypted, true);
    assert.equal(res.body.lockedFlags.hideCredentials, true);
    // Ciphertext remains encrypted in transit
    assert.equal(res.body.payloadJson.includes('super_secret_password_991'), false);

    // Wrong password fails decryption
    assert.throws(() => aesGcmDecrypt(res.body.payloadJson, 'wrong-password'));

    // Correct password restores exact original profile
    const restored = JSON.parse(aesGcmDecrypt(res.body.payloadJson, 'vault-pass-123'));
    assert.deepEqual(restored, sampleProfile);
  });

  await t.test('6. Reject invalid or missing cloud code', async () => {
    const invalidFormat = await requestJson(h.baseUrl, 'GET', '/api/configs/!@');
    assert.equal(invalidFormat.status, 400);
    assert.equal(invalidFormat.body.error, 'Invalid cloud code');

    const missing = await requestJson(h.baseUrl, 'GET', '/api/configs/Missing01');
    assert.equal(missing.status, 404);
    assert.equal(missing.body.error, 'Configuration not found');
  });

  await t.test('9. Enforce device restrictions', async () => {
    const denied = await requestJson(
      h.baseUrl,
      'GET',
      `/api/configs/${uploadedCode}`,
      null,
      { 'X-Device-Id': 'device_rogue_999' }
    );
    assert.equal(denied.status, 403);
    assert.equal(denied.body.error, 'Device not authorised');
  });

  await t.test('8. Reject tampered or invalidly signed configuration', async () => {
    const stored = h.ctx.store.state.configs[uploadedCode];
    const origNote = stored.note;
    stored.note = 'Tampered Note';
    const tampered = await requestJson(
      h.baseUrl,
      'GET',
      `/api/configs/${uploadedCode}`,
      null,
      { 'X-Device-Id': 'device_alpha_001' }
    );
    assert.equal(tampered.status, 422);
    assert.equal(tampered.body.error, 'Invalid signature');
    stored.note = origNote;
  });

  await t.test('7. Reject expired configuration using server time', async () => {
    h.setNow(h.getNow() + 120_000);
    const expired = await requestJson(
      h.baseUrl,
      'GET',
      `/api/configs/${uploadedCode}`,
      null,
      { 'X-Device-Id': 'device_alpha_001' }
    );
    assert.equal(expired.status, 410);
    assert.equal(expired.body.error, 'Configuration expired');
  });

  await t.test('12. Audit logs never contain passwords, raw tokens, or credentials', async () => {
    const audit = await requestJson(h.baseUrl, 'GET', '/api/audit', null, authHeaders);
    assert.equal(audit.status, 200);
    const serialized = JSON.stringify(audit.body);
    assert.equal(serialized.includes('super_secret_password_991'), false);
    assert.equal(serialized.includes('test-bearer-secret-token'), false);
    assert.equal(serialized.includes('vault-pass-123'), false);
  });

  await t.test('Delete & health endpoints behave accurately', async () => {
    const health = await requestJson(h.baseUrl, 'GET', '/api/health');
    assert.equal(health.status, 200);
    assert.equal(health.body.status, 'ok');

    const del = await requestJson(h.baseUrl, 'DELETE', `/api/configs/${uploadedCode}`, null, authHeaders);
    assert.equal(del.status, 200);
    assert.equal(del.body.deleted, true);
  });
});
