'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const net = require('node:net');
const http = require('node:http');
const { createEdgeServer } = require('../server');

test('edge server enforces auth, reports health, and tunnels CONNECT traffic to upstream echo server', async () => {
  process.env.ALLOW_LOCAL_TARGETS = '1';

  const echoServer = net.createServer((sock) => {
    sock.on('data', (chunk) => sock.write(Buffer.concat([Buffer.from('ECHO:'), chunk])));
  });
  await new Promise((resolve) => echoServer.listen(0, '127.0.0.1', resolve));
  const echoPort = echoServer.address().port;

  const edgeServer = createEdgeServer({ token: 'secret-edge-token', banner: 'Edge-OK' });
  await new Promise((resolve) => edgeServer.listen(0, '127.0.0.1', resolve));
  const edgePort = edgeServer.address().port;

  try {
    // 1. Rejects missing auth on /edge/health
    const unauth = await new Promise((resolve, reject) => {
      http.get(`http://127.0.0.1:${edgePort}/edge/health`, (res) => {
        res.resume();
        resolve(res.statusCode);
      }).on('error', reject);
    });
    assert.equal(unauth, 401);

    // 2. Accepts valid Bearer token on /edge/health
    const okRes = await new Promise((resolve, reject) => {
      http.get(`http://127.0.0.1:${edgePort}/edge/health`, {
        headers: { Authorization: 'Bearer secret-edge-token', Host: 'backend.example.com' }
      }, (res) => {
        let body = '';
        res.on('data', (c) => { body += c; });
        res.on('end', () => resolve({ status: res.statusCode, json: JSON.parse(body) }));
      }).on('error', reject);
    });
    assert.equal(okRes.status, 200);
    assert.equal(okRes.json.protocol, 'mytunnel-edge-connect-v1');
    assert.equal(okRes.json.hostHeaderSeen, 'backend.example.com');

    // 3. Tunnels real bytes via CONNECT through edge server to echoServer
    const echoed = await new Promise((resolve, reject) => {
      const sock = net.connect(edgePort, '127.0.0.1', () => {
        sock.write(
          `CONNECT 127.0.0.1:${echoPort} HTTP/1.1\r\n` +
          `Host: backend.example.com\r\n` +
          `Authorization: Bearer secret-edge-token\r\n\r\n`
        );
      });
      let state = 0;
      let buf = '';
      sock.on('data', (chunk) => {
        buf += chunk.toString('utf8');
        if (state === 0 && buf.includes('\r\n\r\n')) {
          const [hdr, rest] = buf.split('\r\n\r\n');
          assert.ok(hdr.startsWith('HTTP/1.1 200'));
          state = 1;
          buf = rest || '';
          sock.write('ping-edge');
        } else if (state === 1 && buf.includes('ECHO:ping-edge')) {
          sock.destroy();
          resolve(buf);
        }
      });
      sock.on('error', reject);
    });
    assert.ok(echoed.includes('ECHO:ping-edge'));
  } finally {
    delete process.env.ALLOW_LOCAL_TARGETS;
    await new Promise((resolve) => edgeServer.close(resolve));
    await new Promise((resolve) => echoServer.close(resolve));
  }
});
