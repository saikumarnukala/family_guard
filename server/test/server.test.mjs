import test from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { WebSocket } from 'ws';
import { createApp } from '../src/server.mjs';

async function fixture(t, options = {}) {
  const app = createApp({ rateLimit: 1000, ...options });
  app.server.listen(0, '127.0.0.1');
  await once(app.server, 'listening');
  const base = `http://127.0.0.1:${app.server.address().port}`;
  t.after(() => app.close());
  async function api(path, token, data, method = data ? 'POST' : 'GET') {
    const response = await fetch(base + path, { method,
      headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body: data ? JSON.stringify(data) : undefined });
    return { status: response.status, data: await response.json() };
  }
  async function register(role = 'parent') {
    const response = await api('/api/register', null, { role, name: `${role} phone` });
    assert.equal(response.status, 201);
    return response.data;
  }
  async function pair() {
    const parent = await register('parent');
    const child = await register('child');
    const invite = await api('/api/invite', child.token, {});
    assert.equal((await api('/api/pair', parent.token, { code: invite.data.code })).status, 200);
    return { parent, child, code: invite.data.code };
  }
  async function socket(device) {
    const ws = new WebSocket(base.replace('http', 'ws') + '/socket', { headers: { Authorization: `Bearer ${device.token}` } });
    const queue = [], waiters = [];
    ws.on('message', raw => {
      const event = JSON.parse(raw.toString());
      const index = waiters.findIndex(w => w.match(event));
      if (index >= 0) { const waiter = waiters.splice(index, 1)[0]; clearTimeout(waiter.timer); waiter.resolve(event); }
      else queue.push(event);
    });
    await once(ws, 'open');
    return {
      ws,
      send: event => ws.send(JSON.stringify(event)),
      wait(type, predicate = () => true) {
        const match = event => event.type === type && predicate(event);
        const index = queue.findIndex(match);
        if (index >= 0) return Promise.resolve(queue.splice(index, 1)[0]);
        return new Promise((resolve, reject) => {
          const waiter = { match, resolve, timer: setTimeout(() => reject(new Error(`Timed out waiting for ${type}`)), 2500) };
          waiters.push(waiter);
        });
      }
    };
  }
  return { app, api, register, pair, socket, base };
}

test('requires authentication and validates device roles', async t => {
  const f = await fixture(t);
  assert.equal((await f.api('/api/me')).status, 401);
  assert.equal((await f.api('/api/register', null, { role: 'admin', name: 'bad' })).status, 400);
  const parent = await f.register();
  assert.equal((await f.api('/api/invite', parent.token, {})).status, 409);
  const me = await f.api('/api/me', parent.token);
  assert.equal(me.data.self.role, 'parent');
  assert.equal(me.data.self.tokenHash, undefined);
});

test('pairing is one-use, role restricted, and reversible by the child', async t => {
  const f = await fixture(t);
  const { parent, child, code } = await f.pair();
  const stranger = await f.register();
  assert.equal((await f.api('/api/pair', stranger.token, { code })).status, 400);
  assert.equal((await f.api('/api/me', parent.token)).data.peer.id, child.device.id);
  assert.equal((await f.api('/api/unpair', child.token, {})).status, 200);
  assert.equal((await f.api('/api/me', parent.token)).data.peer, null);
});

test('expired and superseded pairing codes cannot pair', async t => {
  let now = 1000;
  const f = await fixture(t, { now: () => now, inviteTtl: 100 });
  const parent = await f.register(), child = await f.register('child');
  const first = (await f.api('/api/invite', child.token, {})).data;
  const second = (await f.api('/api/invite', child.token, {})).data;
  assert.equal((await f.api('/api/pair', parent.token, { code: first.code })).status, 400);
  now += 101;
  assert.equal((await f.api('/api/pair', parent.token, { code: second.code })).status, 400);
});

test('pairing guesses are rate limited', async t => {
  const f = await fixture(t);
  const parent = await f.register();
  for (let i = 0; i < 10; i++) assert.equal((await f.api('/api/pair', parent.token, { code: 'wrong' })).status, 400);
  assert.equal((await f.api('/api/pair', parent.token, { code: 'wrong' })).status, 429);
});

