import http from 'node:http';
import { randomBytes, randomInt, createHash, timingSafeEqual } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync, renameSync, existsSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { WebSocketServer, WebSocket } from 'ws';
import { createIceProvider } from './ice.mjs';

const hash = value => createHash('sha256').update(value).digest('hex');
const id = () => randomBytes(16).toString('hex');
const fail = (status, message) => Object.assign(new Error(message), { status });
const cleanText = (value, max = 60) => typeof value === 'string' ? value.trim().slice(0, max) : '';
const kinds = new Set(['camera', 'microphone', 'screen']);

// Only pair relationships and token hashes are persisted. Media never traverses this server.
export function createApp({ dataFile, now = Date.now, inviteTtl = 300_000,
  pendingTtl = 60_000, sessionTtl = 600_000, rateLimit = 60,
  enrollmentCode = process.env.ENROLLMENT_CODE,
  maxDevices = Number(process.env.MAX_DEVICES ?? 0),
  ...iceOptions } = {}) {
  if (enrollmentCode && (enrollmentCode.length < 16 || enrollmentCode.length > 128)) throw new Error('ENROLLMENT_CODE must contain 16 to 128 characters');
  if (!Number.isInteger(maxDevices) || maxDevices < 0) throw new Error('MAX_DEVICES must be a non-negative integer');
  const iceProvider = createIceProvider({ ...iceOptions, now });
  const devices = new Map();
  const sockets = new Map();
  const invitations = new Map();
  const sessions = new Map();
  const telemetry = new Map();
  const commands = new Map();
  const rates = new Map();
  if (dataFile && existsSync(dataFile)) {
    const saved = JSON.parse(readFileSync(dataFile, 'utf8'));
    if (saved.version !== 1 || !Array.isArray(saved.devices)) throw new Error('Unsupported device database');
    for (const device of saved.devices) devices.set(device.id, device);
  }
  function persist() {
    if (!dataFile) return;
    mkdirSync(dirname(dataFile), { recursive: true });
    writeFileSync(`${dataFile}.tmp`, JSON.stringify({ version: 1, devices: [...devices.values()] }), { mode: 0o600 });
    renameSync(`${dataFile}.tmp`, dataFile);
  }
  function throttle(key, limit = rateLimit, window = 60_000) {
    let counter = rates.get(key);
    if (!counter || now() >= counter.until) {
      counter = { count: 0, until: now() + window }; rates.set(key, counter);
    }
    if (++counter.count > limit) throw fail(429, 'Too many attempts. Try again later.');
  }
  function auth(req) {
    const token = req.headers.authorization?.match(/^Bearer ([A-Za-z0-9_-]{43})$/)?.[1];
    if (!token) throw fail(401, 'Authentication required');
    const digest = hash(token);
    const device = [...devices.values()].find(d => d.tokenHash === digest);
    if (!device) throw fail(401, 'Invalid device token');
    return device;
  }
  const send = (deviceId, message) => {
    const socket = sockets.get(deviceId);
    if (socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify(message));
  };
  const publicDevice = d => d ? { id: d.id, name: d.name, role: d.role, online: sockets.has(d.id) } : null;
  function snapshot(device) {
    return { type: 'state', self: publicDevice(device), peer: publicDevice(devices.get(device.peerId)),
      telemetry: device.role === 'parent' ? telemetry.get(device.peerId) ?? null : null };
  }
  function update(device) {
    send(device.id, snapshot(device));
    const peer = devices.get(device.peerId);
    if (peer) send(peer.id, snapshot(peer));
  }
  function finish(session, reason = 'Sharing ended') {
    sessions.delete(session.id);
    for (const deviceId of [session.parentId, session.childId]) {
      send(deviceId, { type: 'session_ended', sessionId: session.id, reason });
    }
  }
  function unpair(device) {
    const peer = devices.get(device.peerId);
    for (const session of sessions.values()) {
      if ([session.childId, session.parentId].includes(device.id)) finish(session, 'Devices unpaired');
    }
    for (const [code, invite] of invitations) if (invite.childId === device.id) invitations.delete(code);
    for (const [key, command] of commands) {
      if ([command.childId, command.parentId].includes(device.id)) commands.delete(key);
    }
    telemetry.delete(device.id);
    iceProvider.forget(device.id);
    if (peer) { telemetry.delete(peer.id); delete peer.peerId; }
    delete device.peerId;
    persist();
    update(device);
    if (peer) update(peer);
  }
  async function body(req) {
    let raw = '';
    for await (const chunk of req) {
      raw += chunk;
      if (Buffer.byteLength(raw) > 16_384) throw fail(413, 'Request too large');
    }
    try { return JSON.parse(raw || '{}'); } catch { throw fail(400, 'Invalid JSON'); }
  }
  const server = http.createServer(async (req, res) => {
    res.setHeader('Content-Type', 'application/json');
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    const reply = (status, value) => { res.writeHead(status); res.end(JSON.stringify(value)); };
    try {
      // Do not trust client supplied X-Forwarded-For. Proxy deployments share a rate bucket.
      throttle(`http:${req.socket.remoteAddress}`);
      if (req.method === 'GET' && req.url === '/health') return reply(200, { status: 'ok' });
      if (req.headers.origin && req.headers.origin !== process.env.PUBLIC_ORIGIN) throw fail(403, 'Origin rejected');
      if (req.method === 'POST' && req.url === '/api/register') {
        throttle(`register:${req.socket.remoteAddress}`, 12, 3_600_000);
        const input = await body(req);
        if (enrollmentCode && (typeof input.enrollmentCode !== 'string' || input.enrollmentCode.length > 128 ||
          !timingSafeEqual(Buffer.from(hash(input.enrollmentCode)), Buffer.from(hash(enrollmentCode))))) {
          throw fail(403, 'Enter your family access code to register this phone');
        }
        if (maxDevices && devices.size >= maxDevices) throw fail(409, 'The family device limit has been reached. Remove an old device first.');
        if (!['parent', 'child'].includes(input.role)) throw fail(400, 'Choose parent or child');
        const name = cleanText(input.name);
        if (!name) throw fail(400, 'Device name is required');
        const token = randomBytes(32).toString('base64url');
        const device = { id: id(), role: input.role, name, tokenHash: hash(token) };
        devices.set(device.id, device); persist();
        return reply(201, { token, device: publicDevice(device) });
      }
      const device = auth(req);
      if (req.method === 'GET' && req.url === '/api/me') return reply(200, snapshot(device));
      if (req.method === 'GET' && req.url === '/api/ice') {
        throttle(`ice:${device.id}`, 6);
        const active = [...sessions.values()].some(session => session.status === 'active' && session.expiresAt > now()
          && [session.childId, session.parentId].includes(device.id));
        if (!active) throw fail(403, 'Approve a sharing session before requesting media credentials');
        const result = await iceProvider.get(device.id);
        // Recheck after the provider request: unpairing/stopping may occur while waiting.
        if (!devices.has(device.id) || ![...sessions.values()].some(session => session.status === 'active' && session.expiresAt > now()
          && [session.childId, session.parentId].includes(device.id))) throw fail(403, 'Sharing session has ended');
        return reply(200, result);
      }
      if (req.method === 'POST' && req.url === '/api/invite') {
        if (device.role !== 'child' || device.peerId) throw fail(409, 'Only an unpaired child phone can create a code');
        for (const [key, invite] of invitations) if (invite.childId === device.id) invitations.delete(key);
        let code;
        do { code = String(randomInt(0, 100_000_000)).padStart(8, '0'); } while (invitations.has(hash(code)));
        invitations.set(hash(code), { childId: device.id, expiresAt: now() + inviteTtl });
        return reply(201, { code, expiresAt: now() + inviteTtl });
      }
      if (req.method === 'POST' && req.url === '/api/pair') {
        throttle(`pair:${req.socket.remoteAddress}`, 10, 600_000);
        if (device.role !== 'parent' || device.peerId) throw fail(409, 'Only an unpaired parent phone can pair');
        const input = await body(req);
        if (typeof input.code !== 'string' || !/^\d{8}$/.test(input.code)) throw fail(400, 'Enter the 8-digit pairing code');
        const key = hash(cleanText(input.code, 8));
        const invite = invitations.get(key);
        if (!invite || invite.expiresAt <= now()) throw fail(400, 'Invalid or expired pairing code');
        const child = devices.get(invite.childId);
        if (!child || child.peerId) throw fail(409, 'Child phone is already paired');
        child.peerId = device.id; device.peerId = child.id;
        invitations.delete(key); persist(); update(device);
        return reply(200, snapshot(device));
      }
      if (req.method === 'POST' && req.url === '/api/unpair') {
        unpair(device); return reply(200, snapshot(device));
      }
      if (req.method === 'DELETE' && req.url === '/api/me') {
        unpair(device); devices.delete(device.id); persist();
        sockets.get(device.id)?.close(1000, 'Device removed');
        return reply(200, { deleted: true });
      }
      throw fail(404, 'Not found');
    } catch (error) {
      if (!res.headersSent) reply(error.status ?? 500, { error: error.status ? error.message : 'Internal server error' });
    }
  });
  const wss = new WebSocketServer({ noServer: true, maxPayload: 65_536, perMessageDeflate: false });
  server.on('upgrade', (req, socket, head) => {
    try {
      throttle(`upgrade:${req.socket.remoteAddress}`);
      if (req.url !== '/socket') throw fail(404, 'Not found');
      if (req.headers.origin && req.headers.origin !== process.env.PUBLIC_ORIGIN) throw fail(403, 'Origin rejected');
      const device = auth(req);
      wss.handleUpgrade(req, socket, head, ws => wss.emit('connection', ws, device));
    } catch { socket.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n'); socket.destroy(); }
  });
  wss.on('connection', (ws, device) => {
    const previous = sockets.get(device.id);
    if (previous) {
      for (const session of sessions.values()) if ([session.childId, session.parentId].includes(device.id)) finish(session, 'Connection replaced');
      previous.close(1000, 'Connection replaced');
    }
    sockets.set(device.id, ws);
    ws.alive = true;
    ws.on('pong', () => { ws.alive = true; });
    update(device);
    ws.on('message', raw => {
      try {
        if (sockets.get(device.id) !== ws || !devices.has(device.id)) throw fail(401, 'Connection replaced');
        throttle(`ws:${device.id}`, 300);
        const message = JSON.parse(raw.toString());
        const peer = devices.get(device.peerId);
        if (!peer) throw fail(409, 'Pair your phones first');
        if (message.type === 'telemetry') {
          if (device.role !== 'child') throw fail(403, 'Child phone only');
          const input = message.data ?? {};
          const data = { at: now() };
          if (Number.isFinite(input.battery)) data.battery = Math.max(0, Math.min(100, Math.round(input.battery)));
          if (input.location && Number.isFinite(input.location.latitude) && Number.isFinite(input.location.longitude)
            && Math.abs(input.location.latitude) <= 90 && Math.abs(input.location.longitude) <= 180) {
            data.location = { latitude: input.location.latitude, longitude: input.location.longitude, at: now() };
          }
          if (Array.isArray(input.usage)) data.usage = input.usage.slice(0, 30).filter(x =>
            typeof x.name === 'string' && Number.isFinite(x.minutes) && x.minutes >= 0)
            .map(x => ({ name: cleanText(x.name, 100), minutes: Math.min(1440, Math.round(x.minutes)) }));
          telemetry.set(device.id, data);
          send(peer.id, { type: 'telemetry', data });
        } else if (message.type === 'request_session') {
          if (device.role !== 'parent' || !kinds.has(message.kind)) throw fail(403, 'Invalid sharing request');
          if (!sockets.has(peer.id)) throw fail(409, 'Child phone is offline. Open FamilyGuard there.');
          if ([...sessions.values()].some(s => s.parentId === device.id)) throw fail(409, 'A sharing request is already open');
          const session = { id: id(), parentId: device.id, childId: peer.id, kind: message.kind,
            status: 'pending', expiresAt: now() + pendingTtl };
          sessions.set(session.id, session);
          const event = { type: 'session_requested', sessionId: session.id, kind: session.kind, expiresAt: session.expiresAt };
          send(peer.id, event); send(device.id, event);
        } else if (message.type === 'session_response') {
          const session = sessions.get(message.sessionId);
          if (!session || session.childId !== device.id || session.status !== 'pending') throw fail(403, 'Invalid sharing response');
          if (session.expiresAt <= now()) return finish(session, 'Request expired');
          if (message.accept !== true) return finish(session, 'Child declined sharing');
          session.status = 'active'; session.expiresAt = now() + sessionTtl;
          for (const to of [device.id, peer.id]) send(to, { type: 'session_accepted', sessionId: session.id,
            kind: session.kind, expiresAt: session.expiresAt });
        } else if (message.type === 'signal') {
          const session = sessions.get(message.sessionId);
          if (!session || session.status !== 'active' || ![session.childId, session.parentId].includes(device.id)) throw fail(403, 'Sharing has not been accepted');
          if (session.expiresAt <= now()) return finish(session, 'Sharing time limit reached');
          const signal = message.signal;
          if (!signal || !['offer', 'answer', 'candidate'].includes(signal.type)) throw fail(400, 'Invalid signal');
          if (signal.type === 'offer' && device.role !== 'child') throw fail(403, 'Only the child can offer media');
          if (signal.type === 'answer' && device.role !== 'parent') throw fail(403, 'Only the parent can answer');
          if (signal.type === 'candidate') {
            if (typeof signal.candidate !== 'string' || signal.candidate.length > 4096 ||
              !Number.isInteger(signal.sdpMLineIndex) || typeof signal.sdpMid !== 'string') throw fail(400, 'Invalid candidate');
          } else if (typeof signal.sdp !== 'string' || signal.sdp.length > 60_000) throw fail(400, 'Invalid SDP');
          send(peer.id, { type: 'signal', sessionId: session.id, signal });
        } else if (message.type === 'stop_session') {
          const session = sessions.get(message.sessionId);
          if (!session || ![session.childId, session.parentId].includes(device.id)) throw fail(403, 'Invalid sharing session');
          finish(session);
        } else if (message.type === 'command') {
          if (device.role !== 'parent' || !['location', 'checkin', 'focus'].includes(message.command)) throw fail(403, 'Invalid request');
          if (!sockets.has(peer.id)) throw fail(409, 'Child phone is offline');
          if ([...commands.values()].some(c => c.parentId === device.id)) throw fail(409, 'Wait for the current request to finish');
          const command = { id: id(), childId: peer.id, parentId: device.id, command: message.command,
            minutes: Math.max(5, Math.min(120, Number(message.minutes) || 25)), expiresAt: now() + pendingTtl };
          commands.set(command.id, command);
          send(peer.id, { type: 'command', commandId: command.id, command: command.command, minutes: command.minutes });
          send(device.id, { type: 'notice', message: 'Request sent. Waiting for your child.' });
        } else if (message.type === 'command_response') {
          const command = commands.get(message.commandId);
          if (!command || command.childId !== device.id || command.expiresAt <= now()) throw fail(403, 'Request expired');
          commands.delete(command.id);
          send(peer.id, { type: 'notice', message: `${device.name}: ${command.command} ${message.accept === true ? 'accepted' : 'declined'}` });
        } else if (message.type === 'sos') {
          if (device.role !== 'child') throw fail(403, 'Child phone only');
          if (!sockets.has(peer.id)) throw fail(409, 'Parent is offline. Call your trusted adult or local emergency number.');
          send(peer.id, { type: 'sos', name: device.name, at: now() });
          send(device.id, { type: 'notice', message: 'SOS sent to the connected parent app; this does not confirm they have seen it. If urgent, also call a trusted adult.' });
        } else throw fail(400, 'Unknown message');
      } catch (error) { ws.send(JSON.stringify({ type: 'error', message: error.status ? error.message : 'Invalid message' })); }
    });
    ws.on('error', () => {});
    ws.on('close', () => {
      if (sockets.get(device.id) !== ws) return;
      sockets.delete(device.id); telemetry.delete(device.id);
      for (const session of sessions.values()) if ([session.childId, session.parentId].includes(device.id)) finish(session, 'Phone disconnected');
      for (const [key, command] of commands) if ([command.childId, command.parentId].includes(device.id)) commands.delete(key);
      if (devices.has(device.id)) update(device);
    });
  });
  const cleanup = setInterval(() => {
    for (const session of sessions.values()) if (session.expiresAt <= now()) finish(session, 'Sharing time limit reached');
    for (const [key, invite] of invitations) if (invite.expiresAt <= now()) invitations.delete(key);
    for (const [key, counter] of rates) if (counter.until <= now()) rates.delete(key);
    for (const [key, command] of commands) if (command.expiresAt <= now()) {
      commands.delete(key); send(command.childId, { type: 'command_expired', commandId: key });
      send(command.parentId, { type: 'notice', message: 'Request expired without a response' });
    }
  }, 1000);
  const heartbeat = setInterval(() => {
    for (const ws of wss.clients) {
      if (!ws.alive) ws.terminate(); else { ws.alive = false; ws.ping(); }
    }
  }, 30_000);
  cleanup.unref(); heartbeat.unref();
  async function close() {
    clearInterval(cleanup); clearInterval(heartbeat);
    for (const ws of wss.clients) ws.terminate();
    await new Promise(resolve => wss.close(resolve));
    if (server.listening) await new Promise(resolve => server.close(resolve));
  }
  return { server, close };
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const app = createApp({ dataFile: resolve(process.env.DATA_FILE ?? 'data/devices.json') });
  const port = Number(process.env.PORT ?? 8787);
  const host = process.env.HOST ?? '127.0.0.1';
  app.server.listen(port, host, () => console.log(`FamilyGuard server listening on ${host}:${port}`));
  for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, async () => { await app.close(); process.exit(0); });
}
