import test from 'node:test';
import assert from 'node:assert/strict';
import { createIceProvider } from '../src/ice.mjs';

const relayResponse = () => ({ iceServers: [
  { urls: ['stun:stun.cloudflare.com:3478'] },
  { urls: ['turns:turn.cloudflare.com:443?transport=tcp'], username: 'temporary-user', credential: 'temporary-password' }
] });
const cloud = { cloudflareKeyId: 'test-key', cloudflareApiToken: 'private-api-secret' };

test('cloud credentials are generated server-side, cached per device, and refreshed early', async () => {
  let now = 1000;
  const calls = [];
  const provider = createIceProvider({ ...cloud, now: () => now, forceRelay: true,
    fetchImpl: async (url, request) => { calls.push({ url, request }); return { ok: true, json: async () => relayResponse() }; } });
  const first = await provider.get('child');
  assert.equal(first.iceTransportPolicy, 'relay');
  assert.equal(first.relayConfigured, true);
  assert.equal(first.iceServers[1].credential, 'temporary-password');
  assert.ok(!JSON.stringify(first).includes(cloud.cloudflareApiToken));
  assert.equal(calls[0].url, 'https://rtc.live.cloudflare.com/v1/turn/keys/test-key/credentials/generate-ice-servers');
  assert.equal(calls[0].request.headers.Authorization, 'Bearer private-api-secret');
  assert.equal(JSON.parse(calls[0].request.body).ttl, 3600);
  await provider.get('child'); assert.equal(calls.length, 1);
  await provider.get('parent'); assert.equal(calls.length, 2);
  now += 1_800_001;
  await provider.get('child'); assert.equal(calls.length, 3);
  provider.forget('child');
  await provider.get('child'); assert.equal(calls.length, 4);
});

test('concurrent requests share one provider request for the same device', async () => {
  let calls = 0;
  const provider = createIceProvider({ ...cloud, fetchImpl: async () => {
    calls++; return { ok: true, json: async () => relayResponse() };
  } });
  await Promise.all([provider.get('child'), provider.get('child')]);
  assert.equal(calls, 1);
});

test('provider failures never expose provider secrets or silently downgrade to STUN', async () => {
  for (const fetchImpl of [
    async () => ({ ok: false, json: async () => ({ error: cloud.cloudflareApiToken }) }),
    async () => { throw new Error(`Timeout: ${cloud.cloudflareApiToken}`); },
    async () => ({ ok: true, json: async () => ({ iceServers: [{ urls: ['stun:only.example'] }] }) }),
    async () => ({ ok: true, json: async () => ({ iceServers: [{ urls: ['https://invalid.example'], credential: 'bad' }] }) }),
    async () => ({ ok: true, json: async () => ({ iceServers: [{ urls: ['turn:invalid.example'] }] }) })
  ]) {
    const provider = createIceProvider({ ...cloud, fetchImpl });
    await assert.rejects(provider.get('child'), error => error.status === 503 && !error.message.includes(cloud.cloudflareApiToken));
  }
});

test('incomplete or conflicting cloud configurations fail at startup', () => {
  assert.throws(() => createIceProvider({ cloudflareKeyId: 'key' }), /both Cloudflare/);
  assert.throws(() => createIceProvider({ turnUrl: 'turn:relay.example' }), /both TURN/);
  assert.throws(() => createIceProvider({ ...cloud, turnUrl: 'turn:relay.example', turnSecret: 'secret' }), /one TURN/);
  assert.throws(() => createIceProvider({ requireTurn: true }), /required/);
  assert.throws(() => createIceProvider({ forceRelay: true }), /required/);
  assert.throws(() => createIceProvider({ turnUrl: 'https://wrong.example', turnSecret: 'secret' }), /must use/);
});

test('local development can still use STUN without a cloud account', async () => {
  const result = await createIceProvider().get('child');
  assert.equal(result.relayConfigured, false);
  assert.equal(result.iceTransportPolicy, 'all');
});