test('signaling requires child approval; parent cannot approve its own request', async t => {
  const f = await fixture(t);
  const { parent, child } = await f.pair();
  const p = await f.socket(parent), c = await f.socket(child);
  p.send({ type: 'request_session', kind: 'camera' });
  const request = await c.wait('session_requested');
  p.send({ type: 'session_response', sessionId: request.sessionId, accept: true });
  assert.match((await p.wait('error')).message, /Invalid sharing response/);
  c.send({ type: 'signal', sessionId: request.sessionId, signal: { type: 'offer', sdp: 'blocked' } });
  assert.match((await c.wait('error')).message, /not been accepted/);
  c.send({ type: 'session_response', sessionId: request.sessionId, accept: true });
  await p.wait('session_accepted');
  c.send({ type: 'signal', sessionId: request.sessionId, signal: { type: 'offer', sdp: 'approved' } });
  assert.equal((await p.wait('signal')).signal.sdp, 'approved');
  c.send({ type: 'stop_session', sessionId: request.sessionId });
  await p.wait('session_ended');
  c.send({ type: 'signal', sessionId: request.sessionId, signal: { type: 'offer', sdp: 'blocked-again' } });
  await c.wait('error');
});

test('an unrelated device cannot signal or stop another family session', async t => {
  const f = await fixture(t);
  const { parent, child } = await f.pair();
  const other = await f.pair();
  const p = await f.socket(parent), c = await f.socket(child), outsider = await f.socket(other.parent);
  p.send({ type: 'request_session', kind: 'microphone' });
  const { sessionId } = await c.wait('session_requested');
  c.send({ type: 'session_response', sessionId, accept: true });
  await p.wait('session_accepted');
  outsider.send({ type: 'signal', sessionId, signal: { type: 'answer', sdp: 'intrusion' } });
  await outsider.wait('error');
  outsider.send({ type: 'stop_session', sessionId });
  await outsider.wait('error');
  p.send({ type: 'stop_session', sessionId });
  await c.wait('session_ended');
});

test('declining, expiring, or disconnecting ends sessions', async t => {
  let now = Date.now();
  const f = await fixture(t, { now: () => now, sessionTtl: 100 });
  const { parent, child } = await f.pair();
  const p = await f.socket(parent), c = await f.socket(child);
  p.send({ type: 'request_session', kind: 'screen' });
  let request = await c.wait('session_requested');
  c.send({ type: 'session_response', sessionId: request.sessionId, accept: false });
  assert.match((await p.wait('session_ended')).reason, /declined/);
  p.send({ type: 'request_session', kind: 'screen' });
  request = await c.wait('session_requested');
  c.send({ type: 'session_response', sessionId: request.sessionId, accept: true });
  await p.wait('session_accepted');
  now += 101;
  c.send({ type: 'signal', sessionId: request.sessionId, signal: { type: 'offer', sdp: 'too-late' } });
  assert.match((await p.wait('session_ended')).reason, /time limit/);
  p.send({ type: 'request_session', kind: 'camera' });
  await c.wait('session_requested');
  c.ws.close();
  assert.match((await p.wait('session_ended')).reason, /disconnected/);
});

test('telemetry is validated, child-only, and cleared on child disconnect', async t => {
  const f = await fixture(t);
  const { parent, child } = await f.pair();
  const p = await f.socket(parent), c = await f.socket(child);
  await p.wait('state', event => event.peer?.online === false);
  await p.wait('state', event => event.peer?.online === true);
  p.send({ type: 'telemetry', data: { battery: 10 } });
  await p.wait('error');
  c.send({ type: 'telemetry', data: { battery: 300, location: { latitude: 12, longitude: 77 },
    usage: [{ name: 'Study', minutes: 32 }, { name: 'bad', minutes: -3 }], secret: 'not-forwarded' } });
  const report = (await p.wait('telemetry')).data;
  assert.equal(report.battery, 100); assert.equal(report.usage.length, 1);
  assert.equal(report.secret, undefined);
  assert.equal((await f.api('/api/me', parent.token)).data.telemetry.location.latitude, 12);
  c.ws.close();
  await p.wait('state', event => event.peer?.online === false);
  assert.equal((await f.api('/api/me', parent.token)).data.telemetry, null);
});

test('commands require the paired child response and cannot be replayed', async t => {
  const f = await fixture(t);
  const { parent, child } = await f.pair();
  const p = await f.socket(parent), c = await f.socket(child);
  p.send({ type: 'command', command: 'focus', minutes: 999 });
  const request = await c.wait('command');
  assert.equal(request.minutes, 120);
  p.send({ type: 'command_response', commandId: request.commandId, accept: true });
  await p.wait('error');
  c.send({ type: 'command_response', commandId: request.commandId, accept: true });
  await p.wait('notice', e => e.message.includes('accepted'));
  c.send({ type: 'command_response', commandId: request.commandId, accept: true });
  await c.wait('error');
});

test('SOS delivers only to a connected parent and reports offline failure', async t => {
  const f = await fixture(t);
  const { parent, child } = await f.pair();
  const c = await f.socket(child);
  c.send({ type: 'sos' });
  assert.match((await c.wait('error')).message, /offline/);
  const p = await f.socket(parent);
  c.send({ type: 'sos' });
  assert.equal((await p.wait('sos')).name, 'child phone');
  await c.wait('notice');
});

test('database stores token hashes, deletion revokes credentials, and no telemetry is persisted', async t => {
  const directory = mkdtempSync(join(tmpdir(), 'familyguard-test-'));
  const dataFile = join(directory, 'devices.json');
  const f = await fixture(t, { dataFile });
  const parent = await f.register();
  const stored = readFileSync(dataFile, 'utf8');
  assert.ok(!stored.includes(parent.token)); assert.match(stored, /tokenHash/);
  assert.ok(!stored.includes('telemetry'));
  assert.equal((await f.api('/api/me', parent.token, undefined, 'DELETE')).status, 200);
  assert.equal((await f.api('/api/me', parent.token)).status, 401);
  t.after(() => rmSync(directory, { recursive: true, force: true }));
});

test('TURN credentials are short-lived and only issued after authentication', async t => {
  const f = await fixture(t, { now: () => 1000, turnUrl: 'turns:relay.example:5349', turnSecret: 'test-secret' });
  assert.equal((await f.api('/api/ice')).status, 401);
  const { parent, child } = await f.pair();
  assert.equal((await f.api('/api/ice', parent.token)).status, 403);
  const p = await f.socket(parent), c = await f.socket(child);
  p.send({ type: 'request_session', kind: 'camera' });
  const { sessionId } = await c.wait('session_requested');
  c.send({ type: 'session_response', sessionId, accept: true });
  await p.wait('session_accepted');
  const result = (await f.api('/api/ice', parent.token)).data;
  assert.equal(result.relayConfigured, true);
  assert.match(result.iceServers[1].username, /^3601:/);
  assert.notEqual(result.iceServers[1].credential, 'test-secret');
  p.send({ type: 'stop_session', sessionId });
  await c.wait('session_ended');
  assert.equal((await f.api('/api/ice', parent.token)).status, 403);
});

test('cloud enrollment requires the family code and enforces the device limit', async t => {
  const enrollmentCode = 'a-long-private-family-code';
  const f = await fixture(t, { enrollmentCode, maxDevices: 2 });
  assert.equal((await f.api('/api/register', null, { role: 'parent', name: 'Parent' })).status, 403);
  assert.equal((await f.api('/api/register', null, { role: 'parent', name: 'Parent', enrollmentCode: 'wrong' })).status, 403);
  const parent = await f.api('/api/register', null, { role: 'parent', name: 'Parent', enrollmentCode });
  assert.equal(parent.status, 201);
  assert.ok(!JSON.stringify(parent.data).includes(enrollmentCode));
  assert.equal((await f.api('/api/register', null, { role: 'child', name: 'Child', enrollmentCode })).status, 201);
  assert.equal((await f.api('/api/register', null, { role: 'child', name: 'Third', enrollmentCode })).status, 409);
});

test('a stopped session cannot receive cloud credentials from an in-flight request', async t => {
  let resolveProvider, requestStarted;
  const started = new Promise(resolve => { requestStarted = resolve; });
  const f = await fixture(t, { cloudflareKeyId: 'key', cloudflareApiToken: 'secret', fetchImpl: async () => {
    requestStarted();
    return new Promise(resolve => { resolveProvider = resolve; });
  } });
  const { parent, child } = await f.pair();
  const p = await f.socket(parent), c = await f.socket(child);
  p.send({ type: 'request_session', kind: 'camera' });
  const { sessionId } = await c.wait('session_requested');
  c.send({ type: 'session_response', sessionId, accept: true });
  await p.wait('session_accepted');
  const credentials = f.api('/api/ice', parent.token);
  await started;
  p.send({ type: 'stop_session', sessionId });
  await c.wait('session_ended');
  resolveProvider({ ok: true, json: async () => ({ iceServers: [{ urls: ['turns:turn.cloudflare.com:443'], username: 'temporary', credential: 'temporary' }] }) });
  assert.equal((await credentials).status, 403);
});

test('unpair ends active sharing and removes access to child reports', async t => {
  const f = await fixture(t);
  const { parent, child } = await f.pair();
  const p = await f.socket(parent), c = await f.socket(child);
  p.send({ type: 'request_session', kind: 'camera' });
  const request = await c.wait('session_requested');
  c.send({ type: 'session_response', sessionId: request.sessionId, accept: true });
  await p.wait('session_accepted');
  await f.api('/api/unpair', child.token, {});
  assert.match((await p.wait('session_ended')).reason, /unpaired/);
  c.send({ type: 'telemetry', data: { battery: 50 } });
  await c.wait('error');
});
